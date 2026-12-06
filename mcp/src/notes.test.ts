import { expect, test } from 'vitest';

import { listLabels, searchNotes, type NoteReads } from './notes.ts';

const morning = new Date(2026, 10, 2);
const evening = new Date(2026, 10, 2, 23, 59, 59, 999);
const nextDay = new Date(2026, 10, 3);
const first = {
  id: 'first',
  text: 'Coffee and toast',
  labelIds: ['food'],
  pinned: true,
  createdAt: morning,
  updatedAt: nextDay,
  deletedAt: null,
};
const second = { ...first, id: 'second', text: 'Toast', createdAt: evening };
const third = { ...first, id: 'third', labelIds: [], createdAt: nextDay };
const trashed = { ...first, id: 'trashed', deletedAt: nextDay };
const reads = {
  notes: async () => [first, second, third, trashed],
  labels: async () => [
    { id: 'empty', name: 'Empty', order: 2 },
    { id: 'food', name: 'Food', order: 1 },
  ],
  note: async () => trashed,
} satisfies NoteReads;

test('searchExcludesTrashedByDefault', async () => {
  expect((await searchNotes(reads, {})).notes.map(({ id }) => id)).toEqual([
    'third',
    'second',
    'first',
  ]);
  expect(
    (await searchNotes(reads, { includeTrashed: true })).notes,
  ).toHaveLength(4);
});

test('searchMatchesQueryAndLabelCaseInsensitive', async () => {
  expect(await searchNotes(reads, { query: 'oFFe', label: 'fOoD' })).toEqual({
    notes: [
      {
        id: 'first',
        text: first.text,
        labels: ['Food'],
        pinned: true,
        createdAt: morning.toISOString(),
        updatedAt: nextDay.toISOString(),
      },
    ],
  });
});

test('searchFiltersByDateRangeInclusiveLocalDates', async () => {
  const result = await searchNotes(reads, {
    since: '2026-11-02',
    until: '2026-11-02',
  });
  expect(result.notes.map(({ id }) => id)).toEqual(['second', 'first']);
});

test('listLabelsCountsLiveNotesOnly', async () => {
  expect(await listLabels(reads)).toEqual({
    labels: [
      { id: 'food', name: 'Food', count: 2 },
      { id: 'empty', name: 'Empty', count: 0 },
    ],
  });
});
