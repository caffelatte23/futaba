import { foldOps, type Op } from './ops.ts';

export class PushConflict extends Error {}

type NoteState = { id: string; deleted_at: number | null; purged: number };
type Patch = Extract<Op, { type: 'note.patch' }>['set'];
type LabelPatch = Extract<Op, { type: 'label.patch' }>['set'];

const deviceSeq =
  'COALESCE((SELECT seq FROM devices WHERE uid=? AND device_id=?),0)';

export async function applyOps(
  db: D1Database,
  uid: string,
  deviceId: string,
  ops: Op[],
  _now: number,
): Promise<{ ackSeq: number }> {
  for (let attempt = 0; attempt <= 3; attempt++) {
    const current = await db
      .prepare(`SELECT rev, ${deviceSeq} AS seq FROM users WHERE uid=?`)
      .bind(uid, deviceId, uid)
      .first<{ rev: number; seq: number }>();
    if (!current) throw new Error('Missing user');
    const { seq, rev } = current;
    const pending = ops.filter((op) => op.seq > seq);
    if (!pending.length) return { ackSeq: seq };
    const ackSeq = pending.at(-1)!.seq;
    const { labels, notes } = foldOps(pending);

    // Only a put can change liveness mid-batch. Other additions join live labels at write time.
    const puts = new Map<string, number>();
    const edits = new Map<string, LabelPatch>();
    for (const op of labels) {
      if (op.type === 'label.put') {
        if (!puts.has(op.id)) puts.set(op.id, op.seq);
        edits.set(op.id, { name: op.name, color: op.color, order: op.order });
      } else if (op.type === 'label.patch') {
        edits.set(op.id, { ...edits.get(op.id), ...op.set });
      }
    }
    const live = new Set<string>();
    const stored = new Map<string, NoteState>();
    if (notes.length) {
      const rows = await db
        .prepare(`SELECT id,deleted_at,purged,0 AS label FROM notes
        WHERE uid=? AND id IN (SELECT value FROM json_each(?))
        UNION ALL SELECT id,NULL,0,1 FROM labels
        WHERE uid=? AND deleted=0 AND id IN (SELECT value FROM json_each(?))`)
        .bind(
          uid,
          JSON.stringify(notes.map((n) => n.id)),
          uid,
          JSON.stringify([...puts.keys()]),
        )
        .all<NoteState & { label: number }>();
      for (const row of rows.results) {
        if (row.label) live.add(row.id);
        else stored.set(row.id, row);
      }
    }

    const creates = [];
    const patches = [];
    const adds: [string, string[]][] = [];
    const removes: [string, string[]][] = [];
    const purges = [];
    for (const { id, steps } of notes) {
      let row = stored.get(id);
      let set: Patch | undefined;
      const links = new Map<string, boolean>();
      for (const op of steps) {
        if (row?.purged) break;
        if (op.type === 'note.create') {
          if (row) continue;
          creates.push(op);
          row = { id, deleted_at: op.deletedAt, purged: 0 };
        } else if (!row) continue;
        else if (op.type === 'note.purge') {
          if (op.deletedAt === row.deleted_at) {
            purges.push(id);
            row.purged = 1;
          }
          continue;
        } else {
          set = { ...set, ...op.set };
          if (op.set.deletedAt !== undefined) row.deleted_at = op.set.deletedAt;
        }
        for (const key of op.type === 'note.create'
          ? op.labelIds
          : op.addLabels) {
          if ((puts.get(key) ?? 0) <= op.seq || live.has(key))
            links.set(key, true);
        }
        if (op.type === 'note.patch')
          for (const key of op.removeLabels) links.set(key, false);
      }
      if (set) patches.push({ id, ...set });
      if (!row?.purged) {
        const add: string[] = [];
        const remove: string[] = [];
        for (const [key, added] of links) (added ? add : remove).push(key);
        if (add.length) adds.push([id, add]);
        if (remove.length) removes.push([id, remove]);
      }
    }

    // Recheck the user revision too: another device may have restored a note since the reads.
    const guard = `${deviceSeq}=? AND (SELECT rev FROM users WHERE uid=?)=?`;
    const batch: D1PreparedStatement[] = [];
    function write(sql: string, ...args: (string | number)[]) {
      batch.push(
        db
          .prepare(`${sql} AND ${guard}`)
          .bind(...args, uid, deviceId, seq, uid, rev),
      );
    }
    const next = rev + 1;
    const del = labels[0];
    if (del?.type === 'label.delete') {
      write(
        "INSERT OR REPLACE INTO labels SELECT ?,?,'','',0,1,? WHERE 1",
        uid,
        del.id,
        next,
      );
      write(
        'UPDATE notes SET rev=? WHERE uid=? AND id IN (SELECT note_id FROM note_labels WHERE uid=? AND label_id=?)',
        next,
        uid,
        uid,
        del.id,
      );
      write('DELETE FROM note_labels WHERE uid=? AND label_id=?', uid, del.id);
    }
    if (edits.size) {
      const rows = Array.from(edits, ([id, set]) => ({
        id,
        put: puts.has(id),
        ...set,
      }));
      write(
        `INSERT OR REPLACE INTO labels
        SELECT ?,j.value->>'id',coalesce(j.value->>'name',l.name),coalesce(j.value->>'color',l.color),
          coalesce(j.value->>'order',l.sort),0,?
        FROM json_each(?) j LEFT JOIN labels l ON l.uid=? AND l.id=j.value->>'id'
        WHERE (j.value->>'put' OR l.deleted=0)`,
        uid,
        next,
        JSON.stringify(rows),
        uid,
      );
    }
    if (creates.length)
      write(
        `INSERT INTO notes
      SELECT ?,value->>'id',value->>'text',value->>'pinned',value->>'createdAt',value->>'updatedAt',
        value->>'deletedAt',value->>'linkUrl',value->>'linkTitle',0,?
      FROM json_each(?) WHERE 1`,
        uid,
        next,
        JSON.stringify(creates),
      );
    if (patches.length)
      write(
        `UPDATE notes SET
      text=coalesce(value->>'text',text), pinned=coalesce(value->>'pinned',pinned),
      updated_at=coalesce(value->>'updatedAt',updated_at),
      deleted_at=CASE WHEN value->'deletedAt' IS NULL THEN deleted_at ELSE value->>'deletedAt' END,
      link_url=CASE WHEN value->'linkUrl' IS NULL THEN link_url ELSE value->>'linkUrl' END,
      link_title=CASE WHEN value->'linkTitle' IS NULL THEN link_title ELSE value->>'linkTitle' END, rev=?
      FROM json_each(?) j WHERE notes.uid=? AND notes.id=j.value->>'id'`,
        next,
        JSON.stringify(patches),
        uid,
      );
    if (adds.length)
      write(
        `INSERT OR IGNORE INTO note_labels SELECT ?,j.value->>0,l.id
      FROM json_each(?) j JOIN json_each(j.value->1) link JOIN labels l ON l.uid=? AND l.id=link.value WHERE l.deleted=0`,
        uid,
        JSON.stringify(adds),
        uid,
      );
    if (removes.length)
      write(
        `DELETE FROM note_labels WHERE uid=? AND (note_id,label_id) IN
      (SELECT j.value->>0,link.value FROM json_each(?) j JOIN json_each(j.value->1) link)`,
        uid,
        JSON.stringify(removes),
      );
    if (purges.length) {
      write(
        `UPDATE notes SET text='',link_url=NULL,link_title=NULL,purged=1,rev=?
        WHERE uid=? AND id IN (SELECT value FROM json_each(?))`,
        next,
        uid,
        JSON.stringify(purges),
      );
      write(
        'DELETE FROM note_labels WHERE uid=? AND note_id IN (SELECT value FROM json_each(?))',
        uid,
        JSON.stringify(purges),
      );
    }
    write('UPDATE users SET rev=rev+1 WHERE uid=?', uid);
    // Only acknowledge if the immediately preceding guarded revision update succeeded.
    batch.push(
      db
        .prepare(
          `INSERT OR REPLACE INTO devices SELECT ?,?,? WHERE changes()=1 AND ${deviceSeq}=?`,
        )
        .bind(uid, deviceId, ackSeq, uid, deviceId, seq),
    );
    const results = await db.batch(batch);
    if (results.at(-1)!.meta.changes) return { ackSeq };
  }
  throw new PushConflict();
}
