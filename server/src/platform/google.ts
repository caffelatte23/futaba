import { errors, jwtVerify, type JWTVerifyGetKey } from 'jose';

export class InvalidTokenError extends Error {}

export class UpstreamUnavailableError extends Error {}

export async function verifyGoogleIdToken(
  token: string,
  options: { audiences: string[]; jwks: JWTVerifyGetKey },
): Promise<{ sub: string; email: string }> {
  const { payload } = await jwtVerify(token, options.jwks, {
    algorithms: ['RS256'],
    issuer: ['https://accounts.google.com', 'accounts.google.com'],
    audience: options.audiences,
    requiredClaims: ['exp'],
    clockTolerance: 60,
  }).catch((error: unknown) => {
    if (
      error instanceof errors.JWTExpired ||
      error instanceof errors.JWTClaimValidationFailed ||
      error instanceof errors.JWSSignatureVerificationFailed ||
      error instanceof errors.JWSInvalid ||
      error instanceof errors.JWTInvalid ||
      error instanceof errors.JOSEAlgNotAllowed ||
      error instanceof errors.JWKSNoMatchingKey ||
      error instanceof errors.JWKSMultipleMatchingKeys ||
      error instanceof errors.JOSENotSupported
    )
      throw new InvalidTokenError();
    throw new UpstreamUnavailableError();
  });
  const { sub, email, email_verified } = payload;
  if (
    typeof sub !== 'string' ||
    !sub.trim() ||
    typeof email !== 'string' ||
    !email.trim() ||
    // Require a boolean claim, deliberately rejecting the string "true".
    email_verified !== true
  ) {
    throw new InvalidTokenError();
  }
  return { sub, email: email.trim() };
}
