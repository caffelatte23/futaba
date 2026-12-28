import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { Timestamp } from 'firebase-admin/firestore';
import { verify, query, readDump } from './verify.mjs';
import { rows, toSql } from './sql.mjs';

const user = { uid: 'u', email: 'test@example.invalid', providerData: [{ providerId: 'google.com', uid: 'sub' }] };
const label = { id: 'l', name: "it's", color: 'green', order: -1 };
const note = {
  id: 'n', text: "a\n🌱'\0z", pinned: true, labelIds: ['l', 'missing'],
  createdAt: { seconds: 1, nanoseconds: 999999999 },
  updatedAt: { seconds: 2, nanoseconds: 999999 },
};

test('missing required fields identify the document', () => {
  for (const field of ['text', 'createdAt'])
    assert.throws(() => rows(user, [{ ...note, [field]: undefined }], []), { message: 'Invalid field: n' });
  for (const field of ['name', 'color'])
    assert.throws(() => rows(user, [], [{ ...label, [field]: undefined }]), { message: 'Invalid field: l' });
});

test('many NULs and Firestore createdAt fallback survive import', () => {
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync('server/migrations/0001_init.sql', 'utf8'));
  const text = '🌱' + '\0'.repeat(1500) + 'end';
  for (const sql of toSql(user, [{ ...note, text, createdAt: new Timestamp(1, 999999999), updatedAt: undefined }], [label]))
    db.exec(sql);
  const row = db.prepare('SELECT hex(text) AS body, updated_at FROM notes').get();
  assert.equal(row.body, Buffer.from(text).toString('hex').toUpperCase());
  assert.equal(row.updated_at, 1999);
});

test('verify accepts cf d1 raw batch results', () => {
  const expected = rows(user, [note], [label]);
  const dump = Object.values(expected).map(([row]) => ({
    success: true,
    results: { columns: Object.keys(row), rows: [Object.entries(row).map(([k, v]) =>
      k === 'text' ? Buffer.from(v).toString('hex').toUpperCase() : v)] },
  }));
  assert.equal(verify(expected, dump), true);
});

test('SQLite round trip and replay', (t) => {
  const log = t.mock.method(console, 'warn', () => {});
  const files = toSql(user, [
    { ...note, deletedAt: note.updatedAt, linkUrl: 'url' },
    { ...note, id: 'b', linkTitle: 'title', labelIds: [] },
  ], [label]);
  assert.deepEqual(log.mock.calls[0].arguments, ['Dropped labelIds: 1']);
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync('server/migrations/0001_init.sql', 'utf8'));
  for (const sql of [...files, ...files]) db.exec(sql);
  const rows = sql => db.prepare(sql).all().map(row => Object.values(row));
  assert.deepEqual(rows('SELECT uid,google_sub,rev FROM users'), [['u','sub',1]]);
  assert.deepEqual(rows('SELECT * FROM note_labels'), [['u','n','l']]);
  assert.deepEqual(rows('SELECT id,hex(text),pinned,created_at,updated_at,deleted_at,link_url,link_title FROM notes ORDER BY id'),
    ['b','n'].map(id => [id, Buffer.from(note.text).toString('hex').toUpperCase(), 1, 1999, 2000,
      ...(id === 'b' ? [null,null,'title'] : [2000,'url',null])]));
});

test('100 changes per rev across labels and notes', () => {
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync('server/migrations/0001_init.sql', 'utf8'));
  const notes = Array.from({ length: 200 }, (_, i) => ({ ...note, id: String(i), labelIds: [] }));
  for (const sql of toSql(user, notes, [label])) db.exec(sql);
  assert.deepEqual(db.prepare('SELECT count(*) AS n FROM (SELECT rev FROM notes UNION ALL SELECT rev FROM labels) GROUP BY rev ORDER BY rev').all().map(r => r.n), [100,100,1]);
  assert.equal(db.prepare('SELECT rev FROM users').get().rev, 3);
});

test('reject oversized statements, text and invalid order with IDs only', () => {
  for (const [size, reason] of [[35000,'SQL'], [170000,'text']]) {
    assert.throws(() => toSql(user, [{ ...note, text: '葉'.repeat(size) }], [label]),
      { message: reason + ' limit: n' });
  }
  for (const order of [-2147483649, 2147483648, 0.1]) {
    assert.throws(() => toSql(user, [], [{ ...label, order }]), { message: 'Invalid order: l' });
  }
});

test('verify detects content changes and extra IDs without leaking text', t => {
  assert.throws(() => readDump('package.json'), /outside the repository/);
  const log = t.mock.method(console, 'log', () => {});
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync('server/migrations/0001_init.sql', 'utf8'));
  const args = [user, [note], [label]];
  for (const sql of toSql(...args)) db.exec(sql);
  const dump = () => JSON.parse(JSON.stringify(query.map(({ sql }) => ({ results: db.prepare(sql).all() }))));
  const expected = rows(...args);
  assert.equal(verify(expected, dump()), true);
  db.exec("UPDATE notes SET text='private'; INSERT INTO note_labels VALUES ('u','extra','l')");
  assert.equal(verify(expected, { result: dump() }), false);
  const output = log.mock.calls.map(call => call.arguments.join(' ')).join('\n');
  assert.match(output, /"n"/);
  assert.match(output, /extra/);
  assert.doesNotMatch(output, /private|🌱|70726976617465/);
});
