import { Writable } from 'node:stream';
import { afterEach, describe, expect, it } from 'vitest';
import type { FastifyInstance } from 'fastify';
import { buildApp } from '../src/app';
import { loadConfig } from '../src/config';
import { migrate, openDatabase, type Db } from '../src/db';
import {
  authHeaders,
  conversation,
  createIdentity,
  createTestContext,
  login,
  noteHeaders,
  register,
  requestChallenge,
  serialized,
  sign,
  type TestContext,
} from './helpers';

let context: TestContext | undefined;
let app: FastifyInstance | undefined;
let db: Db | undefined;

afterEach(async () => {
  await app?.close();
  context?.db.close();
  db?.close();
  context = undefined;
  app = undefined;
  db = undefined;
});

describe('防护、隐私与运维基础', () => {
  it('安全响应头与 HTTPS 强制', async () => {
    context = createTestContext({ REQUIRE_HTTPS: 'true', TRUST_PROXY: 'true', PUBLIC_BASE_URL: 'https://notes.example.com' });
    app = context.app;
    const identity = createIdentity();

    const health = await app.inject({ method: 'GET', url: '/healthz' });
    expect(health.statusCode).toBe(200);

    const blocked = await app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: identity.publicKeySpki },
    });
    expect(blocked.statusCode).toBe(403);
    expect(blocked.json()).toMatchObject({ code: 'https_required' });

    const allowed = await app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      headers: { 'x-forwarded-proto': 'https' },
      payload: { publicKey: identity.publicKeySpki },
    });
    expect(allowed.statusCode).toBe(200);
    expect(allowed.headers['strict-transport-security']).toContain('max-age=');
    expect(allowed.headers['x-content-type-options']).toBe('nosniff');
    expect(allowed.headers['referrer-policy']).toBe('no-referrer');
    expect(allowed.headers['cache-control']).toBe('no-store');
  });

  it('启用 CAPTCHA 钩子时注册与登录需要额外令牌', async () => {
    context = createTestContext({ CAPTCHA_ENABLED: 'true' });
    app = context.app;
    const identity = createIdentity();

    const missing = await app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      payload: { publicKey: identity.publicKeySpki },
    });
    expect(missing.statusCode).toBe(403);
    expect(missing.json()).toMatchObject({ code: 'captcha_required' });

    const passed = await app.inject({
      method: 'POST',
      url: '/v1/auth/register',
      headers: { 'x-captcha-token': 'solved' },
      payload: { publicKey: identity.publicKeySpki },
    });
    expect(passed.statusCode).toBe(200);

    const noCaptchaLogin = await app.inject({
      method: 'POST',
      url: '/v1/auth/login',
      payload: { challengeId: 'x', signature: 'y' },
    });
    expect(noCaptchaLogin.statusCode).toBe(403);
    expect(noCaptchaLogin.json()).toMatchObject({ code: 'captcha_required' });
  });

  it('访问令牌、刷新令牌与挑战 nonce 只以哈希形式存储', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const challenge = await requestChallenge(ctx, identity);
    const session = await login(ctx, identity);

    const access = ctx.db
      .prepare('SELECT token_hash FROM access_tokens LIMIT 1')
      .get() as { token_hash: string };
    const refreshToken = ctx.db
      .prepare('SELECT token_hash FROM refresh_tokens LIMIT 1')
      .get() as { token_hash: string };
    expect(access.token_hash).toHaveLength(64);
    expect(access.token_hash).not.toBe(session.accessToken);
    expect(refreshToken.token_hash).toHaveLength(64);
    expect(refreshToken.token_hash).not.toBe(session.refreshToken);

    const sessionColumns = (
      ctx.db.prepare('PRAGMA table_info(sessions)').all() as Array<{ name: string }>
    ).map((column) => column.name);
    expect(sessionColumns).not.toContain('refresh_token_hash');

    const challengeRow = ctx.db
      .prepare('SELECT nonce_hash FROM auth_challenges WHERE id = ?')
      .get(challenge.challengeId) as { nonce_hash: string };
    expect(challengeRow.nonce_hash).toHaveLength(64);
    expect(challengeRow.nonce_hash).not.toBe(challenge.nonce);
  });

  it('请求日志不包含 accountId、nonce、签名、令牌或笔记正文', async () => {
    const logs: string[] = [];
    const stream = new Writable({
      write(chunk, _encoding, callback) {
        logs.push(String(chunk));
        callback();
      },
    });
    const config = loadConfig({
      NODE_ENV: 'test',
      DATA_DIR: ':memory:',
      RATE_REGISTER_IP_HOURLY: '1000',
      RATE_REGISTER_IP_DAILY: '1000',
      RATE_CHALLENGE_IP_MINUTE: '1000',
      RATE_CHALLENGE_ACCOUNT_MINUTE: '1000',
      RATE_LOGIN_IP_MINUTE: '1000',
    });
    db = openDatabase(':memory:');
    migrate(db);
    app = buildApp({ config, db, logger: { level: 'info', stream } as never });
    const ctx = { app, db, config } as TestContext;

    const identity = createIdentity();
    await register(ctx, identity);
    const challenge = await requestChallenge(ctx, identity);
    const signature = sign(
      identity,
      `chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}`,
    );
    const loginResponse = await app.inject({
      method: 'POST',
      url: '/v1/auth/login',
      payload: { challengeId: challenge.challengeId, signature },
    });
    expect(loginResponse.statusCode).toBe(200);
    const session = loginResponse.json() as { accessToken: string; refreshToken: string };

    const title = '绝密笔记标题-9f3a';
    const { raw, digest } = serialized(conversation('secret-note', { title }));
    await app.inject({
      method: 'PUT',
      url: '/v1/sync/notes/secret-note',
      headers: noteHeaders({ token: session.accessToken, digest, createOnly: true }),
      payload: raw,
    });
    await app.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(session.accessToken),
    });

    const output = logs.join('\n');
    expect(output.length).toBeGreaterThan(0);
    expect(output).not.toContain(identity.accountId);
    expect(output).not.toContain(challenge.nonce);
    expect(output).not.toContain(signature);
    expect(output).not.toContain(session.accessToken);
    expect(output).not.toContain(session.refreshToken);
    expect(output).not.toContain(title);
    expect(output).not.toContain(identity.publicKeySpki);
  });
});