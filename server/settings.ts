import { existsSync, readFileSync } from 'node:fs';
import { parseEnv } from 'node:util';

export const localId = '00000000-0000-4000-8000-000000000001';

export function settings(mode: string) {
  const path = `.env.${mode}`;
  return existsSync(path) ? parseEnv(readFileSync(path, 'utf8')) : {};
}
