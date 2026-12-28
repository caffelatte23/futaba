import spec from '../../spec/sync.json' with { type: 'json' };

export class MigrationError extends Error {}

function ms(time, id) {
  if (!Number.isInteger(time?.seconds) || !Number.isInteger(time.nanoseconds))
    throw new MigrationError('Invalid field: ' + id);
  const value = time.seconds * 1000 + Math.floor(time.nanoseconds / 1_000_000);
  if (!Number.isSafeInteger(value)) throw new MigrationError('Invalid field: ' + id);
  return value;
}

export function rows(user, notes, labels) {
  const { uid, email } = user;
  const google_sub = user.providerData.find(p => p.providerId === 'google.com')?.uid;
  if (!google_sub || !email || !uid) throw new MigrationError('Missing Google identity');
  const known = new Set(labels.map(l => l.id));
  const data = {
    users: [{ uid, google_sub, email, rev: Math.ceil((labels.length + notes.length) / 100),
      epoch: crypto.randomUUID(), purged_on: '' }],
    labels: [], notes: [], note_labels: [],
  };
  const { textBytes, labelOrderMin, labelOrderMax } = spec.limits;
  let index = 0;
  const nextRev = () => Math.floor(index++ / 100) + 1;
  for (const { id, name, color, order } of labels) {
    if (typeof name !== 'string' || typeof color !== 'string')
      throw new MigrationError('Invalid field: ' + id);
    if (!Number.isInteger(order) || order < labelOrderMin || order > labelOrderMax)
      throw new MigrationError('Invalid order: ' + id);
    data.labels.push({ uid, id, name, color, sort: order, deleted: 0, rev: nextRev() });
  }
  let dropped = 0;
  for (const n of notes) {
    const { id, text } = n;
    if (typeof text !== 'string') throw new MigrationError('Invalid field: ' + id);
    if (Buffer.byteLength(text) > textBytes) throw new MigrationError('text limit: ' + id);
    data.notes.push({ uid, id, text, pinned: n.pinned ? 1 : 0,
      created_at: ms(n.createdAt, id), updated_at: ms(n.updatedAt ?? n.createdAt, id),
      deleted_at: n.deletedAt == null ? null : ms(n.deletedAt, id),
      link_url: n.linkUrl ?? null, link_title: n.linkTitle ?? null, purged: 0, rev: nextRev() });
    for (const label_id of new Set(n.labelIds ?? [])) {
      if (known.has(label_id)) data.note_labels.push({ uid, note_id: id, label_id });
      else dropped++;
    }
  }
  console.warn('Dropped labelIds: ' + dropped);
  return data;
}

function literal(value) {
  if (value === null) return 'NULL';
  if (Number.isSafeInteger(value)) return String(value);
  if (value.includes('\0')) return "CAST(X'" + Buffer.from(value).toString('hex') + "' AS TEXT)";
  return "'" + value.replaceAll("'", "''") + "'";
}

export function toSql(user, notes, labels) {
  const files = [];
  let file = '';
  for (const [table, records] of Object.entries(rows(user, notes, labels))) {
    for (const row of records) {
      const sql = 'INSERT INTO ' + table + '(' + Object.keys(row) + ') VALUES (' +
        Object.values(row).map(literal) + ') ON CONFLICT(uid' +
        (table === 'users' ? '' : table === 'note_labels' ? ',note_id,label_id' : ',id') +
        ') DO NOTHING;\n';
      if (Buffer.byteLength(sql) >= 100_000)
        throw new MigrationError('SQL limit: ' + (row.id ?? row.note_id ?? row.uid));
      if (Buffer.byteLength(file) + Buffer.byteLength(sql) > 900_000) {
        files.push(file);
        file = '';
      }
      file += sql;
    }
  }
  return [...files, file];
}
