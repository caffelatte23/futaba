import { hashtagKey } from './hashtags';

import type { NoteLink } from './capture-text';
import type { Timestamp } from 'firebase/firestore/lite';

export interface ExistingLabel {
  id: string;
  name: string;
  order: number;
}

export interface NoteLabelSelection {
  labelIds: string[];
  newNames: string[];
}

interface NewLabel {
  id: string;
  data: { name: string; color: string; order: number };
}

export function buildNoteDocuments(
  text: string,
  tags: readonly string[],
  existingLabels: readonly ExistingLabel[],
  now: Timestamp,
  allocateLabelId: (name: string) => string,
  picked: NoteLabelSelection = { labelIds: [], newNames: [] },
  link?: NoteLink,
) {
  const newLabels: NewLabel[] = [];
  let nextOrder = existingLabels.length
    ? existingLabels.reduce(
        (max, label) => Math.max(max, label.order),
        -Infinity,
      ) + 1
    : 0;

  const selected = new Map<string, string>();
  for (const id of picked.labelIds) {
    const label = existingLabels.find((label) => label.id === id);
    if (label) {
      const key = hashtagKey(label.name);
      if (!selected.has(key)) selected.set(key, id);
    }
  }

  for (const name of [...tags, ...picked.newNames]) {
    const key = hashtagKey(name);
    if (selected.has(key)) continue;
    const existing = existingLabels.find(
      (label) => hashtagKey(label.name) === key,
    );
    if (existing) {
      selected.set(key, existing.id);
      continue;
    }

    const id = allocateLabelId(name);
    newLabels.push({ id, data: { name, color: '', order: nextOrder++ } });
    selected.set(key, id);
  }

  return {
    note: {
      text,
      labelIds: [...selected.values()],
      pinned: false,
      createdAt: now,
      updatedAt: now,
      deletedAt: null,
      ...(link && { linkUrl: link.url, linkTitle: link.title }),
    },
    newLabels,
  };
}
