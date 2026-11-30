import { afterEach, describe, expect, it } from 'vitest';
import type { FastifyInstance } from 'fastify';
import { SyncService } from '../src/sync';
import {
  authHeaders,
  conversation,
  createIdentity,
  createTestContext,
  login,
  noteHeaders,
  register,
  serialized,
  type Identity,
  type TestContext,
} from './helpers';

let context: TestContext | undefined;
let app: FastifyInstance | undefined;

afterEach(async () => {
  await app?.close();
  context?.db.close();
  context = undefined;
  app = undefined;
});

function setup(env: Record<string, string> = {}): TestContext {
  context = createTestContext(env);
  app = context.app;
  return context;
}

async function ready(
  env: Record<string, string> = {},
): Promise<{ ctx: TestContext; token: string; identity: Identity }> {
  const ctx = setup(env);
  const identity = createIdentity();
  await register(ctx, identity);
  const session = await login(ctx, identity);
  return { ctx, token: session.accessToken, identity };
}

async function put(
  ctx: TestContext,
  token: string,
  id: string,
  payload: unknown,
  options: { author?: string; versions?: Record<string, number>; createOnly?: boolean; baseDigest?: string | null } = {},
) {
  const { raw, digest } = serialized(payload);
  const headers = noteHeaders({
    token,
    digest,
    ...(options.author ? { author: options.author } : {}),
    ...(options.versions ? { versions: options.versions } : {}),
    ...(options.createOnly ? { createOnly: true } : {}),
    ...(options.baseDigest !== undefined ? { baseDigest: options.baseDigest } : {}),
  });
  return ctx.app.inject({ method: 'PUT', url: `/v1/sync/notes/${id}`, headers, payload: raw });
}

