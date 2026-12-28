import { applyD1Migrations } from 'cloudflare:test';
import { env } from 'cloudflare:workers';
import {
  base64url,
  createLocalJWKSet,
  exportJWK,
  generateKeyPair,
  SignJWT,
  type JWTPayload,
} from 'jose';
import { beforeAll, beforeEach, expect, test } from 'vitest';

import { handleRequest } from '../src/index.ts';
import { readSession } from '../src/platform/session.ts';

const day = 86400000;
const url = 'https://example.invalid/v1/session';
const bindings = {
  DB: env.DB,
  GOOGLE_CLIENT_IDS: 'web, addon',
  ALLOWED_EMAILS: ' other@example.invalid, DUMMY@example.invalid ',
};
const email = 'dummy@example.invalid';
let keys: Awaited<ReturnType<typeof generateKeyPair>>;
let jwks: ReturnType<typeof createLocalJWKSet>;

beforeAll(async () => {
  await applyD1Migrations(env.DB, env.MIGRATIONS);
  keys = await generateKeyPair('RS256');
  jwks = createLocalJWKSet({ keys: [await exportJWK(keys.publicKey)] });
});

beforeEach(async () => {
  await env.DB.batch([
    env.DB.prepare('DELETE FROM sessions'),
    env.DB.prepare('DELETE FROM users'),
  ]);
});

test('rejectsInvalidClient', async () => {
  expect((await post(await sign(), 'unknown')).status).toBe(400);
});

test('androidSessionRequiresBearer', async () => {
  const response = await post(await sign(), 'android');
  expect(response.status).toBe(200);
  expect((await session()).client).toBe('android');
  const { token } = await response.json<{ token: string }>();
  const request = new Request(url, { headers: { Authorization: token } });
  expect(await readSession(env.DB, request, Date.now())).toBeNull();
});

function sign(claims: JWTPayload = {}) {
  return new SignJWT({
    sub: 'subject',
    email,
    email_verified: true,
    aud: 'addon',
    iss: 'https://accounts.google.com',
    exp: Math.floor(Date.now() / 1000) + 600,
    ...claims,
  })
    .setProtectedHeader({ alg: 'RS256' })
    .sign(keys.privateKey);
}

function post(
  idToken: string,
  client = 'extension',
  config: Parameters<typeof handleRequest>[1] = bindings,
  getKey: Parameters<typeof handleRequest>[2] = jwks,
) {
  return handleRequest(
    new Request(url, {
      method: 'POST',
      body: JSON.stringify({ idToken, client, uid: 'ignored' }),
    }),
    config,
    getKey,
  );
}

async function login(claims?: JWTPayload) {
  const response = await post(await sign(claims));
  expect(response.status).toBe(200);
  return response.json<{ token: string; uid: string; email: string }>();
}

function bearer(token: string) {
  return new Request(url, {
    method: 'DELETE',
    headers: { Authorization: 'Bearer ' + token },
  });
}

async function invalid(token: string) {
  const response = await post(token);
  expect(response.status).toBe(401);
  expect(await response.json()).toEqual({ error: 'invalid_token' });
}

test.each([
  ['rejectsExpiredToken', { exp: 1 }],
  ['rejectsUnknownAudience', { aud: 'unknown' }],
  ['rejectsWrongIssuer', { iss: 'wrong' }],
  ['rejectsUnverifiedEmail', { email_verified: false }],
  ['rejectsStringVerification', { email_verified: 'true' }],
  ['requiresExpiration', { exp: undefined }],
  ['requiresSubject', { sub: '' }],
  ['requiresEmail', { email: '' }],
] as const)('%s', async (_, claims) => {
  await invalid(await sign(claims));
});

test('rejectsTamperedSignature', async () => {
  const token = await sign();
  const offset = token.lastIndexOf('.') + 1;
  await invalid(
    token.slice(0, offset) +
      (token[offset] === 'A' ? 'B' : 'A') +
      token.slice(offset + 1),
  );
});

test('rejectsEmailOutsideAllowList', async () => {
  const response = await post(await sign({ email: 'outside@example.invalid' }));
  expect(response.status).toBe(403);
  expect(await response.json()).toEqual({ error: 'not_allowed' });
  expect(await env.DB.prepare('SELECT uid FROM users').first()).toBeNull();
});

test('secondLoginKeepsUidWhenEmailChanges', async () => {
  const first = await login();
  expect(first.uid).toBeTruthy();
  expect(first.uid).not.toBe('ignored');
  const changed = 'changed@example.invalid';
  const second = await login({
    email: changed,
    aud: 'web',
    iss: 'accounts.google.com',
  });
  expect(second.uid).toBe(first.uid);
  expect(second.email === changed).toBe(true);
  expect(
    (await env.DB.prepare('SELECT email FROM users').first('email')) ===
      changed,
  ).toBe(true);
});

