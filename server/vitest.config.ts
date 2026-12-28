import { cloudflareTest, readD1Migrations } from '@cloudflare/vitest-plugin';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [
    cloudflareTest({
      config: true,
      remoteBindings: false,
      miniflare: {
        bindings: {
          ALLOWED_EMAILS: 'dummy@example.invalid',
          MIGRATIONS: await readD1Migrations('./migrations'),
        },
      },
    }),
  ],
});
