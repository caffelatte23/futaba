import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { localId, secretBindings, workerName } from './settings.ts';

function cf(args: string[], env: NodeJS.ProcessEnv, input?: string): string | void {
  const remoteD1 = args[0] === 'd1' && !args.includes('--local');
  const result = spawnSync(process.execPath, ['node_modules/cf/bin/cf', ...args], {
    env: { ...env, CF_SEND_TELEMETRY: 'false', WRANGLER_SEND_METRICS: 'false' },
    input,
    encoding: 'utf8',
    stdio: input !== undefined ? ['pipe', 'ignore', 'ignore']
      : remoteD1 ? ['ignore', 'pipe', args[1] === 'migrations' && args[2] === 'apply' ? 'inherit' : 'ignore']
      : args[0] === 'deploy' ? 'ignore' : 'inherit',
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    if (input !== undefined) throw new Error('Failed to update ' + args[3]);
    process.exitCode = result.status ?? 1;
    throw new Error('cf ' + args.slice(0, remoteD1 ? 2 : 1).join(' ') + ' failed');
  }
  if (remoteD1) return result.stdout;
}

function resolveDatabase(name: string, invoke: typeof cf, env: NodeJS.ProcessEnv): string {
  function request(action: 'list' | 'create') {
    const output = invoke(['d1', action, '--name', name], env);
    try {
      return JSON.parse(output || '') as unknown;
    } catch {
      throw new Error('Invalid cf d1 ' + action + ' output');
    }
  }

  const databases = request('list');
  if (!Array.isArray(databases) || databases.some((db) => typeof db?.name !== 'string' || !db.name)) {
    throw new Error('Invalid D1 list');
  }
  const matches = databases.filter((db) => db.name === name);
  if (matches.length > 1) throw new Error('Ambiguous D1 name');
  const db = matches[0] ?? request('create');
  if (db?.name !== name || typeof db.uuid !== 'string' || !db.uuid.trim() || db.uuid.trim() === localId) {
    throw new Error('Invalid D1 binding');
  }
  return db.uuid.trim();
}

export function run(args: string[], invoke: typeof cf, env: NodeJS.ProcessEnv) {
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
    const id = resolveDatabase(workerName(mode), invoke, childEnv);
    invoke(['d1', 'migrations', 'apply', id], childEnv);
    const deployEnv = { ...childEnv, FUTABA_D1_ID: id };
    const deploy = ['deploy', '--mode', mode];
    const secrets: Record<string, string> = {};
    for (const name of Object.keys(secretBindings)) {
      const value = env['FUTABA_' + name];
      if (!value?.trim()) return invoke(deploy, deployEnv);
      secrets[name] = value;
    }
    const dir = mkdtempSync(join(tmpdir(), 'futaba-'));
    try {
      const file = join(dir, 'secrets.json');
      writeFileSync(file, JSON.stringify(secrets), { mode: 0o600 });
      invoke([...deploy, '--secrets-file', file], deployEnv);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  } else if (command === 'db:local') {
    invoke(['d1', 'migrations', 'apply', localId, '--local'], childEnv);
  } else {
    invoke(args, childEnv);
  }
}

if (import.meta.main) run(process.argv.slice(2), cf, process.env);
