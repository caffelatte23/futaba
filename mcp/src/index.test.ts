import { createHash } from 'node:crypto';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { Client, InMemoryTransport } from '@modelcontextprotocol/client';
import { SkillsClient } from '@modelcontextprotocol/client/ext/skills';
import { StdioClientTransport } from '@modelcontextprotocol/client/stdio';
import { expect, test, vi } from 'vitest';

import { authenticatedReads } from './auth.ts';
import { createServer } from './index.ts';

import type { NoteReads } from './notes.ts';

async function withClient(
  connect: () => Promise<NoteReads | null>,
  verify: (client: Client) => Promise<void>,
) {
  const [clientTransport, serverTransport] =
    InMemoryTransport.createLinkedPair();
  const server = await createServer(connect);
  const client = new Client({ name: 'futaba-test', version: '1.0.0' });
  await server.connect(serverTransport);
  try {
    await client.connect(clientTransport);
    await verify(client);
  } finally {
    await client.close();
    await server.close();
  }
}

const skillUri = 'skill://futaba-notes/SKILL.md';

test('advertises Skills and resources during initialization', async () => {
  await withClient(async () => null, async (client) => {
    expect(client.getServerCapabilities()).toMatchObject({
      extensions: { 'io.modelcontextprotocol/skills': { directoryRead: true } },
      resources: {},
    });
  });
});

test('lists, gets and reads the bundled skill with a matching digest', async () => {
  const connect = vi.fn<() => Promise<NoteReads | null>>();
  await withClient(connect, async (client) => {
    const skills = new SkillsClient(client);
    const listed = await skills.list();
    const fetched = await skills.get(skillUri);
    expect(listed.skills).toEqual([fetched.skill]);

    const { contents } = await client.readResource({ uri: skillUri });
    const [content] = contents;
    expect(contents).toHaveLength(1);
    expect(content).toMatchObject({ uri: skillUri, mimeType: 'text/markdown' });
    if (!content || !('text' in content)) throw new Error('Expected Markdown');
    const text = content.text;
    const bundledFile = new URL('../skills/futaba-notes/SKILL.md', import.meta.url);
    expect(text).toBe(await readFile(bundledFile, 'utf8'));
    expect(text).toMatch(/^---\r?\nname: futaba-notes\r?\ndescription: .+/);
    expect(text).toContain('search_notes');
    expect(text).toContain('list_labels');
    expect(text).toContain('get_note');
    expect(fetched.skill).toEqual({
      uri: skillUri,
      frontmatter: {
        name: 'futaba-notes',
        description:
          'Futaba のメモをラベルや期間で集め、要点と未決事項を整理して設計やブレインストーミングを始める。',
      },
      resources: [
        {
          uri: skillUri,
          digest: `sha256:${createHash('sha256').update(text).digest('hex')}`,
          size: Buffer.byteLength(text),
        },
      ],
    });
  });
  expect(connect).not.toHaveBeenCalled();
});

test('returns Invalid params for unknown skill and resource URIs', async () => {
  await withClient(async () => null, async (client) => {
    const params = { uri: 'skill://futaba-notes/missing.md' };
    await expect(new SkillsClient(client).get(params.uri)).rejects.toMatchObject({
      code: -32602,
    });
    await expect(client.readResource(params)).rejects.toMatchObject({
      code: -32602,
    });
  });
});

test('toolsRequireLoginMessageWhenNoToken', async () => {
  const signIn = vi.fn<() => Promise<NoteReads>>();
  const connect = authenticatedReads(async () => null, signIn);
  await withClient(connect, async (client) => {
    const { tools } = await client.listTools();
    expect(tools.map(({ name }) => name)).toEqual([
      'search_notes',
      'list_labels',
      'get_note',
    ]);
    for (const { name } of tools) {
      const result = await client.callTool({
        name,
        arguments: name === 'get_note' ? { id: 'one' } : {},
      });
      expect(result).toMatchObject({
        isError: true,
        content: [
          {
            type: 'text',
            text: '`pnpm --filter mcp login` を実行してください',
          },
        ],
      });
    }
  });
  expect(signIn).not.toHaveBeenCalled();
});

test('get_note returns deletedAt even for a trashed note', async () => {
  const time = new Date('2026-11-02T12:00:00Z');
  const note = vi.fn(async (id: string) => ({
    id,
    text: 'In the trash',
    labelIds: ['work'],
    pinned: false,
    createdAt: time,
    updatedAt: time,
    deletedAt: time,
  }));
  await withClient(
    async () => ({
      notes: async () => [],
      labels: async () => [{ id: 'work', name: 'Work', order: 0 }],
      note,
    }),
    async (client) => {
      const result = await client.callTool({
        name: 'get_note',
        arguments: { id: 'one' },
      });
      expect(result.structuredContent).toEqual({
        id: 'one',
        text: 'In the trash',
        labels: ['Work'],
        pinned: false,
        createdAt: time.toISOString(),
        updatedAt: time.toISOString(),
        deletedAt: time.toISOString(),
      });
      expect(note).toHaveBeenCalledExactlyOnceWith('one');
    },
  );
});

test('invalid tool arguments are rejected before reading notes', async () => {
  const connect = vi.fn<() => Promise<NoteReads | null>>();
  await withClient(connect, async (client) => {
    for (const args of [
      { limit: 201 },
      { since: '2026-02-30' },
      { uid: 'other-user' },
    ]) {
      const result = await client.callTool({
        name: 'search_notes',
        arguments: args,
      });
      expect(result.isError).toBe(true);
    }
    const result = await client.callTool({
      name: 'get_note',
      arguments: { id: 'a/b' },
    });
    expect(result.isError).toBe(true);
  });
  expect(connect).not.toHaveBeenCalled();
});

test.each([
  { mode: 'auto', revision: '2026-07-28' },
  { mode: 'legacy', revision: '2025-11-25' },
] as const)(
  'stdio serves $revision from another directory without login or Firebase config',
  async ({ mode, revision }) => {
    const configDir = await mkdtemp(join(tmpdir(), 'futaba-mcp-'));
    const client = new Client(
      { name: 'futaba-test', version: '1.0.0' },
      { versionNegotiation: { mode } },
    );
    const transport = new StdioClientTransport({
      command: process.execPath,
      args: [fileURLToPath(new URL('./index.ts', import.meta.url))],
      cwd: configDir,
      env: { APPDATA: configDir, XDG_CONFIG_HOME: configDir },
      stderr: 'pipe',
    });
    try {
      await client.connect(transport);
      expect(client.getNegotiatedProtocolVersion()).toBe(revision);
      const skills = new SkillsClient(client);
      expect(skills.supported).toBe(true);
      const listed = await skills.list();
      expect(listed.skills.map(({ uri }) => uri)).toEqual([skillUri]);
      const { skill } = await skills.get(skillUri);
      expect((await skills.read(skill)).verified).toBe(true);
      expect((await client.listTools()).tools).toHaveLength(3);
      expect((await client.listResources()).resources).toMatchObject([
        { uri: skillUri, name: 'futaba-notes', mimeType: 'text/markdown' },
      ]);
      expect(await client.callTool({ name: 'list_labels' })).toMatchObject({
        isError: true,
        content: [
          { type: 'text', text: '`pnpm --filter mcp login` を実行してください' },
        ],
      });
    } finally {
      await client.close();
      await rm(configDir, { recursive: true, force: true });
    }
  },
);
