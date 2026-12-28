import { spawnSync } from 'node:child_process';
import { localId, settings } from './settings.ts';

function cf(...args: string[]) {
  const result = spawnSync(process.execPath, ['node_modules/cf/bin/cf', ...args], {
    env: { ...process.env, CF_SEND_TELEMETRY: 'false', WRANGLER_SEND_METRICS: 'false' },
    stdio: 'inherit',
  });
  if (result.error) throw result.error;
  if (result.status !== 0) process.exit(result.status ?? 1);
}

const [command, mode] = process.argv.slice(2);
if (command === 'deploy') {
  if (mode !== 'dev' && mode !== 'production') throw new Error('Invalid deployment mode');
  const { D1_DATABASE_ID: id } = settings(mode);
  if (!id || id === localId) throw new Error(`Set D1_DATABASE_ID in .env.${mode}`);
  cf('d1', 'migrations', 'apply', id);
  cf('deploy', '--mode', mode);
} else if (command === 'db:local') {
  cf('d1', 'migrations', 'apply', settings('dev').D1_DATABASE_ID || localId, '--local');
} else {
  cf(...process.argv.slice(2));
}
