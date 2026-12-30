import { bindings } from 'cf/config';
import { existsSync, readFileSync } from 'node:fs';
import { parseEnv } from 'node:util';

export const localId = '00000000-0000-4000-8000-000000000001';

export function settings(mode: string) {
  const path = `.env.${mode}`;
  return existsSync(path) ? parseEnv(readFileSync(path, 'utf8')) : {};
}

export const secretBindings = { ALLOWED_EMAILS: bindings.secret() };

export function workerName(mode: string) {
  return mode === 'production' ? 'futaba' : 'futaba-dev';
}

export function databaseId(mode: string, value: string | undefined) {
  const id = value?.trim();
  if (mode === 'production' && (!id || id === localId)) {
    throw new Error('Missing FUTABA_D1_ID for production');
  }
  return id || localId;
}
