import { createHash } from 'node:crypto';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js';
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import { ResultSchema } from '@modelcontextprotocol/sdk/types.js';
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
  const server = createServer(connect);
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
      extensions: { 'io.modelcontextprotocol/skills': {} },
      resources: {},
    });
  });
});

test('lists, gets and reads the bundled skill with a matching digest', async () => {
  const connect = vi.fn<() => Promise<NoteReads | null>>();
  await withClient(connect, async (client) => {
    const listed = await client.request({ method: 'skills/list' }, ResultSchema);
    const fetched = await client.request(
      { method: 'skills/get', params: { uri: skillUri } },
      ResultSchema,
    );
    expect(listed.resultType).toBe('complete');
    expect(listed.skills).toEqual([fetched.skill]);
    expect(fetched.resultType).toBe('complete');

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
        description: text.match(/^description: (.+)$/m)?.[1],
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
    await expect(client.request({ method: 'skills/get', params }, ResultSchema))
      .rejects.toMatchObject({ code: -32602 });
    await expect(client.readResource(params)).rejects.toMatchObject({ code: -32602 });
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

test('stdio starts from another directory without login or Firebase config', async () => {
  const configDir = await mkdtemp(join(tmpdir(), 'futaba-mcp-'));
  const client = new Client({ name: 'futaba-test', version: '1.0.0' });
  const transport = new StdioClientTransport({
    command: process.execPath,
    args: [fileURLToPath(new URL('./index.ts', import.meta.url))],
    cwd: configDir,
    env: { APPDATA: configDir, XDG_CONFIG_HOME: configDir },
    stderr: 'pipe',
  });
  try {
    await client.connect(transport);
    expect((await client.listTools()).tools).toHaveLength(3);
    expect((await client.listResources()).resources).toEqual([
      { uri: skillUri, name: 'SKILL.md', mimeType: 'text/markdown' },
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
});