describe('云同步存储与接口', () => {
  it('创建会话、读取清单并取回原始文本', async () => {
    const { ctx, token } = await ready();
    const payload = conversation('conv-1');
    const { raw, digest } = serialized(payload);

    const created = await put(ctx, token, 'conv-1', payload, { createOnly: true });
    expect(created.statusCode).toBe(200);
    expect((created.json() as { entry: { digest: string } }).entry.digest).toBe(digest);

    const manifest = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(token),
    });
    expect(manifest.statusCode).toBe(200);
    expect(manifest.json()).toEqual({
      protocol: 4,
      conversations: [
        {
          id: 'conv-1',
          digest,
          versions: { 'device-a': 1 },
          author: 'device-a',
        },
      ],
    });

    const fetched = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/notes/conv-1',
      headers: authHeaders(token),
    });
    expect(fetched.statusCode).toBe(200);
    expect(fetched.body).toBe(raw);
    expect(fetched.headers['x-sync-digest']).toBe(digest);
    expect(fetched.headers.etag).toBe(`"${digest}"`);
  });

  it('条件更新使用基线摘要，过期基线返回 409 与当前条目', async () => {
    const { ctx, token } = await ready();
    const first = conversation('conv-1');
    const firstSerialized = serialized(first);
    await put(ctx, token, 'conv-1', first, { createOnly: true });

    const second = conversation('conv-1', { title: '第二版', updatedAt: 1_700_000_100_000 });
    const secondSerialized = serialized(second);
    const updated = await put(ctx, token, 'conv-1', second, {
      baseDigest: firstSerialized.digest,
      versions: { 'device-a': 2 },
    });
    expect(updated.statusCode).toBe(200);

    const stale = await put(ctx, token, 'conv-1', conversation('conv-1', { title: '冲突' }), {
      baseDigest: firstSerialized.digest,
      versions: { 'device-a': 3 },
    });
    expect(stale.statusCode).toBe(409);
    const conflict = stale.json() as { code: string; entry: { digest: string } };
    expect(conflict.code).toBe('conflict');
    expect(conflict.entry.digest).toBe(secondSerialized.digest);

    const duplicateCreate = await put(ctx, token, 'conv-1', first, { createOnly: true });
    expect(duplicateCreate.statusCode).toBe(409);
  });

  it('摘要不一致、未知字段、非 JSON 与附件接口都被拒绝', async () => {
    const { ctx, token } = await ready();

    const payload = conversation('conv-1');
    const { raw, digest } = serialized(payload);
    const mismatch = await ctx.app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/conv-1',
      headers: noteHeaders({ token, digest: 'a'.repeat(64), createOnly: true }),
      payload: raw,
    });
    expect(mismatch.statusCode).toBe(400);
    expect(mismatch.json()).toMatchObject({ code: 'digest_mismatch' });

    const withUnknown = conversation('conv-1', { secret: 'x' });
    const unknown = await put(ctx, token, 'conv-1', withUnknown, { createOnly: true });
    expect(unknown.statusCode).toBe(400);
    expect(unknown.json()).toMatchObject({ code: 'invalid_payload' });

    const badMessage = conversation('conv-1');
    (badMessage.messages as Array<Record<string, unknown>>)[0]!.evil = 'x';
    const nestedUnknown = await put(ctx, token, 'conv-1', badMessage, { createOnly: true });
    expect(nestedUnknown.statusCode).toBe(400);

    const binary = await ctx.app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/conv-1',
      headers: { ...noteHeaders({ token, digest, createOnly: true }), 'content-type': 'application/octet-stream' },
      payload: Buffer.from([1, 2, 3, 4]),
    });
    expect(binary.statusCode).toBe(415);

    const attachment = await ctx.app.inject({
      method: 'GET',
      url: '/v1/attachments/some-id',
      headers: authHeaders(token),
    });
    expect(attachment.statusCode).toBe(404);
  });

  it('删除产生墓碑，清单摘要为 null，可按墓碑重建', async () => {
    const { ctx, token } = await ready();
    const payload = conversation('conv-1');
    const { digest } = serialized(payload);
    await put(ctx, token, 'conv-1', payload, { createOnly: true });

    const deleted = await ctx.app.inject({
      method: 'DELETE',
      url: '/v1/sync/notes/conv-1',
      headers: {
        ...authHeaders(token),
        'if-match': digest,
        'x-sync-versions': JSON.stringify({ 'device-a': 2 }),
        'x-sync-author': 'device-a',
      },
    });
    expect(deleted.statusCode).toBe(200);
    expect((deleted.json() as { entry: { digest: null } }).entry.digest).toBeNull();

    const manifest = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(token),
    });
    const entries = (manifest.json() as { conversations: Array<{ id: string; digest: string | null }> }).conversations;
    expect(entries).toEqual([
      { id: 'conv-1', digest: null, versions: { 'device-a': 2 }, author: 'device-a' },
    ]);

    const gone = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/notes/conv-1',
      headers: authHeaders(token),
    });
    expect(gone.statusCode).toBe(404);

    const recreated = await put(ctx, token, 'conv-1', conversation('conv-1', { title: '重建' }), {
      baseDigest: null,
      versions: { 'device-a': 3 },
    });
    expect(recreated.statusCode).toBe(200);
  });

  it('不同账户的数据彼此隔离', async () => {
    const { ctx, token } = await ready();
    await put(ctx, token, 'conv-1', conversation('conv-1'), { createOnly: true });

    const otherIdentity = createIdentity();
    await register(ctx, otherIdentity);
    const other = await login(ctx, otherIdentity);

    const manifest = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(other.accessToken),
    });
    expect(manifest.json()).toEqual({ protocol: 4, conversations: [] });

    const fetched = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/notes/conv-1',
      headers: authHeaders(other.accessToken),
    });
    expect(fetched.statusCode).toBe(404);
  });

  it('单个会话、账户总量与会话数量配额生效', async () => {
    const { ctx, token } = await ready({ QUOTA_CONVERSATION_BYTES: '1024', QUOTA_ACCOUNT_BYTES: '1500' });
    const tooLarge = conversation('conv-1', { title: 'x'.repeat(2000) });
    const largeResponse = await put(ctx, token, 'conv-1', tooLarge, { createOnly: true });
    expect(largeResponse.statusCode).toBe(413);

    const first = conversation('conv-1', { title: 'a'.repeat(600) });
    expect((await put(ctx, token, 'conv-1', first, { createOnly: true })).statusCode).toBe(200);
    const second = conversation('conv-2', { title: 'b'.repeat(600) });
    const over = await put(ctx, token, 'conv-2', second, { createOnly: true });
    expect(over.statusCode).toBe(403);
    expect(over.json()).toMatchObject({ code: 'quota_exceeded' });

    const countLimited: TestContext = createTestContext({ QUOTA_CONVERSATIONS: '1' });
    const countIdentity = createIdentity();
    await register(countLimited, countIdentity);
    const countSession = await login(countLimited, countIdentity);
    expect((await put(countLimited, countSession.accessToken, 'c1', conversation('c1'), { createOnly: true })).statusCode).toBe(200);
    const third = await put(countLimited, countSession.accessToken, 'c2', conversation('c2'), { createOnly: true });
    expect(third.statusCode).toBe(403);
    await countLimited.app.close();
    countLimited.db.close();
  });

  it('磁盘水位不足时拒绝写入', async () => {
    const { ctx, token } = await ready();
    ctx.setDiskFree(0);
    const response = await put(ctx, token, 'conv-1', conversation('conv-1'), { createOnly: true });
    expect(response.statusCode).toBe(503);
    expect(response.json()).toMatchObject({ code: 'disk_full' });
  });

  it('写入请求限流返回 429 与 Retry-After', async () => {
    const { ctx, token } = await ready({ RATE_WRITE_REQUESTS_MINUTE: '2' });
    expect((await put(ctx, token, 'c1', conversation('c1'), { createOnly: true })).statusCode).toBe(200);
    expect((await put(ctx, token, 'c2', conversation('c2'), { createOnly: true })).statusCode).toBe(200);
    const limited = await put(ctx, token, 'c3', conversation('c3'), { createOnly: true });
    expect(limited.statusCode).toBe(429);
    expect(Number(limited.headers['retry-after'])).toBeGreaterThan(0);
  });

  it('过期墓碑会被回收', async () => {
    const { ctx, token, identity } = await ready();
    const payload = conversation('conv-1');
    const { digest } = serialized(payload);
    await put(ctx, token, 'conv-1', payload, { createOnly: true });
    await ctx.app.inject({
      method: 'DELETE',
      url: '/v1/sync/notes/conv-1',
      headers: {
        ...authHeaders(token),
        'if-match': digest,
        'x-sync-versions': JSON.stringify({ 'device-a': 2 }),
        'x-sync-author': 'device-a',
      },
    });

    const sync = new SyncService({ db: ctx.db, config: ctx.config, clock: ctx.now });
    expect(sync.gcTombstones()).toBe(0);
    ctx.advance(31 * 24 * 60 * 60 * 1000);
    expect(sync.gcTombstones()).toBe(1);

    const fresh = await login(ctx, identity);
    const manifest = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(fresh.accessToken),
    });
    expect(manifest.json()).toEqual({ protocol: 4, conversations: [] });
  });
});