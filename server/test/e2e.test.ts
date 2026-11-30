import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { sha256Hex } from '../src/security/tokens';
import {
  createIdentity,
  createTestContext,
  sign,
  type Identity,
  type TestContext,
} from './helpers';

/**
 * tasks 9.1：在真实 HTTP 上模拟两台设备（同一恢复身份、各自会话）走完
 * 注册 → 挑战登录 → 首次合并 → 并发编辑 → 删除 → 剩余清单收敛。
 */
let context: TestContext | undefined;
let app: FastifyInstance | undefined;
let baseUrl = '';

interface Reply {
  status: number;
  headers: Headers;
  text: string;
  json: () => unknown;
}

async function call(method: string, path: string, options: { token?: string; headers?: Record<string, string>; body?: string } = {}): Promise<Reply> {
  const headers: Record<string, string> = { ...(options.headers ?? {}) };
  if (options.token) headers.authorization = `Bearer ${options.token}`;
  const response = await fetch(`${baseUrl}${path}`, { method, headers, body: options.body });
  const text = await response.text();
  return { status: response.status, headers: response.headers, text, json: () => JSON.parse(text) };
}

async function loginDevice(identity: Identity, deviceName: string): Promise<string> {
  const registered = await call('POST', '/v1/auth/register', {
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ publicKey: identity.publicKeySpki, deviceName }),
  });
  expect(registered.status).toBe(200);

  const challenge = await call('POST', '/v1/auth/challenge', {
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ accountId: identity.accountId }),
  });
  expect(challenge.status).toBe(200);
  const { challengeId, nonce } = challenge.json() as { challengeId: string; nonce: string };
  const signature = sign(identity, `chat-notebook-auth-v1:${challengeId}:${nonce}`);
  const session = await call('POST', '/v1/auth/login', {
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ challengeId, signature, deviceName }),
  });
  expect(session.status).toBe(200);
  return (session.json() as { accessToken: string }).accessToken;
}

function message(id: string, text: string): Record<string, unknown> {
  return {
    id,
    role: 'user',
    rawContent: text,
    currentContent: text,
    contentVersion: 1,
    createdAt: 1_700_000_000_000,
    updatedAt: 1_700_000_000_000,
    isDeleted: false,
    formatSegments: [],
    attachments: [],
  };
}

function payload(id: string, messages: Record<string, unknown>[], extra: Record<string, unknown> = {}) {
  return {
    id,
    title: '联调会话',
    createdAt: 1_700_000_000_000,
    updatedAt: 1_700_000_000_000,
    messages,
    editHistory: [],
    quotes: [],
    reactions: [],
    mergeRelations: [],
    messageMerges: [],
    document: null,
    ...extra,
  };
}

async function put(
  token: string,
  id: string,
  raw: string,
  versions: Record<string, number>,
  author: string,
  base: { createOnly?: boolean; baseDigest?: string | null },
): Promise<Reply> {
  const headers: Record<string, string> = {
    'content-type': 'application/json',
    'x-sync-digest': sha256Hex(Buffer.from(raw, 'utf8')),
    'x-sync-versions': JSON.stringify(versions),
    'x-sync-author': author,
  };
  if (base.createOnly) headers['if-none-match'] = '*';
  else headers['if-match'] = base.baseDigest ?? 'null';
  return call('PUT', `/v1/sync/notes/${id}`, { token, headers, body: raw });
}

async function manifest(token: string) {
  const reply = await call('GET', '/v1/sync/manifest', { token });
  expect(reply.status).toBe(200);
  return reply.json() as { protocol: number; conversations: Array<{ id: string; digest: string | null }> };
}

beforeAll(async () => {
  context = createTestContext();
  app = context.app;
  await app.listen({ port: 0, host: '127.0.0.1' });
  const address = app.server.address();
  if (typeof address === 'string' || address === null) throw new Error('未能获取监听地址');
  baseUrl = `http://127.0.0.1:${address.port}`;
});

