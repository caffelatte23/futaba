import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname } from 'node:path';
import { test } from 'node:test';
import { run } from '../cf.ts';
import { databaseId, localId } from '../settings.ts';

test('only local configuration may fall back to the local database', () => {
  assert.equal(databaseId('development', undefined), localId);
  assert.throws(() => databaseId('production', undefined), /D1_DATABASE_ID/);
  assert.throws(() => databaseId('production', localId), /D1_DATABASE_ID/);
});

for (const [mode, worker] of [['development', 'futaba-dev'], ['production', 'futaba']] as const) {
  test(mode + ' validates both IDs before migration', () => {
    const calls: string[][] = [];
    const cf = (args: string[]) => { calls.push(args); };
    for (const id of [undefined, ' ', localId, 'shared']) {
      assert.throws(() => run(['deploy', mode], cf, {}, (target) => ({
        D1_DATABASE_ID: target === mode ? id : 'shared',
      })), /D1_DATABASE_ID/);
    }
    assert.deepEqual(calls, []);
    run(['deploy', mode], cf, {}, (target) => target === mode ? { D1_DATABASE_ID: 'target' } : {});
    assert.deepEqual(calls, [['d1', 'migrations', 'apply', 'target'], ['deploy', '--mode', mode]]);
  });

  test(mode + ' sends the secret only on stdin', () => {
    const calls: unknown[] = [];
    const cf = (...args: unknown[]) => { calls.push(args); };
    assert.throws(() => run(['secrets', mode], cf, {}), /FUTABA_ALLOWED_EMAILS/);
    run(['secrets', mode], cf, { FUTABA_ALLOWED_EMAILS: 'dummy@example.invalid' });
    assert.deepEqual(calls, [[
      ['workers', 'secrets', 'update', 'ALLOWED_EMAILS', '--worker', worker, '--type', 'secret_text'],
      {},
      'dummy@example.invalid',
    ]]);
  });

  test(mode + ' keeps deploy secrets in a temporary file even on failure', () => {
    const env = { FUTABA_ALLOWED_EMAILS: 'dummy@example.invalid', FUTABA_EXTRA: 'excluded', PATH: 'keep' };
    let file = '';
    const deploy = () => run(['deploy', mode], (args, childEnv) => {
      assert.deepEqual(childEnv, { PATH: 'keep' });
      if (args[0] === 'd1') {
        assert.deepEqual(args, ['d1', 'migrations', 'apply', 'target']);
        return;
      }
      assert.ok(args[4]);
      file = args[4];
      assert.deepEqual(args, ['deploy', '--mode', mode, '--secrets-file', file]);
      for (const value of [env.FUTABA_ALLOWED_EMAILS, env.FUTABA_EXTRA]) {
        assert.ok(!file.includes(value));
      }
      assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), { ALLOWED_EMAILS: env.FUTABA_ALLOWED_EMAILS });
      if (process.platform !== 'win32') assert.equal(statSync(file).mode & 0o777, 0o600);
      if (mode === 'production') throw new Error('deploy failed');
    }, env, (target) => target === mode ? { D1_DATABASE_ID: 'target' } : {});
    if (mode === 'production') assert.throws(deploy, /deploy failed/);
    else deploy();
    assert.ok(file);
    assert.ok(!existsSync(dirname(file)));
  });
}
