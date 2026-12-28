import { afterEach, beforeEach, expect, it, vi } from 'vitest';

import {
  currentSession,
  refreshLabels,
  sendOps,
  signInWithIdToken,
  type Op,
} from '../lib/api';

const { data } = vi.hoisted(() => ({ data: {} as Record<string, unknown> }));
vi.mock('wxt/browser', () => ({
  browser: {
    storage: {
      local: {
        async get(keys: string | string[]) {
          return Object.fromEntries(
            [keys].flat().map((key) => [key, data[key]]),
          );
        },
        async set(values: object) {
          Object.assign(data, structuredClone(values));
        },
        async remove(key: string) {
          delete data[key];
        },
      },
    },
  },
}));

const session = {
  uid: 'user',
  email: 'user@example.invalid',
  token: 'session-test',
};
const label = { id: 'a', name: 'A', order: 1, color: 'green' };
const put = (seq: number): Op => ({ ...label, seq, type: 'label.put' });
const build = (seq: number) => [put(seq)];
const page = {
  ackSeq: 1,
  rejected: [],
  labels: [],
  notes: [],
  more: false,
  epoch: 'e',
  rev: 1,
};
const request = vi.fn<typeof fetch>();
function body(index: number) {
  return JSON.parse(String(request.mock.calls[index]?.[1]?.body));
}

beforeEach(() => {
  for (const key of Object.keys(data)) delete data[key];
  data.session = session;
  vi.stubEnv('WXT_WORKER_URL', 'https://worker.invalid/');
  vi.stubGlobal('fetch', request.mockReset());
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.restoreAllMocks();
});

it('seqIsStoredBeforeSending', async () => {
  request.mockImplementationOnce(async () => {
    expect(data.nextSeq).toBe(3);
    expect(data.deviceId).toEqual(expect.any(String));
    return Response.json({ ...page, ackSeq: 2 });
  });
  await sendOps((seq) => [put(seq), put(seq + 1)]);
  expect(request).toHaveBeenCalledExactlyOnceWith(
    'https://worker.invalid/v1/sync',
    expect.objectContaining({
      method: 'POST',
      headers: expect.objectContaining({
        Authorization: 'Bearer session-test',
      }),
    }),
  );
  expect(body(0)).toEqual({
    deviceId: data.deviceId,
    since: null,
    epoch: null,
    ops: [put(1), put(2)],
  });
});

it('failedRequestDoesNotReuseSeq', async () => {
  request
    .mockRejectedValueOnce(new TypeError())
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }));
  await expect(sendOps(build)).rejects.toMatchObject({ kind: 'temporary' });
  await sendOps(build);
  expect(body(1).ops).toEqual(build(2));
});

it('concurrentSendsAreSerialized', async () => {
  const first = Promise.withResolvers<Response>();
  request
    .mockReturnValueOnce(first.promise)
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }));
  const second = vi.fn(build);
  const done = Promise.all([sendOps(build), sendOps(second)]);
  await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(1));
  expect(second).not.toHaveBeenCalled();
  first.resolve(Response.json(page));
  await done;
  expect(second).toHaveBeenCalledExactlyOnceWith(2);
});

it('serviceWorkerRestartKeepsSeq', async () => {
  request
    .mockResolvedValueOnce(new Response(null, { status: 409 }))
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }));
  await expect(sendOps(build)).rejects.toMatchObject({ kind: 'temporary' });
  vi.resetModules();
  await (await import('../lib/api')).sendOps(build);
  expect(body(1)).toMatchObject({ deviceId: body(0).deviceId, ops: build(2) });
});

it('deletedLabelDisappears', async () => {
  request
    .mockResolvedValueOnce(
      Response.json({ ...page, labels: [{ ...label, deleted: false }] }),
    )
    .mockResolvedValueOnce(
      Response.json({ ...page, rev: 2, labels: [{ id: 'a', deleted: true }] }),
    );
  expect(await refreshLabels()).toEqual([label]);
  expect(await refreshLabels()).toEqual([]);
  expect(body(0)).toMatchObject({ since: 0, epoch: null, ops: [] });
  expect(body(1)).toMatchObject({ since: 1, epoch: 'e', ops: [] });
  expect(data.labels).toEqual([]);
});

