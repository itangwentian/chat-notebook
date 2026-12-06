import { afterEach, describe, expect, it } from 'vitest';
import type { FastifyInstance } from 'fastify';
import { gzipSync } from 'node:zlib';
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

it('接受并原样保存手动消息顺序，拒绝非法顺序', async () => {
    const { ctx, token } = await ready();
    const payload = conversation('conv-order', { messageOrder: ['conv-order-m1'] });
    const created = await put(ctx, token, 'conv-order', payload, { createOnly: true });
    expect(created.statusCode, created.body).toBe(200);

    const fetched = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/notes/conv-order',
      headers: authHeaders(token),
    });
    expect(fetched.statusCode).toBe(200);
    expect(JSON.parse(fetched.body)).toMatchObject({ messageOrder: ['conv-order-m1'] });

    for (const messageOrder of [[1], [''], ['a', 'a']]) {
      const invalid = conversation(`conv-order-${messageOrder.join('-')}`, { messageOrder });
      const response = await put(ctx, token, `conv-order-${messageOrder.join('-')}`, invalid, { createOnly: true });
      expect(response.statusCode, response.body).toBe(400);
      expect(response.json()).toMatchObject({ code: 'invalid_payload' });
    }
  });

  it('单条写入跳过未知字段消息，保留已同步的原消息和相关记录，并使用实际摘要', async () => {
    const { ctx, token, identity } = await ready();
    const observer = (await login(ctx, identity, { deviceName: '另一台设备' })).accessToken;
    const id = 'compat-single';
    const original = conversation(id);
    delete original.reminders; // Android 客户端省略空提醒列表。
    const first = (original.messages as Array<Record<string, unknown>>)[0]!;
    const previousQuote = { messageId: first.id, quotedMessageId: 'other', preview: '旧引用' };
    original.quotes = [previousQuote];
    const base = serialized(original).digest;
    expect((await put(ctx, token, id, original, { createOnly: true })).statusCode).toBe(200);

    const supported = { ...first, id: 'z-good', currentContent: '正常更新' };
    const incoming = {
      ...original,
      messages: [{ ...first, currentContent: '不得上传', future: {} }, supported],
      quotes: [{ ...previousQuote, preview: '不得上传的引用' }],
      document: { content: '不得上传的整理文本' },
    };
    const update = await put(ctx, token, id, incoming, { baseDigest: base, versions: { 'device-a': 2 } });
    expect(update.statusCode).toBe(200);
    const { entry } = update.json();
    // 上传端保持本地完整版本较新；其他设备能收到兼容版本。
    expect(entry.versions).toEqual({ 'device-a': 1 });
    const manifest = async (accessToken: string) => (await ctx.app.inject({
      method: 'GET', url: '/v1/sync/manifest', headers: authHeaders(accessToken),
    })).json().conversations[0];
    expect(await manifest(token)).toEqual(entry);
    expect(await manifest(observer)).toMatchObject({
      digest: entry.digest, versions: { 'device-a': 1, ':server-projection': 1 },
    });
    const fetched = await ctx.app.inject({ method: 'GET', url: `/v1/sync/notes/${id}`, headers: authHeaders(token) });
    const expected = { ...original, messages: [first, supported] };
    expect(fetched.json()).toEqual(expected);
    expect(entry.digest).toBe(serialized(expected).digest);
    expect(fetched.headers['x-sync-digest']).toBe(entry.digest);
    expect(fetched.body).not.toContain('不得上传');

    const retried = await put(ctx, token, id, incoming, {
      baseDigest: entry.digest,
      versions: { 'device-a': 2 },
    });
    expect(retried.json().entry).toEqual(entry);

    const allSupported = { ...incoming, messages: [{ ...first, currentContent: '已兼容' }, supported], document: null };
    const full = await put(ctx, token, id, allSupported, {
      baseDigest: entry.digest,
      versions: { 'device-a': 3 },
    });
    expect(full.statusCode).toBe(200);
    expect(full.json().entry.digest).toBe(serialized(allSupported).digest);
    expect(full.json().entry.versions).toEqual({ 'device-a': 3, ':server-projection': 1 });
    expect(await manifest(token)).toEqual(await manifest(observer));
  });

  it('批量写入隔离含未知消息字段的条目，不把新消息、附件或关联记录残留到云端', async () => {
    const { ctx, token } = await ready();
    const mixed = conversation('compat-mixed');
    const message = (mixed.messages as Array<Record<string, unknown>>)[0]!;
    mixed.messages = [
      { ...message, id: 'bad-a', future: ['私有数据'],
        attachments: [{ id: '私有附件', binary: '私有内容' }] },
      { ...message, id: 'bad-b', linkCard: { url: 'https://example.org/', future: true } },
      { ...message, id: 'good' },
    ];
    mixed.reactions = [{ messageId: 'bad-a', emoji: 'x' }, { messageId: 'good', emoji: 'y' }];
    mixed.quotes = [{ messageId: 'good', quotedMessageId: 'bad-b', preview: '私有预览' }];
    const payloads = [mixed, conversation('compat-unrelated')];
    const response = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/batch',
      headers: authHeaders(token),
      payload: {
        items: payloads.map((note) => {
          const { raw, digest } = serialized(note);
          return { id: note.id, payload: raw, digest, versions: { 'device-a': 1 }, author: 'device-a',
            createOnly: true, baseDigest: null };
        }),
      },
    });
    expect(response.statusCode).toBe(200);
    expect(response.json().results.map((x: { status: string }) => x.status)).toEqual(['applied', 'applied']);
    const saved = await ctx.app.inject({
      method: 'GET', url: '/v1/sync/notes/compat-mixed', headers: authHeaders(token),
    });
    expect(saved.json()).toMatchObject({
      messages: [{ id: 'good' }], reactions: [{ messageId: 'good', emoji: 'y' }], quotes: [],
    });
    expect(saved.body).not.toContain('私有');
  });

  it('消息字段类型错误时跳过该气泡，其他消息与其他会话照常同步', async () => {
    const { ctx, token } = await ready();
    const mixed = conversation('type-error');
    const message = (mixed.messages as Array<Record<string, unknown>>)[0]!;
    mixed.messages = [
      { ...message, id: 'bad', currentContent: 123 },
      { ...message, id: 'good', currentContent: '正常' },
    ];
    mixed.reactions = [{ messageId: 'bad', emoji: 'x' }, { messageId: 'good', emoji: 'y' }];
    const unrelated = conversation('type-error-other');
    const response = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/batch',
      headers: authHeaders(token),
      payload: {
        items: [mixed, unrelated].map((note) => {
          const { raw, digest } = serialized(note);
          return { id: note.id, payload: raw, digest, versions: { 'device-a': 1 }, author: 'device-a',
            createOnly: true, baseDigest: null };
        }),
      },
    });
    expect(response.statusCode).toBe(200);
    expect(response.json().results.map((x: { status: string }) => x.status)).toEqual(['applied', 'applied']);
    const saved = await ctx.app.inject({
      method: 'GET', url: '/v1/sync/notes/type-error', headers: authHeaders(token),
    });
    expect(saved.json()).toMatchObject({
      messages: [{ id: 'good' }], reactions: [{ messageId: 'good', emoji: 'y' }],
    });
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

  it('清单支持 ETag 条件请求，内容未变返回 304', async () => {
    const { ctx, token } = await ready();
    await put(ctx, token, 'conv-1', conversation('conv-1'), { createOnly: true });

    const first = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(token),
    });
    expect(first.statusCode).toBe(200);
    const etag = first.headers.etag;
    expect(typeof etag).toBe('string');

    const cached = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: { ...authHeaders(token), 'if-none-match': String(etag) },
    });
    expect(cached.statusCode).toBe(304);
    expect(cached.body).toBe('');

    await put(ctx, token, 'conv-2', conversation('conv-2'), { createOnly: true });
    const changed = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: { ...authHeaders(token), 'if-none-match': String(etag) },
    });
    expect(changed.statusCode).toBe(200);
    expect(changed.headers.etag).not.toBe(etag);
  });

  it('批量拉取一次返回多个会话，缺失项与账户隔离正确', async () => {
    const { ctx, token } = await ready();
    const first = conversation('conv-1');
    const second = conversation('conv-2');
    const firstRaw = serialized(first).raw;
    const secondRaw = serialized(second).raw;
    await put(ctx, token, 'conv-1', first, { createOnly: true });
    await put(ctx, token, 'conv-2', second, { createOnly: true });

    const fetched = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/fetch',
      headers: authHeaders(token),
      payload: { ids: ['conv-1', 'conv-2', 'conv-missing'] },
    });
    expect(fetched.statusCode).toBe(200);
    const notes = (fetched.json() as { notes: Array<{ id: string; payload: string | null }> }).notes;
    expect(notes).toHaveLength(3);
    expect(notes[0]).toMatchObject({ id: 'conv-1', payload: firstRaw });
    expect(notes[1]).toMatchObject({ id: 'conv-2', payload: secondRaw });
    expect(notes[2]).toMatchObject({ id: 'conv-missing', entry: null, payload: null });

    const otherIdentity = createIdentity();
    await register(ctx, otherIdentity);
    const other = await login(ctx, otherIdentity);
    const isolated = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/fetch',
      headers: authHeaders(other.accessToken),
      payload: { ids: ['conv-1'] },
    });
    expect((isolated.json() as { notes: Array<{ payload: string | null }> }).notes[0]!.payload).toBeNull();
  });

  it('批量提交逐项返回 applied / conflict / error，且支持删除', async () => {
    const { ctx, token } = await ready();
    const original = conversation('conv-1');
    const originalDigest = serialized(original).digest;
    await put(ctx, token, 'conv-1', original, { createOnly: true });

    const updated = conversation('conv-1', { title: '批量更新', updatedAt: 1_700_000_200_000 });
    const updatedRaw = serialized(updated).raw;
    const updatedDigest = serialized(updated).digest;
    const created = conversation('conv-2');
    const createdSerialized = serialized(created);
    const invalid = conversation('conv-3', { secret: 'x' });

    const batch = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/batch',
      headers: authHeaders(token),
      payload: {
        items: [
          {
            id: 'conv-1',
            payload: updatedRaw,
            digest: updatedDigest,
            versions: { 'device-a': 2 },
            author: 'device-a',
            baseDigest: originalDigest,
          },
          {
            id: 'conv-2',
            payload: createdSerialized.raw,
            digest: createdSerialized.digest,
            versions: { 'device-a': 1 },
            author: 'device-a',
            baseDigest: null,
            createOnly: true,
          },
          {
            id: 'conv-1',
            payload: serialized(original).raw,
            digest: serialized(original).digest,
            versions: { 'device-a': 3 },
            author: 'device-a',
            baseDigest: originalDigest,
          },
          {
            id: 'conv-3',
            payload: serialized(invalid).raw,
            digest: serialized(invalid).digest,
            versions: { 'device-a': 1 },
            author: 'device-a',
            baseDigest: null,
            createOnly: true,
          },
        ],
      },
    });
    expect(batch.statusCode).toBe(200);
    const results = (batch.json() as {
      results: Array<{ id: string; status: string; entry?: { digest: string | null }; code?: string }>;
    }).results;
    expect(results.map((result) => result.status)).toEqual(['applied', 'applied', 'conflict', 'error']);
    expect(results[0]!.entry?.digest).toBe(updatedDigest);
    expect(results[2]!.entry?.digest).toBe(updatedDigest);
    expect(results[3]!.code).toBe('invalid_payload');

    const removal = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/batch',
      headers: authHeaders(token),
      payload: {
        items: [
          {
            id: 'conv-2',
            payload: null,
            digest: null,
            versions: { 'device-a': 2 },
            author: 'device-a',
            baseDigest: createdSerialized.digest,
          },
        ],
      },
    });
    expect(removal.statusCode).toBe(200);
    expect((removal.json() as { results: Array<{ status: string; entry: { digest: null } }> }).results[0])
      .toMatchObject({ status: 'applied', entry: { digest: null } });
  });

  it('批量提交按条目数计入写入限流', async () => {
    const { ctx, token } = await ready({ RATE_WRITE_REQUESTS_MINUTE: '2' });
    const items = ['c1', 'c2', 'c3'].map((id) => {
      const payload = conversation(id);
      const encoded = serialized(payload);
      return {
        id,
        payload: encoded.raw,
        digest: encoded.digest,
        versions: { 'device-a': 1 },
        author: 'device-a',
        baseDigest: null,
        createOnly: true,
      };
    });
    const limited = await ctx.app.inject({
      method: 'POST',
      url: '/v1/sync/notes/batch',
      headers: authHeaders(token),
      payload: { items },
    });
    expect(limited.statusCode).toBe(429);
    expect(Number(limited.headers['retry-after'])).toBeGreaterThan(0);
  });

  it('接受 gzip 压缩的请求体，摘要按解压后的内容校验', async () => {
    const { ctx, token } = await ready();
    const payload = conversation('conv-1', { title: '压缩请求' });
    const { raw, digest } = serialized(payload);

    const accepted = await ctx.app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/conv-1',
      headers: {
        ...noteHeaders({ token, digest, createOnly: true }),
        'content-encoding': 'gzip',
      },
      payload: gzipSync(Buffer.from(raw, 'utf8')),
    });
    expect(accepted.statusCode).toBe(200);
    expect((accepted.json() as { entry: { digest: string } }).entry.digest).toBe(digest);

    const corrupted = await ctx.app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/conv-2',
      headers: {
        ...noteHeaders({ token, digest, createOnly: true }),
        'content-encoding': 'gzip',
      },
      payload: Buffer.from('not-gzip'),
    });
    expect(corrupted.statusCode).toBe(400);
  });
});
