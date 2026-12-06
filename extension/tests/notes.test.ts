import { expect, it, vi } from 'vitest';

import { listLabels } from '../lib/notes';

const { collection, getDocs } = vi.hoisted(() => ({
  collection: vi.fn((_db: unknown, ...path: string[]) => path.join('/')),
  getDocs: vi.fn(),
}));

vi.mock('../lib/firebase', () => ({ firebaseApp: vi.fn() }));
vi.mock('firebase/firestore/lite', () => ({
  collection,
  getDocs,
  getFirestore: vi.fn(),
}));

it('lists picker labels by order with a single labels collection read', async () => {
  getDocs.mockResolvedValue({
    docs: [
      { id: 'alpha', data: () => ({ name: 'Alpha', order: 4 }) },
      { id: 'zulu', data: () => ({ name: 'Zulu', order: 2 }) },
      { id: 'legacy', data: () => ({ name: 'Legacy' }) },
    ],
  });

  expect((await listLabels('user')).map(({ id }) => id)).toEqual([
    'legacy',
    'zulu',
    'alpha',
  ]);
  expect(getDocs).toHaveBeenCalledExactlyOnceWith('users/user/labels');
});
