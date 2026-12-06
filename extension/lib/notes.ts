import {
  collection,
  doc,
  getDocs,
  getFirestore,
  Timestamp,
  type Firestore,
  writeBatch,
} from 'firebase/firestore/lite';

import { currentUser, firebaseApp } from './firebase';
import { parseHashtags } from './hashtags';
import {
  buildNoteDocuments,
  type ExistingLabel,
  type NoteLabelSelection,
} from './note-documents';

import type { NoteLink } from './capture-text';

let lastWrite = Promise.resolve();
let db: Firestore | undefined;

function firestore(): Firestore {
  return (db ??= getFirestore(firebaseApp()));
}

export function addNote(
  text: string,
  picked: NoteLabelSelection = { labelIds: [], newNames: [] },
  link?: NoteLink,
): Promise<void> {
  // Keep captures in this worker from resolving the same new label in parallel.
  const write = lastWrite.then(() => writeNote(text, picked, link));
  lastWrite = write.catch(() => {});
  return write;
}

async function readLabels(uid: string) {
  const labels = collection(firestore(), 'users', uid, 'labels');
  const { docs } = await getDocs(labels);
  return docs.flatMap((snapshot) => {
    const { name, order, color } = snapshot.data();
    return typeof name === 'string'
      ? [
          {
            id: snapshot.id,
            name,
            order:
              typeof order === 'number' && Number.isFinite(order) ? order : 0,
            color: typeof color === 'string' ? color : '',
          },
        ]
      : [];
  });
}

export async function listLabels(
  uid: string,
): Promise<(ExistingLabel & { color: string })[]> {
  const labels = await readLabels(uid);
  return labels.sort((a, b) => a.order - b.order);
}

async function writeNote(
  text: string,
  picked: NoteLabelSelection,
  link?: NoteLink,
): Promise<void> {
  const user = await currentUser();
  if (!user) {
    throw new Error('メモの追加にはログインが必要です。');
  }

  const db = firestore();
  const labels = collection(db, 'users', user.uid, 'labels');
  const notes = collection(db, 'users', user.uid, 'notes');
  const tags = parseHashtags(text);
  const existingLabels =
    tags.length || picked.labelIds.length || picked.newNames.length
      ? await readLabels(user.uid)
      : [];

  const documents = buildNoteDocuments(
    text,
    tags,
    existingLabels,
    Timestamp.now(),
    () => doc(labels).id,
    picked,
    link,
  );
  const batch = writeBatch(db);
  for (const { id, data } of documents.newLabels) {
    batch.set(doc(labels, id), data);
  }
  batch.set(doc(notes, doc(notes).id), documents.note);
  await batch.commit();
}
