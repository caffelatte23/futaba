import { fileURLToPath } from 'node:url';

import { McpServer, type Tool } from '@modelcontextprotocol/server';
import { loadSkills } from '@modelcontextprotocol/server/ext/skills/node';
import { serveStdio } from '@modelcontextprotocol/server/stdio';
import { AjvJsonSchemaValidator } from '@modelcontextprotocol/server/validators/ajv';

import {
  authenticatedReads,
  loadRefreshToken,
  login,
  signInForReads,
} from './auth.ts';
import {
  getNote,
  listLabels,
  searchNotes,
  type NoteReads,
  type SearchOptions,
} from './notes.ts';

const validator = new AjvJsonSchemaValidator();

const searchTool = {
  name: 'search_notes',
  description:
    'Search Futaba notes by text, label, or local creation date, newest first.',
  inputSchema: {
    type: 'object',
    additionalProperties: false,
    properties: {
      query: { type: 'string' },
      label: { type: 'string' },
      since: { type: 'string', format: 'date' },
      until: { type: 'string', format: 'date' },
      includeTrashed: { type: 'boolean', default: false },
      limit: { type: 'integer', minimum: 1, maximum: 200, default: 50 },
    },
  },
  annotations: { readOnlyHint: true },
} satisfies Tool;

const labelsTool = {
  name: 'list_labels',
  description: 'List Futaba labels in display order with live note counts.',
  inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  annotations: { readOnlyHint: true },
} satisfies Tool;

const noteTool = {
  name: 'get_note',
  description: 'Read a Futaba note by ID, including notes in the trash.',
  inputSchema: {
    type: 'object',
    additionalProperties: false,
    properties: { id: { type: 'string', pattern: '^[^/]+$', minLength: 1 } },
    required: ['id'],
  },
  annotations: { readOnlyHint: true },
} satisfies Tool;

const parseSearch = validator.getValidator<SearchOptions>(
  searchTool.inputSchema,
);
const parseLabels = validator.getValidator<Record<string, never>>(
  labelsTool.inputSchema,
);
const parseNote = validator.getValidator<{ id: string }>(noteTool.inputSchema);

function toolError(text: string) {
  return { isError: true, content: [{ type: 'text' as const, text }] };
}

export async function createServer(connect: () => Promise<NoteReads | null>) {
  const skills = await loadSkills(
    fileURLToPath(new URL('../skills/', import.meta.url)),
    { strict: true },
  );
  const server = new McpServer(
    { name: 'futaba', version: '1.2.0' },
    { capabilities: { tools: {} } },
  );
  skills.attach(server);
  server.server.setRequestHandler('tools/list', () => ({
    tools: [searchTool, labelsTool, noteTool],
  }));
  server.server.setRequestHandler('tools/call', async ({ params }) => {
    const args = params.arguments ?? {};
    let read: (reads: NoteReads) => Promise<Record<string, unknown> | null>;
    switch (params.name) {
      case 'search_notes': {
        const parsed = parseSearch(args);
        if (!parsed.valid) return toolError('Invalid search_notes arguments.');
        read = (reads) => searchNotes(reads, parsed.data);
        break;
      }
      case 'list_labels':
        if (!parseLabels(args).valid)
          return toolError('list_labels takes no arguments.');
        read = listLabels;
        break;
      case 'get_note': {
        const parsed = parseNote(args);
        if (
          !parsed.valid ||
          parsed.data.id === '.' ||
          parsed.data.id === '..'
        ) {
          return toolError('Provide a Futaba note ID.');
        }
        read = (reads) => getNote(reads, parsed.data.id);
        break;
      }
      default:
        return toolError('Unknown Futaba tool.');
    }

    try {
      const reads = await connect();
      if (!reads)
        return toolError('`pnpm --filter mcp login` を実行してください');
      const result = await read(reads);
      if (!result) return toolError('Futaba note not found.');
      return {
        content: [{ type: 'text', text: JSON.stringify(result) }],
        structuredContent: result,
      };
    } catch {
      return toolError(
        'Futaba could not read notes. Check your MCP configuration and connection.',
      );
    }
  });
  return server;
}

if (import.meta.main) {
  if (process.argv[2] === 'login') {
    try {
      await login();
      console.error('Futaba MCP にログインしました。');
    } catch {
      console.error(
        'Futaba MCP にログインできませんでした。mcp/.env と OAuth クライアントの設定を確認してください。',
      );
      process.exitCode = 1;
    }
  } else {
    const connect = authenticatedReads(loadRefreshToken, signInForReads);
    serveStdio(() => createServer(connect));
  }
}
