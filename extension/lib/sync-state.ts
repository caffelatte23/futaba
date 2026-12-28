import { browser } from 'wxt/browser';

import type { Op } from '../../server/src/notes/ops';

export type StoredLabel = Omit<
  Extract<Op, { type: 'label.put' }>,
  'seq' | 'type'
>;
export type Session = { uid: string; email: string; token: string };
export const local = browser.storage.local;

export async function readSession(): Promise<Session | null> {
  const { session } = (await local.get('session')) as { session?: Session };
  return session ?? null;
}

export async function deviceId(): Promise<string> {
  const { deviceId } = await local.get('deviceId');
  if (typeof deviceId === 'string' && deviceId) return deviceId;
  const id = crypto.randomUUID();
  await local.set({ deviceId: id });
  return id;
}

let last = Promise.resolve();

// Only the background worker writes sync state. Keep session and cursor changes in send order too.
export function serialized<T>(work: () => Promise<T>): Promise<T> {
  const result = last.then(work);
  last = result.then(
    () => {},
    () => {},
  );
  return result;
}
