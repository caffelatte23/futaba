import { parseOps, type Op } from '../../server/src/notes/ops';
import {
  deviceId,
  local,
  readSession,
  serialized,
  type Session,
  type StoredLabel,
} from './sync-state';

export type { Op, StoredLabel };

export class ApiError extends Error {
  constructor(readonly kind: 'signedOut' | 'permanent' | 'temporary') {
    super(kind);
  }
}

const encoder = new TextEncoder();
const bodyLimit = 1_000_000;

async function post(path: string, payload: object, token?: string) {
  const base = import.meta.env.WXT_WORKER_URL;
  if (!base) throw new ApiError('permanent');
  const body = JSON.stringify(payload);
  if (encoder.encode(body).length > bodyLimit) throw new ApiError('permanent');
  const response = await fetch(new URL(path, base).href, {
    method: 'POST',
    signal: AbortSignal.timeout(15_000),
    headers: {
      'Content-Type': 'application/json',
      ...(token && { Authorization: `Bearer ${token}` }),
    },
    body,
  }).catch(() => {
    throw new ApiError('temporary');
  });
  if (path === '/v1/sync' && response.status === 401) {
    await local.remove('session');
    throw new ApiError('signedOut');
  }
  if (!response.ok) {
    const status = response.status;
    throw new ApiError(
      status === 409 || status === 429 || status >= 500
        ? 'temporary'
        : 'permanent',
    );
  }
  return response.json().catch(() => {
    throw new ApiError('temporary');
  });
}

export function signInWithIdToken(idToken: string) {
  return serialized(async () => {
    const { uid, email, token }: Session = await post('/v1/session', {
      idToken,
      client: 'extension',
    });
    if (!uid || !email || !token) throw new ApiError('temporary');
    const previous = await readSession();
    await local.set({
      session: { uid, email, token },
      ...(previous?.uid !== uid && { labels: [], since: 0, epoch: null }),
    });
    return { uid };
  });
}

export async function currentSession() {
  const session = await readSession();
  return session && { uid: session.uid, email: session.email };
}

type Page = {
  ackSeq: number;
  rejected: unknown[];
  full?: true;
  labels: (
    | { id: string; deleted: true }
    | (StoredLabel & { deleted: false })
  )[];
  rev: number;
  epoch: string;
  more: boolean;
};

async function sync(
  ops: Op[],
  since: number | null = null,
  epoch: string | null = null,
): Promise<Page> {
  const session = await readSession();
  if (!session) throw new ApiError('signedOut');
  return post(
    '/v1/sync',
    { deviceId: await deviceId(), ops, since, epoch },
    session.token,
  );
}

/** Earlier batches may have committed. Retry with stable entity IDs and fresh seqs from nextSeq. */
export function sendOps(build: (nextSeq: number) => Op[]): Promise<void> {
  return serialized(async () => {
    const { nextSeq = 1 } = await local.get('nextSeq');
    if (
      typeof nextSeq !== 'number' ||
      !Number.isSafeInteger(nextSeq) ||
      nextSeq < 1
    )
      throw new ApiError('permanent');
    const ops = build(nextSeq);
    const last = ops.at(-1);
    if (!last) return;
    if (ops[0]!.seq < nextSeq || !Number.isSafeInteger(last.seq + 1))
      throw new ApiError('permanent');
    const batches: Op[][] = [];
    const envelope = {
      deviceId: await deviceId(),
      ops: [],
      since: null,
      epoch: null,
    };
    const overhead = encoder.encode(JSON.stringify(envelope)).length;
    let bytes = overhead;
    for (const op of ops) {
      const size = encoder.encode(JSON.stringify(op)).length;
      if (overhead + size > bodyLimit) throw new ApiError('permanent');
      const batch = batches.at(-1);
      if (
        !batch ||
        batch.length === 100 ||
        bytes + 1 + size > 900_000 ||
        op.type === 'label.delete' ||
        batch[0]!.type === 'label.delete'
      ) {
        batches.push([op]);
        bytes = overhead + size;
      } else {
        batch.push(op);
        bytes += 1 + size; // comma between ops
      }
    }
    if (
      batches.some((batch) => parseOps(batch).rejected.length) ||
      ops.some((op, i) => i > 0 && op.seq <= ops[i - 1]!.seq)
    )
      throw new ApiError('permanent');
    await local.set({ nextSeq: last.seq + 1 });
    for (const batch of batches) {
      const { ackSeq, rejected } = await sync(batch);
      if (rejected.length) throw new ApiError('permanent');
      if (!(ackSeq >= batch.at(-1)!.seq)) throw new ApiError('temporary');
    }
  });
}

export function refreshLabels(): Promise<StoredLabel[]> {
  return serialized(async () => {
    const cache = (await local.get(['labels', 'since', 'epoch'])) as {
      labels?: StoredLabel[];
      since?: number;
      epoch?: string | null;
    };
    let { since = 0, epoch = null } = cache;
    const labels = new Map<string, StoredLabel>();
    for (const label of cache.labels ?? []) labels.set(label.id, label);
    for (;;) {
      const page = await sync([], since, epoch);
      const cursor = page.full ? 0 : since;
      if (page.more && !(page.rev > cursor)) throw new ApiError('temporary');
      if (page.full) labels.clear();
      for (const label of page.labels) {
        if (label.deleted) labels.delete(label.id);
        else {
          const { id, name, color, order } = label;
          labels.set(id, { id, name, color, order });
        }
      }
      since = page.rev;
      epoch = page.epoch;
      if (!page.more) break;
    }
    const sorted = [...labels.values()].sort(
      (a, b) => a.order - b.order || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0),
    );
    await local.set({ labels: sorted, since, epoch });
    return sorted;
  });
}
