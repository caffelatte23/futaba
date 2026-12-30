import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname } from 'node:path';
import { test } from 'node:test';
import { run } from '../cf.ts';
import { databaseId, localId } from '../settings.ts';

test('only local configuration may fall back to the local database', () => {
  assert.equal(databaseId('development', undefined), localId);
  assert.throws(() => databaseId('production', undefined), /FUTABA_D1_ID/);
  assert.throws(() => databaseId('production', localId), /FUTABA_D1_ID/);
});

for (const [mode, worker] of [['development', 'futaba-dev'], ['production', 'futaba']] as const) {
  for (const exists of [true, false]) {
    test(mode + (exists ? ' reuses the exact match' : ' creates the missing database'), () => {
      const calls: string[][] = [];
      const db = { name: worker, uuid: 'target' };
      const other = { name: mode === 'production' ? 'futaba-dev' : 'futaba', uuid: 'other' };
      run(['deploy', mode], (args, env) => {
        calls.push(args);
        if (args[1] === 'list') return JSON.stringify(exists ? [other, db] : [other]);
        if (args[1] === 'create') return JSON.stringify(db);
        if (args[0] === 'deploy') assert.equal(env.FUTABA_D1_ID, db.uuid);
      }, {});
      assert.deepEqual(calls, [
        ['d1', 'list', '--name', worker],
        ...(exists ? [] : [['d1', 'create', '--name', worker]]),
        ['d1', 'migrations', 'apply', db.uuid],
        ['deploy', '--mode', mode],
      ]);
    });
  }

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
      assert.deepEqual(childEnv, args[0] === 'deploy' ? { PATH: 'keep', FUTABA_D1_ID: 'target' } : { PATH: 'keep' });
      if (args[1] === 'list') return JSON.stringify([{ name: worker, uuid: 'target' }]);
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
    }, env);
    if (mode === 'production') assert.throws(deploy, /deploy failed/);
    else deploy();
    assert.ok(file);
    assert.ok(!existsSync(dirname(file)));
  });
}

test('failed or invalid list stops before creation', () => {
  for (const output of [undefined, 'invalid', '{}', '[{}]', '[{"name":"futaba-dev"}]']) {
    const calls: string[][] = [];
    assert.throws(() => run(['deploy', 'development'], (args) => {
      calls.push(args);
      if (!output) throw new Error('list failed');
      return output;
    }, {}));
    assert.deepEqual(calls, [['d1', 'list', '--name', 'futaba-dev']]);
  }
});

const target = { name: 'futaba-dev', uuid: 'target' };
for (const [reason, list, created, error] of [
  ['ambiguous exact matches', [target, { ...target, uuid: 'other' }], undefined, /Ambiguous D1 name/],
  ['wrong name from create', [], { ...target, name: 'futaba' }, /Invalid D1 binding/],
  ['local uuid', [{ ...target, uuid: localId }], undefined, /Invalid D1 binding/],
] as const) {
  test('deploy stops before migrations on ' + reason, () => {
    const calls: string[][] = [];
    assert.throws(() => run(['deploy', 'development'], (args) => {
      calls.push(args);
      return JSON.stringify(args[1] === 'list' ? list : created);
    }, {}), error);
    assert.deepEqual(calls, [
      ['d1', 'list', '--name', target.name],
      ...(created ? [['d1', 'create', '--name', target.name]] : []),
    ]);
  });
}

test('local commands ignore inherited deployment bindings', () => {
  const calls: string[][] = [];
  for (const command of ['db:local', 'dev']) {
    run([command], (args, env) => {
      assert.deepEqual(env, {});
      calls.push(args);
    }, { FUTABA_D1_ID: 'stale' });
  }
  assert.deepEqual(calls, [['d1', 'migrations', 'apply', localId, '--local'], ['dev']]);
});
