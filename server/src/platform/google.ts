import { jwtVerify, type JWTVerifyGetKey } from 'jose';

export class InvalidTokenError extends Error {}

export async function verifyGoogleIdToken(
  token: string,
  options: { audiences: string[]; jwks: JWTVerifyGetKey },
): Promise<{ sub: string; email: string }> {
  const { payload } = await jwtVerify(token, options.jwks, {
    algorithms: ['RS256'],
    issuer: ['https://accounts.google.com', 'accounts.google.com'],
    audience: options.audiences,
    requiredClaims: ['exp'],
  }).catch(() => {
    throw new InvalidTokenError();
  });
  const { sub, email, email_verified } = payload;
  if (
    typeof sub !== 'string' ||
    !sub.trim() ||
    typeof email !== 'string' ||
    !email.trim() ||
    email_verified !== true
  ) {
    throw new InvalidTokenError();
  }
  return { sub, email: email.trim() };
}
