import { mkdirSync, writeFileSync } from 'node:fs';
import { cert, deleteApp, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { MigrationError, toSql } from './sql.mjs';

export async function source() {
  const json = process.env.FUTABA_FIREBASE_SA;
  if (!json) throw new MigrationError('Missing FUTABA_FIREBASE_SA');
  const app = initializeApp({ credential: cert(JSON.parse(json)) });
  try {
    const { users, pageToken } = await getAuth(app).listUsers(2);
    if (pageToken || users.length !== 1) throw new MigrationError('Expected one Auth user');
    const [user] = users;
    const ref = getFirestore(app).collection('users').doc(user.uid);
    async function read(name) {
      const snapshot = await ref.collection(name).get();
      return snapshot.docs.map(doc => ({ ...doc.data(), id: doc.id }));
    }
    return [user, await read('notes'), await read('labels')];
  } finally {
    await deleteApp(app);
  }
}

export function report(error) {
  console.error(error instanceof MigrationError ? error.message : 'Migration failed. Check credentials, input and output paths.');
  process.exitCode = 1;
}

if (import.meta.main) {
  try {
    if (process.argv.length !== 2) throw new MigrationError('Export takes no arguments');
    const files = toSql(...await source());
    const dir = new URL('../../server/import/', import.meta.url);
    mkdirSync(dir, { mode: 0o700 });
    files.forEach((sql, i) => {
      const name = String(i + 1).padStart(6, '0') + '_import.sql';
      writeFileSync(new URL(name, dir), sql, { flag: 'wx', mode: 0o600 });
    });
    console.log('SQL files: ' + files.length);
  } catch (error) {
    report(error);
  }
}