it('replaces the cache across all pages of a full pull', async () => {
  Object.assign(data, {
    labels: [{ ...label, id: 'old' }],
    epoch: 'old',
    since: 9,
  });
  const other = { ...label, id: 'b', order: 0 };
  request
    .mockResolvedValueOnce(
      Response.json({
        ...page,
        full: true,
        more: true,
        labels: [{ ...label, deleted: false }],
      }),
    )
    .mockResolvedValueOnce(
      Response.json({
        ...page,
        rev: 2,
        labels: [{ ...other, deleted: false }],
      }),
    );
  expect(await refreshLabels()).toEqual([other, label]);
  expect(body(1)).toMatchObject({ since: 1, epoch: 'e' });
  expect(data).toMatchObject({ labels: [other, label], since: 2, epoch: 'e' });
});

it('unauthorizedClearsSession', async () => {
  data.pendingCapture = 'pending';
  request.mockResolvedValueOnce(new Response(null, { status: 401 }));
  await expect(sendOps(build)).rejects.toMatchObject({ kind: 'signedOut' });
  expect(await currentSession()).toBeNull();
  expect(data.pendingCapture).toBe('pending');
});

it('tokenIsNeverLogged', async () => {
  const logs = (['log', 'debug', 'info', 'warn', 'error'] as const).map((key) =>
    vi.spyOn(console, key).mockImplementation(() => {}),
  );
  request
    .mockResolvedValueOnce(Response.json(session))
    .mockResolvedValueOnce(new Response(null, { status: 503 }));
  expect(await signInWithIdToken('google-test')).toEqual({ uid: session.uid });
  expect(body(0)).toEqual({ idToken: 'google-test', client: 'extension' });
  expect(request.mock.calls[0]?.[0]).toBe('https://worker.invalid/v1/session');
  expect(await currentSession()).toEqual({
    uid: session.uid,
    email: session.email,
  });
  await expect(signInWithIdToken('google-test')).rejects.toMatchObject({
    kind: 'temporary',
  });
  for (const log of logs) expect(log).not.toHaveBeenCalled();
});

it.each([400, 413, 429, 500])('classifies HTTP %i', async (status) => {
  request.mockResolvedValueOnce(new Response(null, { status }));
  await expect(sendOps(build)).rejects.toMatchObject({
    kind: status < 429 ? 'permanent' : 'temporary',
  });
  expect(data.session).toEqual(session);
});

it('sends label.delete alone', async () => {
  request
    .mockResolvedValueOnce(Response.json(page))
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }));
  const deletion = { seq: 2, type: 'label.delete', id: 'a' } as const;
  await sendOps((seq) => [put(seq), deletion]);
  expect(body(0).ops).toEqual(build(1));
  expect(body(1).ops).toEqual([deletion]);
});

it('treats rejected ops as permanent failures', async () => {
  request.mockResolvedValueOnce(
    Response.json({ ...page, rejected: [{ seq: 1, code: 'invalid' }] }),
  );
  await expect(sendOps(build)).rejects.toMatchObject({ kind: 'permanent' });
});
it('keeps the old cache if the last page fails', async () => {
  const cache = { labels: [label], since: 7, epoch: 'old' };
  Object.assign(data, cache);
  request
    .mockResolvedValueOnce(
      Response.json({ ...page, full: true, more: true, rev: 8 }),
    )
    .mockRejectedValueOnce(new TypeError());
  await expect(refreshLabels()).rejects.toMatchObject({ kind: 'temporary' });
  expect(data).toMatchObject(cache);
});

it('refuses previously reserved or repeated numbers before sending', async () => {
  data.nextSeq = 5;
  await expect(sendOps(() => [put(4)])).rejects.toMatchObject({
    kind: 'permanent',
  });
  await expect(sendOps(() => [put(5), put(5)])).rejects.toMatchObject({
    kind: 'permanent',
  });
  expect(request).not.toHaveBeenCalled();
});

const patch = (seq: number, text: string): Op => ({
  seq,
  type: 'note.patch',
  id: 'n',
  set: { text },
  addLabels: [],
  removeLabels: [],
});

