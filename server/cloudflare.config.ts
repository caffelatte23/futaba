import { bindings, defineConfig } from 'cf/config';
import * as entrypoint from './src/index.ts' with { type: 'cf-worker' };

import { databaseId, secretBindings, settings, workerName } from './settings.ts';

export default defineConfig(({ mode = 'development' }) => {
  const { D1_DATABASE_ID, GOOGLE_CLIENT_IDS } = settings(mode);
  return {
    worker: {
      name: workerName(mode),
      entrypoint,
      compatibilityDate: '2026-12-01',
      workersDev: true,
      env: {
        DB: bindings.d1({ id: databaseId(mode, D1_DATABASE_ID) }),
        ...secretBindings,
        GOOGLE_CLIENT_IDS: bindings.text(GOOGLE_CLIENT_IDS ?? ''),
      },
    },
  };
});
