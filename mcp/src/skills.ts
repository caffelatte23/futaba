import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';

import {
  ErrorCode,
  ListResourcesRequestSchema,
  McpError,
  ReadResourceRequestSchema,
} from '@modelcontextprotocol/sdk/types.js';

import type { Server } from '@modelcontextprotocol/sdk/server/index.js';

export function registerBundledSkill(server: Server) {
  const name = 'futaba-notes';
  const file = 'SKILL.md';
  const uri = `skill://${name}/${file}`;
  const mimeType = 'text/markdown';
  const bytes = readFileSync(new URL(`../skills/${name}/${file}`, import.meta.url));
  const text = bytes.toString('utf8');
  // shortcut: two plain, single-line fields, use a YAML parser if the bundle adds richer frontmatter.
  const [, declaredName, description] = text.match(
    /^---\r?\nname: ([^\r\n]+)\r?\ndescription: ([^\r\n]+)\r?\n---\r?\n/,
  ) ?? [];
  if (declaredName !== name || !description) {
    throw new Error(`Invalid frontmatter in ${name}/${file}`);
  }

  const skill = {
    uri,
    frontmatter: { name, description },
    resources: [
      {
        uri,
        digest: `sha256:${createHash('sha256').update(bytes).digest('hex')}`,
        size: bytes.length,
      },
    ],
  };

  server.registerCapabilities({
    extensions: { 'io.modelcontextprotocol/skills': {} },
    resources: {},
  });
  server.setRequestHandler(ListResourcesRequestSchema, () => ({
    resources: [{ uri, name: file, mimeType }],
  }));
  server.setRequestHandler(ReadResourceRequestSchema, ({ params }) => {
    if (params.uri !== uri) {
      throw new McpError(ErrorCode.InvalidParams, 'Unknown resource URI');
    }
    return { contents: [{ uri, mimeType, text }] };
  });
  server.fallbackRequestHandler = async ({ method, params }) => {
    switch (method) {
      case 'skills/list':
        return { resultType: 'complete', skills: [skill] };
      case 'skills/get':
        if (params?.uri !== uri) {
          throw new McpError(ErrorCode.InvalidParams, 'Unknown skill URI');
        }
        return { resultType: 'complete', skill };
      default:
        throw new McpError(ErrorCode.MethodNotFound, 'Method not found');
    }
  };
}
