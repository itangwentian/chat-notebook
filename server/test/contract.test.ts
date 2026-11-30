import { readFileSync } from 'node:fs';
import path from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, describe, expect, it } from 'vitest';
import { sha256Hex } from '../src/security/tokens';
import {
  authHeaders,
  createIdentity,
  createTestContext,
  login,
  noteHeaders,
  register,
  type TestContext,
} from './helpers';

interface ContractConversation {
  id: string;
  canonicalJson: string;
  sha256: string;
  versions: Record<string, number>;
  author: string;
}

interface ContractVectors {
  protocol: number;
  conversations: ContractConversation[];
  tombstone: { id: string; versions: Record<string, number>; author: string };
}

/** 服务端与客户端共用的跨端契约样例（客户端全量测试读取同一文件）。 */
const vectors = JSON.parse(
  readFileSync(path.join(__dirname, 'fixtures', 'contract-vectors.json'), 'utf8'),
) as ContractVectors;

let context: TestContext | undefined;
let app: FastifyInstance | undefined;

afterEach(async () => {
  await app?.close();
  context?.db.close();
  context = undefined;
  app = undefined;
});

async function ready(): Promise<{ ctx: TestContext; token: string }> {
  context = createTestContext();
  app = context.app;
  const identity = createIdentity();
  await register(context, identity);
  const session = await login(context, identity);
  return { ctx: context, token: session.accessToken };
}

describe('跨端契约样例', () => {
  it('样例清单使用协议版本 4', () => {
    expect(vectors.protocol).toBe(4);
  });

  for (const sample of vectors.conversations) {
    it(`按规范 JSON 字节计算摘要并原样存储：${sample.id}`, async () => {
      const raw = Buffer.from(sample.canonicalJson, 'utf8');
      expect(sha256Hex(raw)).toBe(sample.sha256);

      const { ctx, token } = await ready();
      const created = await ctx.app.inject({
        method: 'PUT',
        url: `/v1/sync/notes/${sample.id}`,
        headers: noteHeaders({
          token,
          digest: sample.sha256,
          versions: sample.versions,
          author: sample.author,
          createOnly: true,
        }),
        payload: raw,
      });
      expect(created.statusCode).toBe(200);
      expect((created.json() as { entry: unknown }).entry).toEqual({
        id: sample.id,
        digest: sample.sha256,
        versions: sample.versions,
        author: sample.author,
      });

      const fetched = await ctx.app.inject({
        method: 'GET',
        url: `/v1/sync/notes/${sample.id}`,
        headers: authHeaders(token),
      });
      expect(fetched.statusCode).toBe(200);
      expect(fetched.body).toBe(sample.canonicalJson);

      const manifest = await ctx.app.inject({
        method: 'GET',
        url: '/v1/sync/manifest',
        headers: authHeaders(token),
      });
      expect(manifest.json()).toEqual({
        protocol: 4,
        conversations: [
          { id: sample.id, digest: sample.sha256, versions: sample.versions, author: sample.author },
        ],
      });
    });
  }

  it('删除墓碑沿用版本向量样例并清空摘要', async () => {
    const sample = vectors.conversations[0];
    const { ctx, token } = await ready();
    const created = await ctx.app.inject({
      method: 'PUT',
      url: `/v1/sync/notes/${sample.id}`,
      headers: noteHeaders({
        token,
        digest: sample.sha256,
        versions: sample.versions,
        author: sample.author,
        createOnly: true,
      }),
      payload: Buffer.from(sample.canonicalJson, 'utf8'),
    });
    expect(created.statusCode).toBe(200);

    const deleted = await ctx.app.inject({
      method: 'DELETE',
      url: `/v1/sync/notes/${vectors.tombstone.id}`,
      headers: {
        ...authHeaders(token),
        'x-sync-versions': JSON.stringify(vectors.tombstone.versions),
        'x-sync-author': vectors.tombstone.author,
        'if-match': sample.sha256,
      },
    });
    expect(deleted.statusCode, deleted.body).toBe(200);
    expect((deleted.json() as { entry: unknown }).entry).toEqual({
      id: vectors.tombstone.id,
      digest: null,
      versions: vectors.tombstone.versions,
      author: vectors.tombstone.author,
    });

    const manifest = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(token),
    });
    expect(manifest.json()).toEqual({
      protocol: 4,
      conversations: [
        { id: vectors.tombstone.id, digest: null, versions: vectors.tombstone.versions, author: vectors.tombstone.author },
      ],
    });
  });
});