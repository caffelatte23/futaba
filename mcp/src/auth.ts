import { execFile } from 'node:child_process';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import {
  chmod,
  mkdir,
  readFile,
  rename,
  rm,
  writeFile,
} from 'node:fs/promises';
import { createServer } from 'node:http';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { promisify } from 'node:util';

import { getApps, initializeApp } from 'firebase/app';
import {
  getAuth,
  GoogleAuthProvider,
  signInWithCredential,
} from 'firebase/auth';
import { getFirestore } from 'firebase/firestore/lite';

import { firestoreReads, type NoteReads } from './notes.ts';

const execute = promisify(execFile);
const loopback = '127.0.0.1';

function tokenFile() {
  const base =
    process.platform === 'win32'
      ? process.env.APPDATA || join(homedir(), 'AppData', 'Roaming')
      : process.env.XDG_CONFIG_HOME || join(homedir(), '.config');
  return join(base, 'futaba-mcp', 'token.json');
}

export async function loadRefreshToken(
  file = tokenFile(),
): Promise<string | null> {
  try {
    const token: unknown = JSON.parse(await readFile(file, 'utf8'));
    if (
      token &&
      typeof token === 'object' &&
      'refreshToken' in token &&
      typeof token.refreshToken === 'string' &&
      token.refreshToken
    ) {
      return token.refreshToken;
    }
    return null;
  } catch (error) {
    if (
      error instanceof SyntaxError ||
      (error instanceof Error && 'code' in error && error.code === 'ENOENT')
    ) {
      return null;
    }
    throw error;
  }
}

export async function saveRefreshToken(
  refreshToken: string,
  file = tokenFile(),
) {
  const dir = dirname(file);
  await mkdir(dir, { recursive: true, mode: 0o700 });
  if (process.platform === 'win32') {
    // Node's file modes cannot restrict access on Windows. New files inherit this DACL.
    await execute(
      'powershell.exe',
      [
        '-NoProfile',
        '-NonInteractive',
        '-Command',
        `
      $ErrorActionPreference = 'Stop'
      $owner = [Security.Principal.WindowsIdentity]::GetCurrent().User
      $acl = New-Object Security.AccessControl.DirectorySecurity
      $acl.SetAccessRuleProtection($true, $false)
      $rule = New-Object Security.AccessControl.FileSystemAccessRule(
        $owner, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')
      $acl.AddAccessRule($rule)
      ([IO.DirectoryInfo]$PWD.Path).SetAccessControl($acl)
    `,
      ],
      { cwd: dir, windowsHide: true },
    );
  } else {
    await chmod(dir, 0o700);
  }
  const temporary = join(dir, randomUUID());
  try {
    await writeFile(temporary, JSON.stringify({ refreshToken }), {
      mode: 0o600,
      flag: 'wx',
    });
    await rename(temporary, file);
  } finally {
    await rm(temporary, { force: true });
  }
}

function configuration() {
  process.loadEnvFile(new URL('../.env', import.meta.url));
  const {
    GOOGLE_OAUTH_CLIENT_ID: clientId,
    GOOGLE_OAUTH_CLIENT_SECRET: clientSecret,
    WXT_FIREBASE_API_KEY: apiKey,
    WXT_FIREBASE_AUTH_DOMAIN: authDomain,
    WXT_FIREBASE_PROJECT_ID: projectId,
    WXT_FIREBASE_APP_ID: appId,
  } = process.env;
  if (
    !clientId ||
    !clientSecret ||
    !apiKey ||
    !authDomain ||
    !projectId ||
    !appId
  ) {
    throw new Error('Incomplete MCP configuration.');
  }
  return {
    clientId,
    clientSecret,
    firebase: { apiKey, authDomain, projectId, appId },
  };
}

async function exchange(
  config: ReturnType<typeof configuration>,
  grant: Record<string, string>,
) {
  const response = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST',
    body: new URLSearchParams({
      ...grant,
      client_id: config.clientId,
      client_secret: config.clientSecret,
    }),
    redirect: 'error',
    signal: AbortSignal.timeout(30_000),
  });
  const token: unknown = await response.json();
  if (
    response.status === 400 &&
    token &&
    typeof token === 'object' &&
    'error' in token &&
    token.error === 'invalid_grant'
  ) {
    return null;
  }
  if (
    !response.ok ||
    !token ||
    typeof token !== 'object' ||
    !('id_token' in token) ||
    typeof token.id_token !== 'string' ||
    !token.id_token
  ) {
    throw new Error('Google did not return an ID token.');
  }
  return {
    idToken: token.id_token,
    refreshToken:
      'refresh_token' in token && typeof token.refresh_token === 'string'
        ? token.refresh_token
        : undefined,
  };
}

