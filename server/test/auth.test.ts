import crypto from 'node:crypto';
import { afterEach, describe, expect, it } from 'vitest';
import type { FastifyInstance } from 'fastify';
import {
  authHeaders,
  createIdentity,
  createTestContext,
  deleteAccount,
  login,
  noteHeaders,
  refresh,
  register,
  requestChallenge,
  serialized,
  sign,
  type TestContext,
} from './helpers';
import { conversation } from './helpers';

let context: TestContext | undefined;
let app: FastifyInstance | undefined;

afterEach(async () => {
  await app?.close();
  context?.db.close();
  context = undefined;
  app = undefined;
});

function count(ctx: TestContext, table: string): number {
  return (ctx.db.prepare(`SELECT COUNT(*) AS count FROM ${table}`).get() as { count: number }).count;
}

async function loginWith(
  ctx: TestContext,
  identity: ReturnType<typeof createIdentity>,
  challengeId: string,
  nonce: string,
  signature: string,
) {
  return ctx.app.inject({
    method: 'POST',
    url: '/v1/auth/login',
    payload: { challengeId, signature },
  });
}

describe('P-256 身份认证', () => {
  it('同一公钥幂等注册，accountId 为 SPKI 的 SHA-256', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();

    const first = await register(ctx, identity);
    expect(first).toEqual({ accountId: identity.accountId, created: true });
    expect(identity.accountId).toMatch(/^[a-f0-9]{64}$/);
    expect(count(ctx, 'accounts')).toBe(1);

    const second = await register(ctx, identity);
    expect(second).toEqual({ accountId: identity.accountId, created: false });
    expect(count(ctx, 'accounts')).toBe(1);

    const raw = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: identity.publicKeySpki },
    });
    const body = raw.json() as Record<string, unknown>;
    expect(body).not.toHaveProperty('accessToken');
    expect(body).not.toHaveProperty('refreshToken');
  });

  it('非法公钥返回 invalid_payload 且不落库', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;

    const invalidBase64 = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: 'not base64url !!!' },
    });
    expect(invalidBase64.statusCode).toBe(400);
    expect(invalidBase64.json()).toMatchObject({ code: 'invalid_payload' });

    const randomDer = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: crypto.randomBytes(65).toString('base64url') },
    });
    expect(randomDer.statusCode).toBe(400);

    const ed25519 = crypto.generateKeyPairSync('ed25519');
    const edSpki = ed25519.publicKey.export({ type: 'spki', format: 'der' }).toString('base64url');
    const wrongCurve = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: edSpki },
    });
    expect(wrongCurve.statusCode).toBe(400);

    expect(count(ctx, 'accounts')).toBe(0);
  });

  it('注册按来源 IP 限流并返回 Retry-After', async () => {
    const ctx = createTestContext({ RATE_REGISTER_IP_HOURLY: '1' });
    context = ctx;
    app = ctx.app;

    await register(ctx, createIdentity());
    const blocked = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: createIdentity().publicKeySpki },
    });
    expect(blocked.statusCode).toBe(429);
    expect(blocked.json()).toMatchObject({ code: 'rate_limited' });
    expect(blocked.headers['retry-after']).toBeDefined();
  });

  it('未知账户与非法 accountId 的挑战请求', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;

    const unknown = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/challenge',
      payload: { accountId: 'a'.repeat(64) },
    });
    expect(unknown.statusCode).toBe(404);
    expect(unknown.json()).toMatchObject({ code: 'account_not_found' });

    const malformed = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/challenge',
      payload: { accountId: 'not-a-hash' },
    });
    expect(malformed.statusCode).toBe(400);
    expect(malformed.json()).toMatchObject({ code: 'invalid_payload' });
  });

  it('挑战 120 秒过期且只能使用一次', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);

    const expired = await requestChallenge(ctx, identity);
    expect(expired.expiresAt - ctx.now()).toBe(120_000);
    ctx.advance(120_001);
    const signature = sign(identity, `chat-notebook-auth-v1:${expired.challengeId}:${expired.nonce}`);
    const expiredResponse = await loginWith(ctx, identity, expired.challengeId, expired.nonce, signature);
    expect(expiredResponse.statusCode).toBe(401);
    expect(expiredResponse.json()).toMatchObject({ code: 'challenge_expired' });

    const replay = await loginWith(ctx, identity, expired.challengeId, expired.nonce, signature);
    expect(replay.statusCode).toBe(401);
    expect(replay.json()).toMatchObject({ code: 'challenge_used' });

    const fresh = await requestChallenge(ctx, identity);
    const freshSignature = sign(identity, `chat-notebook-auth-v1:${fresh.challengeId}:${fresh.nonce}`);
    const ok = await loginWith(ctx, identity, fresh.challengeId, fresh.nonce, freshSignature);
    expect(ok.statusCode).toBe(200);
    const repeated = await loginWith(ctx, identity, fresh.challengeId, fresh.nonce, freshSignature);
    expect(repeated.statusCode).toBe(401);
    expect(repeated.json()).toMatchObject({ code: 'challenge_used' });
  });

  it('登录成功签发令牌，账户接口只展示掩码 accountId', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity, { deviceName: 'Pixel 8', platform: 'android' });
    expect(session.accountId).toBe(identity.accountId);
    expect(session.expiresIn).toBe(900);
    expect(session.sessionId).toHaveLength(36);

    const accessRow = ctx.db
      .prepare('SELECT token_hash FROM access_tokens LIMIT 1')
      .get() as { token_hash: string };
    expect(accessRow.token_hash).toHaveLength(64);
    expect(accessRow.token_hash).not.toBe(session.accessToken);

    const refreshRow = ctx.db
      .prepare('SELECT token_hash FROM refresh_tokens LIMIT 1')
      .get() as { token_hash: string };
    expect(refreshRow.token_hash).toHaveLength(64);
    expect(refreshRow.token_hash).not.toBe(session.refreshToken);

    const account = await ctx.app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(session.accessToken),
    });
    expect(account.statusCode).toBe(200);
    const body = account.json() as Record<string, unknown>;
    expect(body.accountId).toBe(`${identity.accountId.slice(0, 8)}…${identity.accountId.slice(-8)}`);
    expect(body).not.toHaveProperty('email');
    expect(body).toHaveProperty('createdAt');
    expect(body.activeSessions).toBe(1);
    expect(body.quotas).toMatchObject({
      accountBytes: 52_428_800,
      conversationBytes: 1_048_576,
      conversations: 500,
      manifestBytes: 2_097_152,
    });
  });

  it('伪造签名返回 invalid_signature 且不泄露细节', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    const attacker = createIdentity();
    await register(ctx, identity);

    const challenge = await requestChallenge(ctx, identity);
    const forged = sign(attacker, `chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}`);
    const response = await loginWith(ctx, identity, challenge.challengeId, challenge.nonce, forged);
    expect(response.statusCode).toBe(401);
    const body = response.json() as Record<string, unknown>;
    expect(body).toMatchObject({ code: 'invalid_signature' });
    expect(Object.keys(body).sort()).toEqual(['code', 'message']);
  });

  it('连续 5 次签名失败锁定 15 分钟，超限返回 429', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    const attacker = createIdentity();
    await register(ctx, identity);

    for (let attempt = 0; attempt < 5; attempt += 1) {
      const challenge = await requestChallenge(ctx, identity);
      const forged = sign(attacker, `chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}`);
      const response = await loginWith(ctx, identity, challenge.challengeId, challenge.nonce, forged);
      expect(response.statusCode).toBe(401);
      expect(response.json()).toMatchObject({ code: 'invalid_signature' });
    }

    const fresh = await requestChallenge(ctx, identity);
    const validSignature = sign(identity, `chat-notebook-auth-v1:${fresh.challengeId}:${fresh.nonce}`);
    const locked = await loginWith(ctx, identity, fresh.challengeId, fresh.nonce, validSignature);
    expect(locked.statusCode).toBe(429);
    expect(locked.json()).toMatchObject({ code: 'rate_limited' });
    expect(Number(locked.headers['retry-after'])).toBeGreaterThan(0);

    ctx.advance(15 * 60 * 1000 + 1);
    const recovered = await login(ctx, identity);
    expect(recovered.accessToken).toBeTruthy();
  });

  it('刷新令牌轮换，重放会吊销整个会话族', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);

    const rotated = await refresh(ctx, identity, session.refreshToken);
    expect(rotated.statusCode).toBe(200);
    expect(rotated.body.accessToken).toBeTruthy();
    expect(rotated.body.refreshToken).toBeTruthy();
    expect(rotated.body.accessToken).not.toBe(session.accessToken);
    expect(rotated.body.refreshToken).not.toBe(session.refreshToken);

    const replay = await refresh(ctx, identity, session.refreshToken);
    expect(replay.statusCode).toBe(401);
    expect(replay.body).toMatchObject({ code: 'token_reused' });

    const revokedAccess = await ctx.app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(rotated.body.accessToken!),
    });
    expect(revokedAccess.statusCode).toBe(401);

    const revokedRefresh = await refresh(ctx, identity, rotated.body.refreshToken!);
    expect(revokedRefresh.statusCode).toBe(401);
  });

  it('刷新签名错误返回 invalid_signature，且不会吊销令牌', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    const attacker = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);

    const forged = sign(attacker, `chat-notebook-refresh-v1:${session.refreshToken}`);
    const response = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/refresh',
      payload: { refreshToken: session.refreshToken, signature: forged },
    });
    expect(response.statusCode).toBe(401);
    expect(response.json()).toMatchObject({ code: 'invalid_signature' });

    const ok = await refresh(ctx, identity, session.refreshToken);
    expect(ok.statusCode).toBe(200);
  });

  it('登出吊销当前会话及其访问/刷新令牌', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);

    const logout = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: authHeaders(session.accessToken),
    });
    expect(logout.statusCode).toBe(204);

    const account = await ctx.app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(session.accessToken),
    });
    expect(account.statusCode).toBe(401);

    const refreshAttempt = await refresh(ctx, identity, session.refreshToken);
    expect(refreshAttempt.statusCode).toBe(401);
    expect(refreshAttempt.body).toMatchObject({ code: 'token_invalid' });
  });

  it('会话列表与吊销只能作用于本账户', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    const other = createIdentity();
    await register(ctx, identity);
    await register(ctx, other);
    const first = await login(ctx, identity, { deviceName: 'Pixel 8', platform: 'android' });
    const second = await login(ctx, identity, { deviceName: 'iPad', platform: 'ios' });
    const foreign = await login(ctx, other, { deviceName: 'Other', platform: 'android' });

    // 心跳会把当前会话绑定到稳定设备码，会话列表需回传该设备码供客户端识别本机旧会话。
    const deviceId = 'device-0123456789abcdef';
    const heartbeat = await ctx.app.inject({
      method: 'POST',
      url: '/v1/devices/heartbeat',
      headers: authHeaders(first.accessToken),
      payload: { deviceId, name: 'Pixel 8', platform: 'android' },
    });
    expect(heartbeat.statusCode).toBe(204);

    const listed = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sessions',
      headers: authHeaders(first.accessToken),
    });
    expect(listed.statusCode).toBe(200);
    const sessions = listed.json() as Array<Record<string, unknown>>;
    expect(sessions).toHaveLength(2);
    expect(sessions.find((entry) => entry.id === first.sessionId)).toMatchObject({
      deviceId,
      current: true,
    });
    expect(sessions.find((entry) => entry.id === second.sessionId)).toMatchObject({
      deviceId: null,
      deviceName: 'iPad',
      platform: 'ios',
      current: false,
    });

    const revokeForeign = await ctx.app.inject({
      method: 'DELETE',
      url: `/v1/sessions/${foreign.sessionId}`,
      headers: authHeaders(first.accessToken),
    });
    expect(revokeForeign.statusCode).toBe(404);

    const revoked = await ctx.app.inject({
      method: 'DELETE',
      url: `/v1/sessions/${second.sessionId}`,
      headers: authHeaders(first.accessToken),
    });
    expect(revoked.statusCode).toBe(204);

    const afterRevoke = await ctx.app.inject({
      method: 'GET',
      url: '/v1/sessions',
      headers: authHeaders(first.accessToken),
    });
    expect(afterRevoke.json()).toHaveLength(1);

    const secondAccess = await ctx.app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(second.accessToken),
    });
    expect(secondAccess.statusCode).toBe(401);
  });

  it('访问令牌 15 分钟过期，刷新令牌仍可轮换', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);

    ctx.advance(15 * 60 * 1000 + 1);
    const expired = await ctx.app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(session.accessToken),
    });
    expect(expired.statusCode).toBe(401);
    expect(expired.json()).toMatchObject({ code: 'token_expired' });

    const rotated = await refresh(ctx, identity, session.refreshToken);
    expect(rotated.statusCode).toBe(200);
  });

  it('删除账户必须提供新的挑战签名，缺少时数据不变', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    const attacker = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);
    const { raw, digest } = serialized(conversation('conv-1'));
    await ctx.app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/conv-1',
      headers: noteHeaders({ token: session.accessToken, digest, createOnly: true }),
      payload: raw,
    });

    const missing = await ctx.app.inject({
      method: 'DELETE',
      url: '/v1/account',
      headers: authHeaders(session.accessToken),
    });
    expect([403, 428]).toContain(missing.statusCode);
    expect(count(ctx, 'accounts')).toBe(1);
    expect(count(ctx, 'conversations')).toBe(1);

    const challenge = await requestChallenge(ctx, identity, 'delete_account');
    const forged = sign(attacker, `chat-notebook-delete-account-v1:${challenge.challengeId}:${challenge.nonce}`);
    const wrongSignature = await ctx.app.inject({
      method: 'DELETE',
      url: '/v1/account',
      headers: {
        ...authHeaders(session.accessToken),
        'x-challenge-id': challenge.challengeId,
        'x-challenge-signature': forged,
      },
    });
    expect(wrongSignature.statusCode).toBe(401);
    expect(wrongSignature.json()).toMatchObject({ code: 'invalid_signature' });
    expect(count(ctx, 'accounts')).toBe(1);
    expect(count(ctx, 'conversations')).toBe(1);
  });

  it('删除账户清空全部数据，同一公钥可重新注册为空账户', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);
    const { raw, digest } = serialized(conversation('conv-1'));
    await ctx.app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/conv-1',
      headers: noteHeaders({ token: session.accessToken, digest, createOnly: true }),
      payload: raw,
    });
    const second = await login(ctx, identity);
    expect(count(ctx, 'sessions')).toBe(2);

    const removed = await deleteAccount(ctx, identity, second.accessToken);
    expect(removed.statusCode).toBe(204);

    for (const table of ['accounts', 'sessions', 'access_tokens', 'refresh_tokens', 'auth_challenges', 'conversations']) {
      expect(count(ctx, table)).toBe(0);
    }

    const again = await register(ctx, identity);
    expect(again).toEqual({ accountId: identity.accountId, created: true });
    const fresh = await login(ctx, identity);
    const account = await ctx.app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(fresh.accessToken),
    });
    expect(account.json()).toMatchObject({ usageBytes: 0, activeSessions: 1 });
  });

  it('数据库只保存 nonce/令牌哈希，不含邮箱、密码或私钥字段', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const challenge = await requestChallenge(ctx, identity);
    await login(ctx, identity);

    const challengeRow = ctx.db
      .prepare('SELECT nonce_hash FROM auth_challenges WHERE id = ?')
      .get(challenge.challengeId) as { nonce_hash: string };
    expect(challengeRow.nonce_hash).toHaveLength(64);
    expect(challengeRow.nonce_hash).not.toBe(challenge.nonce);

    for (const table of ['accounts', 'sessions', 'auth_challenges']) {
      const columns = (
        ctx.db.prepare(`PRAGMA table_info(${table})`).all() as Array<{ name: string }>
      ).map((column) => column.name);
      for (const forbidden of ['email', 'email_normalized', 'password_hash', 'private_key', 'nonce']) {
        expect(columns).not.toContain(forbidden);
      }
    }
    const tables = (
      ctx.db.prepare("SELECT name FROM sqlite_master WHERE type = 'table'").all() as Array<{ name: string }>
    ).map((table) => table.name);
    expect(tables).not.toContain('email_tokens');
  });
});