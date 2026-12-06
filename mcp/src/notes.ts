import {
  collection,
  doc,
  getDoc,
  getDocs,
  Timestamp,
  type DocumentSnapshot,
  type Firestore,
} from 'firebase/firestore/lite';

interface Note {
  id: string;
  text: string;
  labelIds: string[];
  pinned: boolean;
  createdAt: Date;
  updatedAt: Date;
  deletedAt: Date | null;
}

interface Label {
  id: string;
  name: string;
  order: number;
}

export interface NoteReads {
  notes: () => Promise<Note[]>;
  labels: () => Promise<Label[]>;
  note: (id: string) => Promise<Note | null>;
}

export interface SearchOptions {
  query?: string;
  label?: string;
  since?: string;
  until?: string;
  includeTrashed?: boolean;
  limit?: number;
}

function readNote(snapshot: DocumentSnapshot): Note {
  const text: unknown = snapshot.get('text');
  const labelIds: unknown = snapshot.get('labelIds');
  const created: unknown = snapshot.get('createdAt');
  const updated: unknown = snapshot.get('updatedAt');
  const deleted: unknown = snapshot.get('deletedAt');
  const createdAt =
    created instanceof Timestamp ? created.toDate() : new Date(0);
  return {
    id: snapshot.id,
    text: typeof text === 'string' ? text : '',
    labelIds: Array.isArray(labelIds)
      ? labelIds.filter((id): id is string => typeof id === 'string')
      : [],
    pinned: snapshot.get('pinned') === true,
    createdAt,
    updatedAt: updated instanceof Timestamp ? updated.toDate() : createdAt,
    deletedAt: deleted instanceof Timestamp ? deleted.toDate() : null,
  };
}

export function firestoreReads(db: Firestore, uid: string): NoteReads {
  const notes = collection(db, 'users', uid, 'notes');
  const labels = collection(db, 'users', uid, 'labels');
  return {
    notes: async () => (await getDocs(notes)).docs.map(readNote),
    labels: async () =>
      (await getDocs(labels)).docs.map((snapshot) => {
        const name: unknown = snapshot.get('name');
        const order: unknown = snapshot.get('order');
        return {
          id: snapshot.id,
          name: typeof name === 'string' ? name : '',
          order: typeof order === 'number' ? order : 0,
        };
      }),
    note: async (id) => {
      const snapshot = await getDoc(doc(notes, id));
      return snapshot.exists() ? readNote(snapshot) : null;
    },
  };
}

function labelNames(labels: Label[]) {
  return new Map(labels.map(({ id, name }) => [id, name]));
}

function publicNote(note: Note, names: Map<string, string>) {
  return {
    id: note.id,
    text: note.text,
    labels: note.labelIds.flatMap((id) => names.get(id) ?? []),
    pinned: note.pinned,
    createdAt: note.createdAt.toISOString(),
    updatedAt: note.updatedAt.toISOString(),
  };
}

export async function searchNotes(reads: NoteReads, options: SearchOptions) {
  const [notes, labels] = await Promise.all([reads.notes(), reads.labels()]);
  const names = labelNames(labels);
  const query = options.query?.toLowerCase();
  const label = options.label?.toLowerCase();
  const since = options.since ? new Date(options.since + 'T00:00:00') : null;
  const until = options.until ? new Date(options.until + 'T00:00:00') : null;
  if (until) {
    until.setDate(until.getDate() + 1);
  }

  // shortcut: scans the user's notes for substring matching, add paging if collections outgrow a single read.
  return {
    notes: notes
      .filter(
        (note) =>
          (options.includeTrashed || !note.deletedAt) &&
          (!query || note.text.toLowerCase().includes(query)) &&
          (label === undefined ||
            note.labelIds.some(
              (id) => names.get(id)?.toLowerCase() === label,
            )) &&
          (!since || note.createdAt >= since) &&
          (!until || note.createdAt < until),
      )
      .sort((a, b) => b.createdAt.getTime() - a.createdAt.getTime())
      .slice(0, options.limit ?? 50)
      .map((note) => publicNote(note, names)),
  };
}

export async function listLabels(reads: NoteReads) {
  const [notes, labels] = await Promise.all([reads.notes(), reads.labels()]);
  const counts = new Map<string, number>();
  for (const note of notes) {
    if (note.deletedAt) continue;
    for (const id of new Set(note.labelIds)) {
      counts.set(id, (counts.get(id) ?? 0) + 1);
    }
  }

  return {
    labels: [...labels]
      .sort((a, b) => a.order - b.order)
      .map(({ id, name }) => ({ id, name, count: counts.get(id) ?? 0 })),
  };
}

export async function getNote(reads: NoteReads, id: string) {
  const note = await reads.note(id);
  if (!note) return null;
  return {
    ...publicNote(note, labelNames(await reads.labels())),
    deletedAt: note.deletedAt?.toISOString() ?? null,
  };
}
