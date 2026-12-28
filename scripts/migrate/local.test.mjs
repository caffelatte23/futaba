import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { rows, toSql } from './sql.mjs';
import { readDump, verify } from './verify.mjs';

test('local D1 resumes partial imports and skips logged files', t => {
  const dir = mkdtempSync(join(tmpdir(), 'futaba-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const run = (...args) => execFileSync(process.execPath, args, { encoding: 'utf8' });
  const d1 = (command, ...args) => run('server/node_modules/cf/bin/cf', 'd1', ...command,
    '00000000-0000-4000-8000-000000000123', '--local', '--persist-to', dir, ...args);
  const apply = (...args) => d1(['migrations', 'apply'], '--dir', ...args);
  apply('server/migrations');
  const input = [
    { uid: 'u', email: 'u@example.invalid', providerData: [{ providerId: 'google.com', uid: 'g' }] },
    [{ id: 'n', text: '葉' + '\0'.repeat(1500) + 'end', createdAt: { seconds: 1, nanoseconds: 0 }, labelIds: ['l'] }],
    [{ id: 'l', name: 'leaf', color: 'green', order: 0 }],
  ];
  const [sql] = toSql(...input);
  const folder = join(dir, 'import');
  mkdirSync(folder);
  writeFileSync(join(folder, '000001_import.sql'), sql);
  d1(['raw'], '--sql', sql.split('\n')[0]);
  const resume = () => apply(folder, '--table', 'import_log');
  resume();
  assert.deepEqual(JSON.parse(resume()), []);
  const batch = run('scripts/migrate/verify.mjs', '--sql').trim();
  const file = join(dir, 'dump.json');
  writeFileSync(file, d1(['raw'], '--batch', batch));
  assert.equal(verify(rows(...input), readDump(file)), true);
});