afterAll(async () => {
  await app?.close();
  context?.db.close();
});

describe('两台设备联调收敛', () => {
  it('首次合并、并发编辑、删除后清单一致且不携带附件字节', async () => {
    const identity = createIdentity();
    const deviceA = await loginDevice(identity, 'device-a');
    const deviceB = await loginDevice(identity, 'device-b');

    // 设备 A 首次创建会话。
    const created = payload('e2e-conversation', [message('m1', '来自设备 A')]);
    const createdRaw = JSON.stringify(created);
    const createdDigest = sha256Hex(Buffer.from(createdRaw, 'utf8'));
    const createdReply = await put(deviceA, 'e2e-conversation', createdRaw, { 'device-a': 1 }, 'device-a', { createOnly: true });
    expect(createdReply.status).toBe(200);

    // 设备 B 拉取后追加消息并提交。
    const pulled = await call('GET', '/v1/sync/notes/e2e-conversation', { token: deviceB });
    expect(pulled.status).toBe(200);
    expect(sha256Hex(Buffer.from(pulled.text, 'utf8'))).toBe(createdDigest);
    const merged = payload('e2e-conversation', [message('m1', '来自设备 A'), message('m2', '来自设备 B')]);
    const mergedRaw = JSON.stringify(merged);
    const mergedDigest = sha256Hex(Buffer.from(mergedRaw, 'utf8'));
    const mergedReply = await put(
      deviceB,
      'e2e-conversation',
      mergedRaw,
      { 'device-a': 1, 'device-b': 1 },
      'device-b',
      { baseDigest: createdDigest },
    );
    expect(mergedReply.status).toBe(200);

    // 两台设备基于同一基线并发提交：一个成功，另一个收到 409 后重拉收敛。
    const base = (await manifest(deviceA)).conversations[0].digest;
    const fromA = payload('e2e-conversation', [message('m1', '来自设备 A'), message('m2', '来自设备 B'), message('m3', '并发 A')]);
    const fromB = payload('e2e-conversation', [message('m1', '来自设备 A'), message('m2', '来自设备 B'), message('m4', '并发 B')]);
    const rawA = JSON.stringify(fromA);
    const rawB = JSON.stringify(fromB);
    const [replyA, replyB] = await Promise.all([
      put(deviceA, 'e2e-conversation', rawA, { 'device-a': 2, 'device-b': 1 }, 'device-a', { baseDigest: base }),
      put(deviceB, 'e2e-conversation', rawB, { 'device-a': 1, 'device-b': 2 }, 'device-b', { baseDigest: base }),
    ]);
    expect([replyA.status, replyB.status].sort()).toEqual([200, 409]);

    const winner = replyA.status === 200 ? 'a' : 'b';
    const winnerRaw = winner === 'a' ? rawA : rawB;
    const winnerDigest = sha256Hex(Buffer.from(winnerRaw, 'utf8'));
    const winnerEntry = (winner === 'a' ? replyA : replyB).json() as { entry: { digest: string } };
    expect(winnerEntry.entry.digest).toBe(winnerDigest);

    // 失败方模拟客户端重拉合并（按消息 id 排序），版本向量取并集后重试。
    const latest = await call('GET', '/v1/sync/notes/e2e-conversation', { token: winner === 'a' ? deviceB : deviceA });
    const latestBody = latest.json() as { messages: Array<{ id: string }> };
    const retriedMessages = [...latestBody.messages, message(winner === 'a' ? 'm4' : 'm3', '重试消息')].sort((x, y) => x.id.localeCompare(y.id));
    const retried = payload('e2e-conversation', retriedMessages);
    const retriedRaw = JSON.stringify(retried);
    const retriedDigest = sha256Hex(Buffer.from(retriedRaw, 'utf8'));
    const retriedReply = await put(
      winner === 'a' ? deviceB : deviceA,
      'e2e-conversation',
      retriedRaw,
      { 'device-a': 2, 'device-b': 2 },
      winner === 'a' ? 'device-b' : 'device-a',
      { baseDigest: winnerDigest },
    );
    expect(retriedReply.status).toBe(200);

    // 三端（两台设备与服务器）清单摘要一致。
    const serverNote = await call('GET', '/v1/sync/notes/e2e-conversation', { token: deviceA });
    expect(sha256Hex(Buffer.from(serverNote.text, 'utf8'))).toBe(retriedDigest);
    expect((await manifest(deviceA)).conversations).toEqual([{ id: 'e2e-conversation', digest: retriedDigest, versions: { 'device-a': 2, 'device-b': 2 }, author: winner === 'a' ? 'device-b' : 'device-a' }]);
    expect((await manifest(deviceB)).conversations).toEqual((await manifest(deviceA)).conversations);

    // 附件只同步元数据：GET 只返回 sha256 与大小，不含二进制字段。
    const withAttachment = payload('e2e-attachment', [
      {
        ...message('m1', '文件'),
        attachments: [
          {
            id: 'att-1',
            kind: 'file',
            mimeType: 'application/pdf',
            durationMs: 0,
            createdAt: 1_700_000_000_000,
            content: { sha256: '0'.repeat(64), sizeBytes: 2048 },
            fileName: 'spec.pdf',
          },
        ],
      },
    ]);
    const attachmentRaw = JSON.stringify(withAttachment);
    const attachmentReply = await put(
      deviceA,
      'e2e-attachment',
      attachmentRaw,
      { 'device-a': 1 },
      'device-a',
      { baseDigest: null },
    );
    expect(attachmentReply.status).toBe(200);
    const attachmentBody = JSON.parse((await call('GET', '/v1/sync/notes/e2e-attachment', { token: deviceB })).text) as {
      messages: Array<{ attachments: Array<{ content: Record<string, unknown> }> }>;
    };
    expect(Object.keys(attachmentBody.messages[0].attachments[0].content).sort()).toEqual(['sha256', 'sizeBytes']);
    expect(attachmentBody.messages[0].attachments[0].content.sizeBytes).toBe(2048);

    // 二进制上传被拒绝。
    const binary = await call('PUT', '/v1/sync/notes/binary', {
      token: deviceA,
      headers: { 'content-type': 'application/octet-stream', 'x-sync-digest': '0'.repeat(64), 'x-sync-versions': '{"device-a":1}', 'x-sync-author': 'device-a', 'if-none-match': '*' },
      body: 'binary-bytes',
    });
    expect(binary.status).toBe(415);

    // 删除同步为墓碑，两侧清单一致且摘要为空。
    const deleteReply = await call('DELETE', '/v1/sync/notes/e2e-conversation', {
      token: deviceB,
      headers: { 'x-sync-versions': JSON.stringify({ 'device-a': 3, 'device-b': 3 }), 'x-sync-author': 'device-b', 'if-match': retriedDigest },
    });
    expect(deleteReply.status).toBe(200);
    expect((deleteReply.json() as { entry: { digest: string | null } }).entry.digest).toBeNull();
    const afterDelete = await manifest(deviceA);
    expect(afterDelete.conversations).toEqual([
      { id: 'e2e-attachment', digest: sha256Hex(Buffer.from(attachmentRaw, 'utf8')), versions: { 'device-a': 1 }, author: 'device-a' },
      { id: 'e2e-conversation', digest: null, versions: { 'device-a': 3, 'device-b': 3 }, author: 'device-b' },
    ]);
    expect((await manifest(deviceB)).conversations).toEqual(afterDelete.conversations);

    // 用量与剩余内容字节一致。
    const account = await call('GET', '/v1/account', { token: deviceB });
    expect(account.status).toBe(200);
    expect((account.json() as { usageBytes: number }).usageBytes).toBe(Buffer.byteLength(attachmentRaw, 'utf8'));
  });
});