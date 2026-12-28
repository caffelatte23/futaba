import { applyD1Migrations, type D1Migration } from 'cloudflare:test';
import { env, exports } from 'cloudflare:workers';
import { expect, test } from 'vitest';

declare global {
  namespace Cloudflare {
    interface Env {
      MIGRATIONS: D1Migration[];
    }
  }
}

test('migrationAppliesToEmptyDatabase', async () => {
  await applyD1Migrations(env.DB, env.MIGRATIONS);
  const tables = await env.DB.prepare("SELECT name FROM sqlite_schema WHERE type = 'table'").all();
  expect(tables.results.map(row => row.name)).toEqual(
    expect.arrayContaining(['users', 'sessions', 'devices', 'notes', 'note_labels', 'labels']),
  );
});

test('unknownPathIs404', async () => {
  const response = await exports.default.fetch('https://example.invalid/unknown');
  expect(response.status).toBe(404);
});
