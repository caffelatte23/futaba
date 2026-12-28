import { readFileSync, realpathSync } from 'node:fs';
import { isAbsolute, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual } from 'node:util';
import { report, source } from './export.mjs';
import { MigrationError, rows } from './sql.mjs';

export const query = [
  'SELECT * FROM users',
  'SELECT * FROM labels',
  'SELECT uid,id,hex(text) AS text,pinned,created_at,updated_at,deleted_at,link_url,link_title,purged,rev FROM notes',
  'SELECT * FROM note_labels',
].map(sql => ({ sql }));

function resultRows({ results, success }) {
  if (success === false) throw new MigrationError('Invalid query result');
  if (Array.isArray(results)) return results;
  const { columns, rows } = results ?? {};
  if (!Array.isArray(columns) || !Array.isArray(rows)) throw new MigrationError('Invalid query result');
  return rows.map(values => {
    if (!Array.isArray(values) || values.length !== columns.length) throw new MigrationError('Invalid query row');
    return Object.fromEntries(columns.map((column, i) => [column, values[i]]));
  });
}

function key(row) {
  return JSON.stringify([row.uid, row.id ?? row.note_id, row.label_id]);
}

export function verify(expected, json) {
  const batch = json.result ?? json;
  if (!Array.isArray(batch) || batch.length !== 4) throw new MigrationError('Expected four query results');
  let ok = true;
  for (const [i, [table, records]] of Object.entries(expected).entries()) {
    const results = resultRows(batch[i]);
    const actual = new Map(results.map(row => [key(row), row]));
    const differences = [];
    for (const record of records) {
      const id = key(record);
      const row = actual.get(id);
      const wanted = { ...record };
      if (table === 'notes') wanted.text = Buffer.from(record.text).toString('hex').toUpperCase();
      if (table === 'users' && typeof row?.epoch === 'string' && row.epoch) wanted.epoch = row.epoch;
      if (!isDeepStrictEqual(wanted, row)) differences.push(id);
      actual.delete(id);
    }
    console.log(table, records.length, results.length, differences.join(' '), [...actual.keys()].join(' '));
    if (records.length !== results.length || differences.length || actual.size) ok = false;
  }
  return ok;
}

export function readDump(path) {
  const root = realpathSync(fileURLToPath(new URL('../../', import.meta.url)));
  const file = realpathSync(path);
  for (const candidate of [path, file]) {
    const rel = relative(root, candidate);
    if (!isAbsolute(rel) && !rel.startsWith('..' + sep)) throw new MigrationError('Use a file outside the repository');
  }
  return JSON.parse(readFileSync(file, 'utf8').replace(/^\uFEFF/, ''));
}

if (import.meta.main) {
  try {
    if (process.argv.length !== 3) throw new MigrationError('Pass one D1 JSON file or --sql');
    if (process.argv[2] === '--sql') console.log(JSON.stringify(query));
    else {
      const dump = readDump(process.argv[2]);
      if (!verify(rows(...await source()), dump)) process.exitCode = 1;
    }
  } catch (error) {
    report(error);
  }
}
