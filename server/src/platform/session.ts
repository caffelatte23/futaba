import { base64url } from 'jose';

const day = 86_400_000;

async function hash(token: string) {
  const digest = await crypto.subtle.digest(
    'SHA-256',
    new TextEncoder().encode(token),
  );
  return base64url.encode(new Uint8Array(digest));
}

function bearerHash(request: Request) {
  const token = /^Bearer +([\w-]{43})$/i.exec(
    request.headers.get('Authorization') ?? '',
  )?.[1];
  return token ? hash(token) : null;
}

export async function createSession(
  db: D1Database,
  uid: string,
  client: 'android' | 'extension',
  now: number,
): Promise<string> {
  const token = base64url.encode(crypto.getRandomValues(new Uint8Array(32)));
  await db
    .prepare(
      'INSERT INTO sessions(token_hash, uid, client, created_at, expires_at) VALUES (?, ?, ?, ?, ?)',
    )
    .bind(await hash(token), uid, client, now, now + 365 * day)
    .run();
  return token;
}

export async function readSession(
  db: D1Database,
  request: Request,
  now: number,
): Promise<{ uid: string } | null> {
  const key = await bearerHash(request);
  if (!key) return null;
  const row = await db
    .prepare(
      'SELECT uid, expires_at FROM sessions WHERE token_hash = ? AND expires_at > ?',
    )
    .bind(key, now)
    .first<{ uid: string; expires_at: number }>();
  if (!row) return null;
  if (row.expires_at < now + 364 * day) {
    try {
      await db
        .prepare(
          'UPDATE sessions SET expires_at = ? WHERE token_hash = ? AND expires_at = ?',
        )
        .bind(now + 365 * day, key, row.expires_at)
        .run();
    } catch {
      // The session is valid until its original expiry. Retry on the next request.
    }
  }
  return { uid: row.uid };
}

export async function deleteSession(
  db: D1Database,
  request: Request,
): Promise<void> {
  const key = await bearerHash(request);
  if (key)
    await db
      .prepare('DELETE FROM sessions WHERE token_hash = ?')
      .bind(key)
      .run();
}
