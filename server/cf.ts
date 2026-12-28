import { spawnSync } from 'node:child_process';
import { databaseId, localId, secretBindings, settings, workerName } from './settings.ts';

function cf(args: string[], input?: string) {
  const result = spawnSync(process.execPath, ['node_modules/cf/bin/cf', ...args], {
    env: { ...process.env, CF_SEND_TELEMETRY: 'false', WRANGLER_SEND_METRICS: 'false' },
    input,
    stdio: input === undefined ? 'inherit' : ['pipe', 'ignore', 'ignore'],
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    if (input !== undefined) throw new Error('Failed to update ' + args[3]);
    process.exit(result.status ?? 1);
  }
}

export function run(args: string[], invoke: typeof cf, env: NodeJS.ProcessEnv, read = settings) {
  const [command, mode] = args;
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
        invoke(['workers', 'secrets', 'update', name, '--worker', workerName(mode), '--type', 'secret_text'], value);
      }
      return;
    }
    const id = databaseId(mode, read(mode).D1_DATABASE_ID, true);
    const other = mode === 'production' ? 'development' : 'production';
    if (id.toLowerCase() === read(other).D1_DATABASE_ID?.trim().toLowerCase()) {
      throw new Error('Development and production must use different D1_DATABASE_ID values');
    }
    invoke(['d1', 'migrations', 'apply', id]);
    invoke(['deploy', '--mode', mode]);
  } else if (command === 'db:local') {
    invoke(['d1', 'migrations', 'apply', read('development').D1_DATABASE_ID || localId, '--local']);
  } else {
    invoke(args);
  }
}

if (import.meta.main) run(process.argv.slice(2), cf, process.env);
