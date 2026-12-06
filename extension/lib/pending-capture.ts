import { storage } from 'wxt/utils/storage';

export const pendingCapture = storage.defineItem<string>(
  'local:pendingCapture',
);

export type PickedLabel =
  | { kind: 'existing'; id: string; name: string }
  | { kind: 'new'; name: string };

export interface PendingPickedLabels {
  uid: string;
  revision: string;
  labels: PickedLabel[];
}

export const pendingPickedLabels = storage.defineItem<PendingPickedLabels>(
  'local:pendingPickedLabels',
);
