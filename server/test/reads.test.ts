import { applyD1Migrations } from 'cloudflare:test';
import { env } from 'cloudflare:workers';
import { afterEach, expect, test, vi } from 'vitest';

import { applyOps, readChanges } from '../src/notes/store';

afterEach(() => {
  vi.restoreAllMocks();
});

test('sync reads scale with the page and push size', async () => {
  const db = env.DB;
  await applyD1Migrations(db, env.MIGRATIONS.slice(0, 1));
  await db.batch([
    db.prepare("INSERT INTO users(uid,google_sub,email,epoch,rev) VALUES ('u','u','','e',2002)"),
    db.prepare("INSERT INTO labels VALUES ('u','a','A','red',1,0,1),('u','b','B','blue',2,0,2)"),
    db.prepare(`WITH RECURSIVE ids(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM ids WHERE i<2000)
      INSERT INTO notes(uid,id,text,created_at,updated_at,rev)
      SELECT 'u',cast(i AS TEXT),'body',1,1,i+2 FROM ids`),
    db.prepare(`INSERT INTO note_labels SELECT n.uid,n.id,l.id FROM notes n
      JOIN labels l ON l.uid=n.uid WHERE n.rev%5=0`),
  ]);

  await applyD1Migrations(db, env.MIGRATIONS);
  const reads: number[] = [];
  const batch = db.batch.bind(db);
  vi.spyOn(db, 'batch').mockImplementation(async (statements) => {
    const results = await batch(statements);
    reads.push(...results.map(({ meta }) => meta.rows_read));
    return results;
  });
  const page = await readChanges(db, 'u', 0, 'e', 0);
  const count = page.notes.length + page.labels.length;
  expect(count).toBe(500);
  expect(page.notes).toContainEqual(expect.objectContaining({ id: '3', labelIds: ['a', 'b'] }));
  const pull = reads.pop()!;
  const purge = reads.reduce((sum, n) => sum + n, 0);
  reads.length = 0;
  const empty = await readChanges(db, 'u', 2002, 'e', 0);
  expect(empty.notes).toHaveLength(0);
  expect(empty.labels).toHaveLength(0);
  const idle = reads.pop()!;
  expect(reads.reduce((sum, n) => sum + n, 0)).toBeLessThanOrEqual(10);
  reads.length = 0;

  // Replay the two standalone SELECTs to include first() (which discards metadata).
  const selects: D1PreparedStatement[] = [];
  const prepare = db.prepare.bind(db);
  vi.spyOn(db, 'prepare').mockImplementation((sql) => {
    const statement = prepare(sql);
    if (sql.startsWith('SELECT')) {
      const bind = statement.bind.bind(statement);
      vi.spyOn(statement, 'bind').mockImplementation((...args) => {
        const bound = bind(...args);
        selects.push(bound);
        return bound;
      });
    }
    return statement;
  });
  const ops = Array.from({ length: 100 }, (_, i) => ({
    seq: i + 1,
    type: 'note.patch' as const,
    id: String(i + 1),
    set: { text: 'edit' },
    addLabels: ['a'],
    removeLabels: ['b'],
  }));
  expect(await applyOps(db, 'u', 'd', ops, 0)).toEqual({ ackSeq: 100 });
  expect(selects).toHaveLength(2);
  await db.batch(selects);
  const push = reads.reduce((sum, n) => sum + n, 0);

  // One boundary read and one payload read per item, plus sparse label links and bookkeeping.
  expect.soft(pull).toBeLessThanOrEqual(3 * count);
  expect.soft(idle).toBeLessThanOrEqual(10);
  expect.soft(purge).toBeLessThanOrEqual(10);
  expect.soft(push).toBeLessThanOrEqual(15 * ops.length);
});