async function signIn(
  config: ReturnType<typeof configuration>,
  idToken: string,
) {
  const app = getApps()[0] ?? initializeApp(config.firebase);
  const { user } = await signInWithCredential(
    getAuth(app),
    GoogleAuthProvider.credential(idToken),
  );
  return { app, uid: user.uid };
}

export async function signInForReads(refreshToken: string) {
  const config = configuration();
  const token = await exchange(config, {
    grant_type: 'refresh_token',
    refresh_token: refreshToken,
  });
  if (!token) return null;
  const { app, uid } = await signIn(config, token.idToken);
  return firestoreReads(getFirestore(app), uid);
}

export function authenticatedReads(
  load: () => Promise<string | null>,
  connect: (refreshToken: string) => Promise<NoteReads | null>,
) {
  let pending: Promise<NoteReads | null> | undefined;
  return () =>
    (pending ??= (async () => {
      let reads: NoteReads | null = null;
      try {
        const refreshToken = await load();
        if (refreshToken) reads = await connect(refreshToken);
        return reads;
      } finally {
        if (!reads) pending = undefined;
      }
    })());
}

async function authorize(clientId: string) {
  const verifier = randomBytes(32).toString('base64url');
  const state = randomBytes(32).toString('base64url');
  const callback = Promise.withResolvers<string>();
  const server = createServer();
  server.listen(0, loopback);
  await once(server, 'listening');
  const port = server.address();
  if (!port || typeof port === 'string') {
    server.close();
    throw new Error('No loopback port available.');
  }

  const redirectUri = `http://${loopback}:${port.port}`;
  server.on('request', (request, response) => {
    const url = URL.parse(request.url ?? '/', redirectUri);
    if (
      !url ||
      request.method !== 'GET' ||
      request.headers.host !== url.host ||
      url.origin !== redirectUri ||
      url.pathname !== '/' ||
      url.searchParams.get('state') !== state
    ) {
      response.writeHead(400).end('Invalid OAuth callback.');
      return;
    }
    const code = url.searchParams.get('code');
    if (!code || url.searchParams.has('error')) {
      response
        .writeHead(400)
        .end(
          'Google authorization failed. Return to the Futaba terminal.',
          () => callback.reject(new Error('Google authorization failed.')),
        );
      return;
    }
    response
      .writeHead(200)
      .end('Return to the Futaba terminal to finish login.', () =>
        callback.resolve(code),
      );
  });

  const url = new URL('https://accounts.google.com/o/oauth2/v2/auth');
  url.search = new URLSearchParams({
    client_id: clientId,
    redirect_uri: redirectUri,
    response_type: 'code',
    scope: 'openid email profile',
    access_type: 'offline',
    prompt: 'consent',
    code_challenge: createHash('sha256').update(verifier).digest('base64url'),
    code_challenge_method: 'S256',
    state,
  }).toString();

  const timeout = setTimeout(
    () => callback.reject(new Error('Google authorization timed out.')),
    180_000,
  );
  try {
    const command =
      process.platform === 'win32'
        ? 'rundll32.exe'
        : process.platform === 'darwin'
          ? 'open'
          : 'xdg-open';
    const args =
      process.platform === 'win32'
        ? ['url.dll,FileProtocolHandler', url.href]
        : [url.href];
    void execute(command, args, { windowsHide: true }).catch(() =>
      callback.reject(new Error('Could not open the browser.')),
    );
    const code = await callback.promise;
    return {
      grant_type: 'authorization_code',
      code,
      redirect_uri: redirectUri,
      code_verifier: verifier,
    };
  } finally {
    clearTimeout(timeout);
    server.close();
    server.closeAllConnections();
  }
}

export async function login() {
  const config = configuration();
  const token = await exchange(config, await authorize(config.clientId));
  if (!token?.refreshToken)
    throw new Error('Google did not return a refresh token.');
  await signIn(config, token.idToken);
  await saveRefreshToken(token.refreshToken);
}
