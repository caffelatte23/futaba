import { expect, test } from 'vitest';

import spec from '../../spec/sync.json';
import {
  LABEL_ORDER_MAX,
  LABEL_ORDER_MIN,
  TEXT_LIMIT_BYTES,
  foldOps,
  parseOps,
  type Op,
} from '../src/notes/ops';

const { cases, limits } = spec;

type Note = Extract<Op, { type: 'note.create' }>;
type Label = Extract<Op, { type: 'label.put' }>;
type Row<T extends Op> = Omit<T, 'seq' | 'type'>;

for (const { name, initial, ops, expected } of cases) {
  test(name, () => {
    const parsed = parseOps(ops);
    expect(parsed).toEqual({ ops, rejected: [] });
    const folded = foldOps(parsed.ops);
    const notes = new Map(
      structuredClone(initial.notes).map((row) => [row.id, row]),
    ) as Map<
      string,
      { id: string; purged: true } | (Row<Note> & { purged: false })
    >;
    const labels = new Map(
      structuredClone(initial.labels).map((row) => [row.id, row]),
    ) as Map<
      string,
      { id: string; deleted: true } | (Row<Label> & { deleted: false })
    >;
    const live = (id: string) => labels.get(id)?.deleted === false;
    const ordered = [
      ...folded.labels,
      ...folded.notes.flatMap((note) => note.steps),
    ];
    for (const op of ordered.sort((a, b) => a.seq - b.seq)) {
      const { id } = op;
      if (
        op.type === 'label.put' ||
        op.type === 'label.patch' ||
        op.type === 'label.delete'
      ) {
        const label = labels.get(op.id);
        if (op.type === 'label.delete') {
          labels.set(op.id, { id: op.id, deleted: true });
          for (const note of notes.values()) {
            if (!note.purged)
              note.labelIds = note.labelIds.filter((id) => id !== op.id);
          }
        } else if (op.type === 'label.put') {
          const { type: _type, seq: _seq, ...row } = op;
          labels.set(op.id, { ...row, deleted: false });
        } else if (label && !label.deleted) {
          Object.assign(label, op.set);
        }
      } else {
        const note = notes.get(id);
        if (op.type === 'note.create') {
          const { type: _type, seq: _seq, ...row } = op;
          if (!note)
            notes.set(id, {
              ...row,
              purged: false,
              labelIds: row.labelIds.filter(live),
            });
        } else if (note && !note.purged) {
          if (op.type === 'note.purge') {
            if (note.deletedAt === op.deletedAt)
              notes.set(id, { id, purged: true });
          } else {
            Object.assign(note, op.set);
            const ids = new Set([
              ...note.labelIds,
              ...op.addLabels.filter(live),
            ]);
            for (const removed of op.removeLabels) ids.delete(removed);
            note.labelIds = [...ids].sort();
          }
        }
      }
    }
    const byId = (a: { id: string }, b: { id: string }) =>
      a.id < b.id ? -1 : Number(a.id > b.id);
    expect({
      notes: [...notes.values()].sort(byId),
      labels: [...labels.values()].sort(byId),
    }).toStrictEqual(expected);
  });
}

const patch = {
  seq: 1,
  type: 'note.patch',
  id: 'n',
  set: { pinned: true },
  addLabels: ['a'],
  removeLabels: [],
};

test('foldsPatchesWithoutMutatingInput', () => {
  const next = {
    ...patch,
    seq: 3,
    set: { deletedAt: null },
    addLabels: [],
    removeLabels: ['a'],
  };
  const input = parseOps([patch, next]).ops;
  const before = structuredClone(input);
  expect(foldOps(input).notes).toEqual([
    { id: 'n', steps: [{ ...next, set: { pinned: true, deletedAt: null } }] },
  ]);
  expect(input).toEqual(before);
});

test('invalidOpIsRejectedAndOthersRemain', () => {
  const last = { ...patch, seq: 4 };
  expect(
    parseOps([patch, { ...patch, seq: 2, set: { createdAt: 1 } }, last]),
  ).toEqual({
    ops: [patch, last],
    rejected: [{ seq: 2, code: 'invalid' }],
  });
});

