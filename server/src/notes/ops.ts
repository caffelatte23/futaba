export type Op = { seq: number } & (
  | {
      type: 'note.create';
      id: string;
      text: string;
      pinned: boolean;
      createdAt: number;
      updatedAt: number;
      deletedAt: number | null;
      labelIds: string[];
      linkUrl: string | null;
      linkTitle: string | null;
    }
  | {
      type: 'note.patch';
      id: string;
      set: Partial<{
        text: string;
        pinned: boolean;
        updatedAt: number;
        deletedAt: number | null;
        linkUrl: string | null;
        linkTitle: string | null;
      }>;
      addLabels: string[];
      removeLabels: string[];
    }
  | { type: 'note.purge'; id: string; deletedAt: number }
  | {
      type: 'label.put';
      id: string;
      name: string;
      color: string;
      order: number;
    }
  | {
      type: 'label.patch';
      id: string;
      set: Partial<{ name: string; color: string; order: number }>;
    }
  | { type: 'label.delete'; id: string }
);

type Fields = Record<string, unknown>;
type Checks = Record<string, (value: unknown) => boolean>;

function record(value: unknown): value is Fields {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

const string = (value: unknown) => typeof value === 'string';
const id = (value: unknown) =>
  typeof value === 'string' && value.trim().length > 0;
const ids = (value: unknown) => Array.isArray(value) && value.every(id);
const nullableString = (value: unknown) => value === null || string(value);
const integer = Number.isSafeInteger;
const note = {
  text: string,
  pinned: (value: unknown) => typeof value === 'boolean',
  updatedAt: integer,
  deletedAt: (value: unknown) => value === null || integer(value),
  linkUrl: nullableString,
  linkTitle: nullableString,
};
export const LABEL_ORDER_MIN = -2_147_483_648;
export const LABEL_ORDER_MAX = 2_147_483_647;
const label = {
  name: string,
  color: string,
  order: (value: unknown) =>
    typeof value === 'number' &&
    integer(value) &&
    value >= LABEL_ORDER_MIN &&
    value <= LABEL_ORDER_MAX,
};

function partial(checks: Checks) {
  return (value: unknown) =>
    record(value) &&
    Object.keys(value).every(
      (key) => Object.hasOwn(checks, key) && checks[key]!(value[key]),
    );
}

const shapes: Record<Op['type'], Checks> = {
  'note.create': { ...note, createdAt: integer, labelIds: ids },
  'note.patch': { set: partial(note), addLabels: ids, removeLabels: ids },
  'note.purge': { deletedAt: integer },
  'label.put': label,
  'label.patch': { set: partial(label) },
  'label.delete': {},
};

function valid(value: Fields): value is Fields & Op {
  if (
    !id(value.id) ||
    typeof value.type !== 'string' ||
    !Object.hasOwn(shapes, value.type)
  )
    return false;
  const checks = shapes[value.type as Op['type']];
  return (
    Object.keys(value).length === Object.keys(checks).length + 3 &&
    Object.entries(checks).every(([key, check]) => check(value[key]))
  );
}

type Rejection = { seq: number; code: 'invalid' | 'too_large' };
export const TEXT_LIMIT_BYTES = 500_000;
const encoder = new TextEncoder();

export function parseOps(input: unknown): { ops: Op[]; rejected: Rejection[] } {
  const ops: Op[] = [];
  const rejected: Rejection[] = [];
  if (!Array.isArray(input))
    return { ops, rejected: [{ seq: 0, code: 'invalid' }] };

  let previous = 0;
  for (const value of input) {
    const candidate =
      record(value) && typeof value.seq === 'number' && integer(value.seq)
        ? value.seq
        : 0;
    // Reserve every increasing seq, even on rejection. Report repeats and descending seqs as 0.
    const seq = candidate > previous ? candidate : 0;
    if (seq) previous = seq;
    if (input.length > 100) {
      rejected.push({ seq, code: 'too_large' });
    } else if (
      seq === 0 ||
      !record(value) ||
      !valid(value) ||
      (value.type === 'label.delete' && input.length !== 1)
    ) {
      rejected.push({ seq, code: 'invalid' });
    } else {
      const text =
        value.type === 'note.create'
          ? value.text
          : value.type === 'note.patch'
            ? value.set.text
            : undefined;
      if (text && encoder.encode(text).length > TEXT_LIMIT_BYTES) {
        rejected.push({ seq, code: 'too_large' });
      } else {
        ops.push(value);
      }
    }
  }
  return { ops, rejected };
}

type NoteOp = Extract<Op, { type: `note.${string}` }>;
type LabelOp = Exclude<Op, NoteOp>;
export type FoldedOps = {
  notes: { id: string; steps: NoteOp[] }[];
  labels: LabelOp[];
};

export function foldOps(ops: Op[]): FoldedOps {
  const notes = new Map<string, NoteOp[]>();
  const labels: LabelOp[] = [];
  let lastPut = 0;
  for (const op of ops) {
    if (
      op.type === 'label.put' ||
      op.type === 'label.patch' ||
      op.type === 'label.delete'
    ) {
      if (op.type === 'label.put') lastPut = op.seq;
      labels.push(op);
      continue;
    }

    // Create and conditional purge depend on the stored row, so keep them in order.
    const steps = notes.get(op.id) ?? [];
    notes.set(op.id, steps);
    const last = steps.at(-1);
    if (
      last?.type !== 'note.patch' ||
      last.seq < lastPut ||
      op.type !== 'note.patch'
    ) {
      steps.push(op);
      continue;
    }

    const changes = new Map<string, boolean>();
    for (const patch of [last, op]) {
      for (const key of patch.addLabels) changes.set(key, true);
      for (const key of patch.removeLabels) changes.set(key, false);
    }
    const addLabels: string[] = [];
    const removeLabels: string[] = [];
    for (const [key, added] of changes)
      (added ? addLabels : removeLabels).push(key);
    steps[steps.length - 1] = {
      ...op,
      set: { ...last.set, ...op.set },
      addLabels,
      removeLabels,
    };
  }
  return { notes: Array.from(notes, ([id, steps]) => ({ id, steps })), labels };
}
