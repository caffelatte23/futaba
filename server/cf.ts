import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { databaseId, localId, secretBindings, settings, workerName } from './settings.ts';

function cf(args: string[], env: NodeJS.ProcessEnv, input?: string) {
  const result = spawnSync(process.execPath, ['node_modules/cf/bin/cf', ...args], {
    env: { ...env, CF_SEND_TELEMETRY: 'false', WRANGLER_SEND_METRICS: 'false' },
    input,
    stdio: input === undefined ? 'inherit' : ['pipe', 'ignore', 'ignore'],
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    if (input !== undefined) throw new Error('Failed to update ' + args[3]);
    process.exitCode = result.status ?? 1;
    throw new Error('cf command failed');
  }
}

export function run(args: string[], invoke: typeof cf, env: NodeJS.ProcessEnv, read = settings) {
  const [command, mode] = args;
  const childEnv = Object.fromEntries(Object.entries(env).filter(([key]) => !/^FUTABA_/i.test(key)));
  if (command === 'deploy' || command === 'secrets') {
    if (mode !== 'development' && mode !== 'production') throw new Error('Invalid deployment mode');
    if (command === 'secrets') {
      const secrets = Object.keys(secretBindings).map((name) => {
        const key = 'FUTABA_' + name;
        const value = env[key];
        if (!value?.trim()) throw new Error('Set ' + key);
        return { name, value };
      });
      for (const { name, value } of secrets) {
        invoke(['workers', 'secrets', 'update', name, '--worker', workerName(mode), '--type', 'secret_text'], childEnv, value);
      }
      return;
    }
    const id = databaseId(mode, read(mode).D1_DATABASE_ID, true);
    const other = mode === 'production' ? 'development' : 'production';
    if (id.toLowerCase() === read(other).D1_DATABASE_ID?.trim().toLowerCase()) {
      throw new Error('Development and production must use different D1_DATABASE_ID values');
    }
    invoke(['d1', 'migrations', 'apply', id], childEnv);
    const deploy = ['deploy', '--mode', mode];
    const secrets: Record<string, string> = {};
    for (const name of Object.keys(secretBindings)) {
      const value = env['FUTABA_' + name];
      if (!value?.trim()) return invoke(deploy, childEnv);
      secrets[name] = value;
    }
    const dir = mkdtempSync(join(tmpdir(), 'futaba-'));
    try {
      const file = join(dir, 'secrets.json');
      writeFileSync(file, JSON.stringify(secrets), { mode: 0o600 });
      invoke([...deploy, '--secrets-file', file], childEnv);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  } else if (command === 'db:local') {
    invoke(['d1', 'migrations', 'apply', read('development').D1_DATABASE_ID || localId, '--local'], childEnv);
  } else {
    invoke(args, childEnv);
  }
}

if (import.meta.main) run(process.argv.slice(2), cf, process.env);
