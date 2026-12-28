import { createRemoteJWKSet, type JWTVerifyGetKey } from 'jose';

import {
  InvalidTokenError,
  UpstreamUnavailableError,
  verifyGoogleIdToken,
} from './platform/google.ts';
import { createSession, deleteSession } from './platform/session.ts';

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
): Promise<Response> {
  if (new URL(request.url).pathname !== '/v1/session')
    return new Response(null, { status: 404 });
  if (request.method === 'DELETE') {
    await deleteSession(env.DB, request);
    return new Response(null, { status: 204 });
  }
  if (request.method !== 'POST') return new Response(null, { status: 405 });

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
    .json<{ idToken?: unknown; client?: unknown }>()
    .catch(() => null);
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
    const token = await createSession(env.DB, uid, client, Date.now());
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