it('splits by UTF-8 body size before reserving sequences', async () => {
  const text = 'あ'.repeat(130_000);
  request
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }))
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 3 }));
  await sendOps(() => [patch(1, text), patch(2, text), patch(3, text)]);
  expect(request).toHaveBeenCalledTimes(2);
  expect(body(0).ops).toHaveLength(2);
  expect(body(1).ops[0].seq).toBe(3);
  expect(data.nextSeq).toBe(4);
});

it('splits after 100 operations', async () => {
  request
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 100 }))
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 101 }));
  await sendOps(() => Array.from({ length: 101 }, (_, i) => put(i + 1)));
  expect(body(0).ops).toHaveLength(100);
  expect(body(1).ops).toEqual(build(101));
});

it.each(['あ'.repeat(166_667), '\n'.repeat(500_000)])(
  'rejects oversized text or JSON before reservation %#',
  async (text) => {
    request.mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }));
    await expect(sendOps(() => [put(1), patch(2, text)])).rejects.toMatchObject(
      { kind: 'permanent' },
    );
    expect(data.nextSeq).toBeUndefined();
    expect(request).not.toHaveBeenCalled();
  },
);

it('keeps the session on a rejected Google token', async () => {
  request.mockResolvedValueOnce(new Response(null, { status: 401 }));
  await expect(signInWithIdToken('invalid')).rejects.toMatchObject({
    kind: 'permanent',
  });
  expect(data.session).toEqual(session);
});

it('resets the label cache on user switch', async () => {
  Object.assign(data, { labels: [label], since: 5, epoch: 'old' });
  const other = { ...session, uid: 'other' };
  request.mockResolvedValueOnce(Response.json(other));
  await signInWithIdToken('google-test');
  expect(data).toMatchObject({
    session: other,
    labels: [],
    since: 0,
    epoch: null,
  });
});

it('continues a full pull when ahead of the same epoch', async () => {
  Object.assign(data, { since: 1000, epoch: 'e' });
  request
    .mockResolvedValueOnce(
      Response.json({ ...page, full: true, more: true, rev: 500 }),
    )
    .mockResolvedValueOnce(Response.json({ ...page, rev: 501 }));
  await refreshLabels();
  expect(body(0)).toMatchObject({ since: 1000, epoch: 'e' });
  expect(body(1)).toMatchObject({ since: 500, epoch: 'e' });
  expect(data.since).toBe(501);
});

it('stops on a stalled cursor', async () => {
  data.since = 1;
  request
    .mockResolvedValueOnce(Response.json({ ...page, more: true }))
    .mockResolvedValueOnce(Response.json(page));
  await expect(refreshLabels()).rejects.toMatchObject({ kind: 'temporary' });
  expect(request).toHaveBeenCalledTimes(1);
});

it('orders ties by id', async () => {
  const other = { ...label, id: 'b' };
  data.labels = [other, label];
  request.mockResolvedValueOnce(Response.json(page));
  expect(await refreshLabels()).toEqual([label, other]);
});

it('orders ties by id in code unit order', async () => {
  const other = { ...label, id: 'Z' };
  data.labels = [label, other];
  request.mockResolvedValueOnce(Response.json(page));
  expect(await refreshLabels()).toEqual([other, label]);
});

it('aborts a hung fetch and lets the next send use a fresh seq', async () => {
  const controller = new AbortController();
  const timeout = vi
    .spyOn(AbortSignal, 'timeout')
    .mockReturnValueOnce(controller.signal);
  request
    .mockImplementationOnce(
      (_, init) =>
        new Promise<Response>((_, reject) => {
          init?.signal?.addEventListener('abort', () =>
            reject(init.signal?.reason),
          );
        }),
    )
    .mockResolvedValueOnce(Response.json({ ...page, ackSeq: 2 }));
  const first = expect(sendOps(build)).rejects.toMatchObject({
    kind: 'temporary',
  });
  const second = sendOps(build);
  await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(1));
  expect(timeout).toHaveBeenCalledWith(15_000);
  expect(data.nextSeq).toBe(2);
  controller.abort(new DOMException('timeout', 'TimeoutError'));
  await first;
  await second;
  expect(body(1).ops).toEqual(build(2));
});