test('migratedUserKeepsItsUid', async () => {
  await env.DB.prepare(
    "INSERT INTO users(uid,google_sub,email,epoch) VALUES ('legacy','subject','','old')",
  ).run();
  expect((await login({ email: 'changed@example.invalid' })).uid).toBe(
    'legacy',
  );
});

async function session() {
  return (await env.DB.prepare('SELECT * FROM sessions').first<{
    token_hash: string;
    created_at: number;
    expires_at: number;
    client: string;
  }>())!;
}

test('storesOnlyTokenHash', async () => {
  const { token } = await login();
  expect(/^[\w-]{43}$/.test(token)).toBe(true);
  const row = await session();
  const hash = await crypto.subtle.digest(
    'SHA-256',
    new TextEncoder().encode(token),
  );
  expect(
    row.token_hash ===
      btoa(String.fromCharCode(...new Uint8Array(hash)))
        .replaceAll('+', '-')
        .replaceAll('/', '_')
        .slice(0, -1),
  ).toBe(true);
  expect(row.client).toBe('extension');
  expect(row.expires_at - row.created_at).toBe(365 * day);
});

test('expiredSessionIsRejected', async () => {
  const request = bearer((await login()).token);
  expect(
    await readSession(env.DB, request, (await session()).expires_at),
  ).toBeNull();
});

test('sessionExtendsAtMostOncePerDay', async () => {
  const { token, uid } = await login();
  const request = bearer(token);
  const { created_at, expires_at } = await session();
  expect(await readSession(env.DB, request, created_at + day)).toEqual({ uid });
  expect((await session()).expires_at).toBe(expires_at);
  await readSession(env.DB, request, created_at + day + 1);
  await readSession(env.DB, request, created_at + day + 2);
  expect((await session()).expires_at).toBe(expires_at + day + 1);
});

test('logoutInvalidatesToken', async () => {
  const request = bearer((await login()).token);
  expect((await handleRequest(request, bindings, jwks)).status).toBe(204);
  expect(await readSession(env.DB, request, Date.now())).toBeNull();
});
test('rejectsOversizedRequest', async () => {
  expect((await post('x'.repeat(1_000_000))).status).toBe(413);
});

test('reportsUnavailableKeys', async () => {
  const response = await post(await sign(), 'extension', bindings, async () => {
    throw new TypeError('fetch failed');
  });
  expect(response.status).toBe(503);
  expect(response.headers.get('Retry-After')).toBe('30');
  expect(await response.json()).toEqual({ error: 'unavailable' });
});

test('allowsClockSkew', async () => {
  const now = Math.floor(Date.now() / 1000);
  await login({ nbf: now + 60 });
  await login({ exp: now - 30 });
  await invalid(await sign({ exp: now - 60 }));
});

test.each(['', undefined])('rejects client IDs setting %s', async (value) => {
  const config = { ...bindings, GOOGLE_CLIENT_IDS: value };
  expect((await post(await sign(), 'extension', config)).status).toBe(401);
});

test.each(['', undefined])(
  'blocks registration for allowlist %s',
  async (value) => {
    const config = { ...bindings, ALLOWED_EMAILS: value };
    expect((await post(await sign(), 'extension', config)).status).toBe(403);
    expect(await env.DB.prepare('SELECT uid FROM users').first()).toBeNull();
  },
);

test('removedEmailStillSignsInBySubject', async () => {
  const { uid } = await login();
  const response = await post(await sign(), 'extension', {
    ...bindings,
    ALLOWED_EMAILS: '',
  });
  expect(response.status).toBe(200);
  expect((await response.json<{ uid: string }>()).uid).toBe(uid);
});

test.each(['HS256', 'none'])('rejects %s', async (alg) => {
  const payload = (await sign()).split('.')[1];
  const input = base64url.encode(JSON.stringify({ alg })) + '.' + payload;
  await invalid(input + (alg === 'none' ? '.' : '.AAAA'));
});

test('failedExtensionKeepsSessionValid', async () => {
  const { token, uid } = await login();
  const { created_at, expires_at } = await session();
  await env.DB.prepare(
    "CREATE TRIGGER fail_extension BEFORE UPDATE ON sessions BEGIN SELECT RAISE(ABORT, 'extension failed'); END",
  ).run();
  try {
    expect(
      await readSession(env.DB, bearer(token), created_at + 2 * day),
    ).toEqual({ uid });
    expect((await session()).expires_at).toBe(expires_at);
  } finally {
    await env.DB.prepare('DROP TRIGGER fail_extension').run();
  }
});
