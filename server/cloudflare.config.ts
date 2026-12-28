import { bindings, defineConfig } from 'cf/config';
import * as entrypoint from './src/index.ts' with { type: 'cf-worker' };

import { localId, settings } from './settings.ts';

export default defineConfig(({ mode }) => {
  const { D1_DATABASE_ID, GOOGLE_CLIENT_IDS } = settings(mode ?? 'dev');
  return {
    worker: {
      name: mode === 'production' ? 'futaba' : 'futaba-dev',
      entrypoint,
      compatibilityDate: '2026-12-01',
      workersDev: true,
      env: {
        DB: bindings.d1({ id: D1_DATABASE_ID || localId }),
        ALLOWED_EMAILS: bindings.secret(),
        GOOGLE_CLIENT_IDS: bindings.text(GOOGLE_CLIENT_IDS ?? ''),
      },
    },
  };
});
