import { applyD1Migrations } from 'cloudflare:test';
import { env } from 'cloudflare:workers';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';

import { handleRequest } from '../src/index';
import { createSession } from '../src/platform/session';

const db = env.DB;
const day = 86_400_000;
const now = Date.UTC(2026, 5, 1, 23);
let token: string;
beforeEach(async () => {
  vi.spyOn(Date, 'now').mockReturnValue(now);
  await applyD1Migrations(db, env.MIGRATIONS);
  await db.exec(
    'DELETE FROM sessions; DELETE FROM devices; DELETE FROM note_labels; DELETE FROM notes; DELETE FROM labels; DELETE FROM users;',
  );
  await db.exec(
    "INSERT INTO users(uid,google_sub,email,epoch) VALUES ('u','u','','e'),('v','v','','f')",
  );
  token = await createSession(db, 'u', 'android', now);
});
afterEach(() => {
  vi.restoreAllMocks();
});

const note = {
  id: 'n',
  text: 'first',
  pinned: true,
  createdAt: 1,
  updatedAt: 2,
  deletedAt: null,
  linkUrl: 'https://example.invalid',
  linkTitle: 'title',
  labelIds: ['a'],
};
const label = { id: 'a', name: 'A', color: 'red', order: 3 };
const put = { ...label, type: 'label.put', seq: 1 };
const create = { ...note, type: 'note.create', seq: 2 };

async function sync(
  since: number | null,
  ops: unknown[] = [],
  epoch: string | null = 'e',
) {
  const request = new Request('https://example.invalid/v1/sync', {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + token },
    body: JSON.stringify({ deviceId: 'd', uid: 'v', since, epoch, ops }),
  });
  const response = await handleRequest(request, { DB: db }, async () => {
    throw new Error('unexpected login');
  });
  expect(response.status).toBe(200);
  return response.json<{ rev: number; notes: unknown[]; labels: unknown[] }>();
}

test('returnsOnlyRowsAfterSince', async () => {
  await sync(null, [put]);
  await sync(null, [create]);
  expect(await sync(1)).toMatchObject({ rev: 2, notes: [note], labels: [] });
  expect(await sync(2)).toMatchObject({
    rev: 2,
    notes: [],
    labels: [],
    more: false,
  });
});

test('ownPushIsIncludedInSameResponse', async () => {
  expect(await sync(0, [put, create], null)).toEqual({
    ackSeq: 2,
    rejected: [],
    epoch: 'e',
    rev: 1,
    more: false,
    notes: [{ ...note, purged: false }],
    labels: [{ ...label, deleted: false }],
  });
});

test('pageNeverSplitsARev', async () => {
  await db.exec(
    "UPDATE users SET rev=4 WHERE uid='u'; INSERT INTO labels VALUES ('u','a','A','red',0,0,2),('u','b','B','red',1,0,3)",
  );
  await db
    .prepare(`WITH RECURSIVE ids(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM ids WHERE i<500)
    INSERT INTO notes SELECT 'u',i,'',0,1,1,NULL,NULL,NULL,0,CASE WHEN i<500 THEN 1 ELSE 2 END FROM ids`)
    .run();
  const page = await sync(0);
  expect(page.notes).toHaveLength(500);
  expect(page).toMatchObject({ rev: 2, more: true, labels: [{ id: 'a' }] });
  expect(await sync(page.rev)).toMatchObject({
    rev: 4,
    more: false,
    notes: [],
    labels: [{ id: 'b' }],
  });
});

test('staleEpochReturnsFullSync', async () => {
  await sync(null, [put, create]);
  expect(await sync(1, [], 'old')).toMatchObject({
    epoch: 'e',
    notes: [note],
    labels: [label],
  });
});

test('sinceAheadOfRevReturnsFullSync', async () => {
  await sync(null, [put, create]);
  expect(await sync(2)).toMatchObject({
    rev: 1,
    notes: [note],
    labels: [label],
  });
});

test('deletedLabelAndPurgedNoteAreReported', async () => {
  await sync(null, [
    put,
    { ...create, deletedAt: now },
    { seq: 3, type: 'note.purge', id: 'n', deletedAt: now },
  ]);
  const page = await sync(0, [{ seq: 4, type: 'label.delete', id: 'a' }]);
  expect(page.notes).toEqual([{ id: 'n', purged: true }]);
  expect(page.labels).toEqual([{ id: 'a', deleted: true }]);
});

async function seedTrash() {
  await db.exec(
    "UPDATE users SET rev=1; INSERT INTO note_labels VALUES ('u','n','a'),('v','n','b')",
  );
  await db
    .prepare(
      `INSERT INTO notes SELECT uid,'n','old',0,1,1,?,'url','title',0,1 FROM users`,
    )
    .bind(now - 31 * day)
    .run();
}

test('purgedRowHasNoTextOrLink', async () => {
  await seedTrash();
  expect((await sync(1)).notes).toEqual([{ id: 'n', purged: true }]);
  expect(
    await db
      .prepare("SELECT text,link_url,link_title FROM notes WHERE uid='u'")
      .first(),
  ).toEqual({ text: '', link_url: null, link_title: null });
  expect(
    await db.prepare("SELECT uid FROM note_labels WHERE uid='u'").first(),
  ).toBeNull();
  expect(
    await db.prepare("SELECT purged FROM notes WHERE uid='v'").first('purged'),
  ).toBe(0);
  expect(
    await db.prepare("SELECT uid FROM note_labels WHERE uid='v'").first('uid'),
  ).toBe('v');
});

test('purgesTrashAfter30DaysOncePerUtcDay', async () => {
  await seedTrash();
  await db
    .prepare("INSERT INTO notes VALUES ('u','m','',0,1,1,?,NULL,NULL,0,1)")
    .bind(now - 30 * day + 1)
    .run();
  expect(await sync(null)).toMatchObject({ rev: 2, notes: [] });
  vi.mocked(Date.now).mockReturnValue(now + 2);
  expect(await sync(1)).toMatchObject({
    rev: 2,
    notes: [{ id: 'n', purged: true }],
  });
  vi.mocked(Date.now).mockReturnValue(now + day / 24);
  expect(await sync(2)).toMatchObject({
    rev: 3,
    notes: [{ id: 'm', purged: true }],
  });
});

test('otherUsersRowsAreNeverRead', async () => {
  await db.exec(
    "INSERT INTO labels VALUES ('v','b','B','red',0,0,1); INSERT INTO note_labels VALUES ('v','n','b'); INSERT INTO notes VALUES ('v','m','',0,1,1,NULL,NULL,NULL,0,1)",
  );
  expect(await sync(0, [put, create])).toMatchObject({
    notes: [note],
    labels: [label],
  });
});

test('hundredOpsWithPurgeAndPullStayWithinFiftyQueries', async () => {
  await seedTrash();
  const prepare = vi.spyOn(db, 'prepare');
  const batch = vi.spyOn(db, 'batch');
  const ops = Array.from({ length: 99 }, (_, i) => ({
    ...create,
    id: String(i),
    seq: i + 2,
  }));
  const result = await sync(1, [put, ...ops]);
  expect(result.notes).toHaveLength(100);
  expect(result).toMatchObject({ ackSeq: 100, labels: [label] });
  expect(prepare.mock.calls.length).toBeLessThanOrEqual(50);
  expect(batch).toHaveBeenCalledTimes(2);
});

test('pushCannotMaskACursorAheadOfTheServer', async () => {
  await sync(null, [put]);
  expect(await sync(2, [create])).toMatchObject({
    rev: 2,
    notes: [note],
    labels: [label],
  });
});
