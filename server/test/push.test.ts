import { applyD1Migrations } from 'cloudflare:test';
import { env, exports } from 'cloudflare:workers';
import { beforeEach, expect, test, vi } from 'vitest';

import spec from '../../spec/sync.json';
import { handleRequest } from '../src/index';
import { type Op } from '../src/notes/ops';
import { applyOps } from '../src/notes/store';
import { createSession } from '../src/platform/session';

const db = env.DB;
let token: string;
beforeEach(async () => {
  await applyD1Migrations(db, env.MIGRATIONS);
  await db.exec(
    'DROP TRIGGER IF EXISTS fail; DELETE FROM sessions; DELETE FROM devices; DELETE FROM note_labels; DELETE FROM notes; DELETE FROM labels; DELETE FROM users;',
  );
  await db.exec(
    "INSERT INTO users(uid,google_sub,email,epoch) VALUES ('u','u','','e'),('v','v','','f')",
  );
  token = await createSession(db, 'u', 'android', Date.now());
});

function post(body: unknown, auth = true) {
  return exports.default.fetch('https://example.invalid/v1/sync', {
    method: 'POST',
    headers: auth ? { Authorization: `Bearer ${token}` } : {},
    body: JSON.stringify(body),
  });
}
function push(ops: unknown[], deviceId = 'd') {
  return post({ ops, deviceId, since: null, uid: 'v' });
}
const create = {
  seq: 1,
  type: 'note.create',
  id: 'n',
  text: 'first',
  createdAt: 1,
  updatedAt: 2,
  pinned: false,
  deletedAt: null,
  linkUrl: null,
  linkTitle: null,
  labelIds: [],
} satisfies Op;
const patch = {
  seq: 2,
  type: 'note.patch',
  id: 'n',
  set: { text: 'second' },
  addLabels: [],
  removeLabels: [],
} satisfies Op;

async function state() {
  const notes = await db
    .prepare(`SELECT id,purged,text,pinned,created_at createdAt,updated_at updatedAt,
    deleted_at deletedAt,link_url linkUrl,link_title linkTitle,
    (SELECT json_group_array(label_id ORDER BY label_id) FROM note_labels WHERE uid=n.uid AND note_id=n.id) labelIds
    FROM notes n WHERE uid='u' ORDER BY id`)
    .all();
  const labels = await db
    .prepare(
      `SELECT id,deleted,name,color,sort AS "order" FROM labels WHERE uid='u' ORDER BY id`,
    )
    .all();
  return {
    notes: notes.results.map((row) =>
      row.purged
        ? { id: row.id, purged: true }
        : {
            ...row,
            pinned: Boolean(row.pinned),
            purged: false,
            labelIds: JSON.parse(String(row.labelIds)),
          },
    ),
    labels: labels.results.map((row) =>
      row.deleted ? { id: row.id, deleted: true } : { ...row, deleted: false },
    ),
  };
}
for (const { name, initial, ops, expected } of spec.cases) {
  test(name, async () => {
    // Keep the historical fixture timestamps out of the daily trash sweep.
    await db.exec("UPDATE users SET purged_on=date('now') WHERE uid='u'");
    for (const l of initial.labels)
      await db
        .prepare("INSERT INTO labels VALUES ('u',?,?,?,?,?,0)")
        .bind(
          l.id,
          ...('name' in l ? [l.name, l.color, l.order] : ['', '', 0]),
          Number(l.deleted),
        )
        .run();
    for (const n of initial.notes) {
      await db
        .prepare("INSERT INTO notes VALUES ('u',?,?,?,?,?,?,?,?,0,0)")
        .bind(
          n.id,
          n.text,
          Number(n.pinned),
          n.createdAt,
          n.updatedAt,
          n.deletedAt,
          n.linkUrl,
          n.linkTitle,
        )
        .run();
      for (const id of n.labelIds)
        await db
          .prepare("INSERT INTO note_labels VALUES ('u',?,?)")
          .bind(n.id, id)
          .run();
    }
    const response = await push(ops);
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({
      ackSeq: ops.at(-1)!.seq,
      rejected: [],
      epoch: 'e',
      rev: 1,
      more: false,
      notes: [],
      labels: [],
    });
    expect(await state()).toStrictEqual(expected);
    expect(
      await db
        .prepare(
          'SELECT count(*) FROM note_labels JOIN notes ON note_id=id AND notes.uid=note_labels.uid WHERE purged',
        )
        .first('count(*)'),
    ).toBe(0);
  });
}

test('replayAfterLostResponseKeepsNewerRemoteEdit', async () => {
  await push([create, patch]);
  await push([{ ...patch, set: { text: 'remote' } }], 'other');
  expect(await (await push([create, patch])).json()).toMatchObject({
    ackSeq: 2,
    rev: 2,
  });
  expect((await state()).notes[0]).toMatchObject({ text: 'remote' });
});

test('concurrentDuplicatePushAppliesOnce', async () => {
  const responses = await Promise.all([push([create]), push([create])]);
  for (const r of responses)
    expect(await r.json()).toMatchObject({ ackSeq: 1, rev: 1 });
});