test('tooLargeTextIsRejected', () => {
  const text = 'é'.repeat(250_000);
  const exact = { ...patch, set: { text } };
  expect(parseOps([exact]).ops).toHaveLength(1);
  expect(parseOps([{ ...patch, set: { text: text + 'a' } }]).rejected).toEqual([
    { seq: 1, code: 'too_large' },
  ]);
});

test('labelDeleteMustBeAlone', () => {
  const del = { seq: 2, type: 'label.delete', id: 'a' };
  expect(parseOps([patch, del])).toEqual({
    ops: [patch],
    rejected: [{ seq: 2, code: 'invalid' }],
  });
});

test('moreThan100OpsIsRejected', () => {
  const ops = Array.from({ length: 101 }, (_, i) => ({ ...patch, seq: i + 1 }));
  expect(parseOps(ops.slice(0, 100)).ops).toHaveLength(100);
  expect(parseOps(ops)).toEqual({
    ops: [],
    rejected: ops.map(({ seq }) => ({ seq, code: 'too_large' })),
  });
});

test('hostileJsonNeverThrows', () => {
  for (const value of [
    null,
    false,
    3,
    'constructor',
    [],
    { toString: null },
    JSON.parse('{"__proto__":1}'),
  ]) {
    expect(parseOps(value).ops).toEqual([]);
    for (const field of ['type', 'seq', 'set', 'addLabels']) {
      const bad = { ...patch, [field]: value };
      if (
        (field === 'seq' && value === 3) ||
        (field === 'addLabels' && Array.isArray(value))
      )
        continue;
      expect(parseOps([bad]).rejected).toHaveLength(1);
    }
    expect(parseOps([value]).rejected).toHaveLength(1);
  }
});

test('validatesCreateAndPatchFields', () => {
  const create = cases
    .flatMap((c) => c.ops)
    .find((op) => op.type === 'note.create')!;
  expect(
    parseOps([{ ...create, text: 'あ'.repeat(166_667) }]).rejected,
  ).toEqual([{ seq: create.seq, code: 'too_large' }]);
  for (const bad of [
    { ...create, createdAt: 1.5 },
    { ...create, labelIds: [null] },
    { ...create, linkUrl: 42 },
    { ...patch, set: { deletedAt: false } },
    { ...patch, set: { constructor: 1 } },
    { ...patch, seq: 0 },
    { ...patch, seq: Number.MAX_SAFE_INTEGER + 1 },
    { type: 'label.patch', seq: 1, id: 'a', set: { order: 1.5 } },
    { type: 'note.purge', seq: 1, id: 'n', deletedAt: null },
  ])
    expect(parseOps([bad]).rejected).toHaveLength(1);
});

test.each(['label.put', 'label.patch'])('%s accepts only Int32 order', (type) => {
  const input = [-2147483649, -2147483648, 0.5, 2147483647, 2147483648].map(
    (order, index) => ({
      seq: index + 1,
      id: 'l',
      type,
      ...(type === 'label.put'
        ? { name: 'L', color: 'red', order }
        : { set: { order } }),
    }),
  );
  expect(parseOps(input)).toEqual({
    ops: [input[1], input[3]],
    rejected: [1, 3, 5].map((seq) => ({ seq, code: 'invalid' })),
  });
});

test('sharedLabelOrderLimits', () => {
  expect(limits.labelOrderMin).toBe(-2147483648);
  expect(limits.labelOrderMax).toBe(2147483647);
  expect(LABEL_ORDER_MIN).toBe(limits.labelOrderMin);
  expect(LABEL_ORDER_MAX).toBe(limits.labelOrderMax);
});

test('sharedTextLimit', () => {
  expect(TEXT_LIMIT_BYTES).toBe(limits.textBytes);
});

test('ambiguousSeqNeverIdentifiesAnAcceptedOp', () => {
  const first = { ...patch, seq: 3 };
  expect(parseOps([first, first, patch])).toEqual({
    ops: [first],
    rejected: [
      { seq: 0, code: 'invalid' },
      { seq: 0, code: 'invalid' },
    ],
  });
  expect(parseOps([{ seq: 1 }, patch]).ops).toEqual([]);
});
