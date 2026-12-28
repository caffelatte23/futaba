import { execFileSync } from 'node:child_process';
import { mkdtemp, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { expect, test } from 'vitest';

import { loadRefreshToken, saveRefreshToken } from './auth.ts';

// Spawns PowerShell for the ACL checks on Windows, which takes several seconds on a busy machine.
test('saves and replaces the refresh token with user-only permissions', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'futaba-token-'));
  const file = join(directory, 'futaba-mcp', 'token.json');
  try {
    expect(await loadRefreshToken(file)).toBeNull();
    await saveRefreshToken('fake-token', file);
    await saveRefreshToken('replacement-test-token', file);
    expect(await loadRefreshToken(file)).toBe('replacement-test-token');
    if (process.platform === 'win32') {
      const valid = execFileSync(
        'powershell.exe',
        [
          '-NoProfile',
          '-NonInteractive',
          '-Command',
          `
        $owner = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
        $rules = (Get-Acl -LiteralPath futaba-mcp/token.json).GetAccessRules(
          $true, $true, [Security.Principal.SecurityIdentifier])
        $rules.Count -eq 1 -and $rules[0].IdentityReference.Value -eq $owner
      `,
        ],
        { cwd: directory, encoding: 'utf8', windowsHide: true },
      );
      expect(valid.trim()).toBe('True');
    } else {
      expect((await stat(file)).mode & 0o777).toBe(0o600);
    }
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
}, 30_000);