test('failedBatchChangesNothing', async () => {
  await db.exec(
    "CREATE TRIGGER fail BEFORE INSERT ON devices BEGIN SELECT RAISE(ABORT,'rollback'); END;",
  );
  await expect(applyOps(db, 'u', 'd', [create], 0)).rejects.toThrow(/rollback/);
  expect(await state()).toEqual({ notes: [], labels: [] });
  expect(
    await db.prepare("SELECT rev FROM users WHERE uid='u'").first('rev'),
  ).toBe(0);
});

test('hundredOpsStayUnderFiftyQueries', async () => {
  const prepare = vi.spyOn(db, 'prepare');
  try {
    const ops = Array.from({ length: 100 }, (_, i) => ({
      ...create,
      id: String(i),
      seq: i + 1,
    }));
    expect(await applyOps(db, 'u', 'd', ops, 0)).toEqual({ ackSeq: 100 });
    expect(prepare.mock.calls.length).toBeLessThan(50);
  } finally {
    prepare.mockRestore();
  }
  expect((await state()).notes).toHaveLength(100);
});

test('everyWriteAdvancesRev', async () => {
  const put = {
    seq: 1,
    type: 'label.put',
    id: 'a',
    name: 'A',
    order: 1,
    color: 'red',
  };
  await push([put, { ...create, seq: 2 }]);
  await push([{ ...patch, seq: 3, set: {}, addLabels: ['a'] }]);
  expect(await db.prepare('SELECT rev FROM notes').first('rev')).toBe(2);
  await push([{ seq: 4, type: 'label.delete', id: 'a' }]);
  for (const table of ['notes', 'labels'])
    expect(await db.prepare('SELECT rev FROM ' + table).first('rev')).toBe(3);
});

test('otherUsersRowsAreNeverWritten', async () => {
  await db.exec(
    "INSERT INTO notes VALUES ('v','n','other',0,1,1,NULL,NULL,NULL,0,0)",
  );
  expect((await push([create, patch])).status).toBe(200);
  expect(
    await db.prepare("SELECT text,rev FROM notes WHERE uid='v'").first(),
  ).toEqual({ text: 'other', rev: 0 });
});

test('bodyUidIsIgnored', async () => {
  await push([create]);
  expect(await db.prepare('SELECT uid FROM notes').first('uid')).toBe('u');
});

test('missingSessionIs401', async () => {
  expect(
    (await post({ deviceId: 'd', since: null, ops: [] }, false)).status,
  ).toBe(401);
});

test('bodyOver1MbIs413', async () => {
  expect((await push([{ ...create, text: 'é'.repeat(500000) }])).status).toBe(
    413,
  );
});

test('invalidEnvelopeHasNoAck', async () => {
  for (const body of [
    null,
    [],
    1,
    { deviceId: 'd', since: null, ops: {} },
    { deviceId: 'd', since: 0, ops: [] },
    { deviceId: '', since: null, ops: [] },
  ]) {
    const r = await post(body);
    expect(r.status).toBe(400);
    expect(await r.text()).not.toContain('ackSeq');
  }
});

test('onlyAcceptedOpsAdvanceSeq', async () => {
  expect(await (await push([{ seq: 9 }])).json()).toMatchObject({
    ackSeq: 0,
    rev: 0,
  });
  expect(await (await push([create, { seq: 9 }])).json()).toMatchObject({
    ackSeq: 1,
    rejected: [{ seq: 9, code: 'invalid' }],
  });
  expect(await (await push([])).json()).toMatchObject({ ackSeq: 1, rev: 1 });
});

test('staleSnapshotStopsAfterThreeAttemptsWithoutAcknowledging', async () => {
  const batch = db.batch.bind(db);
  const change = db.prepare("UPDATE users SET rev=rev+1 WHERE uid='u'");
  const race = vi.spyOn(db, 'batch').mockImplementation(async (statements) => {
    await change.run();
    return batch(statements);
  });
  try {
    const request = new Request('https://example.invalid/v1/sync', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + token },
      body: JSON.stringify({
        deviceId: 'd',
        since: null,
        ops: [
          {
            seq: 1,
            type: 'label.put',
            id: 'a',
            name: 'A',
            color: 'red',
            order: 0,
          },
          { ...create, seq: 2 },
          { ...patch, seq: 3, addLabels: ['a'], removeLabels: ['b'] },
          { ...create, id: 'm', seq: 4, deletedAt: 42 },
          { type: 'note.purge', id: 'm', seq: 5, deletedAt: 42 },
        ],
      }),
    });
    const prepare = vi.spyOn(db, 'prepare');
    try {
      const response = await handleRequest(request, { DB: db }, async () => {
        throw new Error('unexpected login');
      });
      expect(response.status).toBe(409);
      expect(prepare.mock.calls.length).toBeLessThan(50);
    } finally {
      prepare.mockRestore();
    }
    expect(race).toHaveBeenCalledTimes(3);
  } finally {
    race.mockRestore();
  }
  expect(await db.prepare('SELECT seq FROM devices').first()).toBeNull();
  expect(await state()).toEqual({ notes: [], labels: [] });
  expect(
    await db.prepare("SELECT rev FROM users WHERE uid='u'").first('rev'),
  ).toBe(3);
});
