import { createRemoteJWKSet, type JWTVerifyGetKey } from 'jose';

import { parseOps } from './notes/ops.ts';
import { PushConflict, sync } from './notes/store.ts';
import {
  InvalidTokenError,
  UpstreamUnavailableError,
  verifyGoogleIdToken,
} from './platform/google.ts';
import {
  createSession,
  deleteSession,
  readSession,
} from './platform/session.ts';

const googleKeys = createRemoteJWKSet(
  new URL('https://www.googleapis.com/oauth2/v3/certs'),
);

function list(value = '') {
  return value
    .split(',')
    .map((item) => item.trim())
    .filter(Boolean);
}

export async function handleRequest(
  request: Request,
  env: Pick<Env, 'DB'> &
    Partial<Pick<Env, 'ALLOWED_EMAILS' | 'GOOGLE_CLIENT_IDS'>>,
  jwks: JWTVerifyGetKey,
  now = Date.now(),
): Promise<Response> {
  const { pathname } = new URL(request.url);
  if (pathname !== '/v1/session' && pathname !== '/v1/sync')
    return new Response(null, { status: 404 });
  if (pathname === '/v1/session' && request.method === 'DELETE') {
    await deleteSession(env.DB, request);
    return new Response(null, { status: 204 });
  }
  if (request.method !== 'POST') return new Response(null, { status: 405 });

  const session =
    pathname === '/v1/sync' ? await readSession(env.DB, request, now) : null;
  if (pathname === '/v1/sync' && !session)
    return new Response(null, { status: 401 });

  const chunks: Uint8Array[] = [];
  let size = 0;
  if (request.body) {
    for await (const chunk of request.body) {
      size += chunk.byteLength;
      if (size > 1_000_000) return new Response(null, { status: 413 });
      chunks.push(chunk);
    }
  }
  const body = await new Response(new Blob(chunks))
    .json<Record<string, unknown>>()
    .catch(() => null);
  if (session) {
    if (
      !body ||
      typeof body !== 'object' ||
      Array.isArray(body) ||
      (body.since !== null &&
        (typeof body.since !== 'number' ||
          !Number.isSafeInteger(body.since) ||
          body.since < 0)) ||
      (body.epoch !== null &&
        typeof body.epoch !== 'string' &&
        !(body.since === null && body.epoch === undefined)) ||
      typeof body.deviceId !== 'string' ||
      !body.deviceId.trim() ||
      !Array.isArray(body.ops)
    )
      return new Response(null, { status: 400 });
    const { ops, rejected } = parseOps(body.ops);
    const { uid } = session;
    try {
      const result = await sync(
        env.DB,
        uid,
        {
          deviceId: body.deviceId,
          since: body.since,
          epoch: body.epoch ?? null,
          ops,
        },
        rejected,
        now,
      );
      return Response.json(result);
    } catch (error) {
      if (error instanceof PushConflict)
        return new Response(null, { status: 409 });
      throw error;
    }
  }
  const client = body?.client;
  if (client !== 'android' && client !== 'extension') {
    return Response.json({ error: 'invalid_client' }, { status: 400 });
  }
  try {
    if (typeof body?.idToken !== 'string') throw new InvalidTokenError();
    const { sub, email } = await verifyGoogleIdToken(body.idToken, {
      audiences: list(env.GOOGLE_CLIENT_IDS),
      jwks,
    });
    const allowed = list(env.ALLOWED_EMAILS).some(
      (item) => item.toLowerCase() === email.toLowerCase(),
    );
    const uid = allowed
      ? await env.DB.prepare(
          'INSERT INTO users(uid, google_sub, email, epoch) VALUES (?, ?, ?, ?) ' +
            'ON CONFLICT(google_sub) DO UPDATE SET email = excluded.email RETURNING uid',
        )
          .bind(crypto.randomUUID(), sub, email, crypto.randomUUID())
          .first<string>('uid')
      : await env.DB.prepare(
          'UPDATE users SET email = ? WHERE google_sub = ? RETURNING uid',
        )
          .bind(email, sub)
          .first<string>('uid');
    if (!uid) return Response.json({ error: 'not_allowed' }, { status: 403 });
    const token = await createSession(env.DB, uid, client, now);
    return Response.json({ token, uid, email });
  } catch (error) {
    if (error instanceof InvalidTokenError) {
      return Response.json({ error: 'invalid_token' }, { status: 401 });
    }
    if (error instanceof UpstreamUnavailableError) {
      return Response.json(
        { error: 'unavailable' },
        { status: 503, headers: { 'Retry-After': '30' } },
      );
    }
    throw error;
  }
}

export default {
  fetch(request, env) {
    return handleRequest(request, env, googleKeys);
  },
} satisfies ExportedHandler<Env>;
