import { describe, expect, it } from 'vitest';
import {
  authHeaders,
  createIdentity,
  createTestContext,
  requestChallenge,
  register,
  sign,
} from './helpers';

const ADMIN_TOKEN = 'test-admin-token-123456';

async function loginWithClientInfo(
  context: ReturnType<typeof createTestContext>,
  identity: ReturnType<typeof createIdentity>,
  client: { ip: string; version: string; model: string },
): Promise<string> {
  const challenge = await requestChallenge(context, identity);
  const signature = sign(identity, `chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}`);
  const response = await context.app.inject({
    method: 'POST',
    url: '/v1/auth/login',
    remoteAddress: client.ip,
    headers: { 'x-app-version': client.version, 'x-device-model': client.model },
    payload: { challengeId: challenge.challengeId, signature, deviceName: '测试设备', platform: 'android' },
  });
  expect(response.statusCode).toBe(200);
  return (response.json() as { accessToken: string }).accessToken;
}

describe('维测诊断接口', () => {
  it('未配置 ADMIN_TOKEN 时端点不可用', async () => {
    const context = createTestContext();
    const response = await context.app.inject({
      method: 'GET',
      url: '/v1/admin/diagnostics',
      headers: { 'x-admin-token': ADMIN_TOKEN },
    });
    expect(response.statusCode).toBe(404);
  });

  it('校验管理员令牌', async () => {
    const context = createTestContext({ ADMIN_TOKEN });
    const unauthorized = await context.app.inject({ method: 'GET', url: '/v1/admin/diagnostics' });
    expect(unauthorized.statusCode).toBe(401);
    const wrong = await context.app.inject({
      method: 'GET',
      url: '/v1/admin/diagnostics',
      headers: { 'x-admin-token': 'wrong-token-1234567890' },
    });
    expect(wrong.statusCode).toBe(401);

    const ok = await context.app.inject({
      method: 'GET',
      url: '/v1/admin/diagnostics',
      headers: { 'x-admin-token': ADMIN_TOKEN },
    });
    expect(ok.statusCode).toBe(200);
    expect(ok.headers['cache-control']).toBe('no-store');
  });

  it('返回所有用户的 IP、App 版本、设备型号与最近活跃时间', async () => {
    const context = createTestContext({ ADMIN_TOKEN });
    const alice = createIdentity();
    const bob = createIdentity();
    await register(context, alice);
    await register(context, bob);

    const aliceToken = await loginWithClientInfo(context, alice, {
      ip: '203.0.113.9',
      version: '1.2.3',
      model: 'Pixel 7',
    });
    const bobToken = await loginWithClientInfo(context, bob, {
      ip: '198.51.100.7',
      version: '2.0.0',
      model: 'Xiaomi 14',
    });

    const first = await context.app.inject({
      method: 'GET',
      url: '/v1/admin/diagnostics',
      headers: { 'x-admin-token': ADMIN_TOKEN },
    });
    expect(first.statusCode).toBe(200);
    const report = first.json() as {
      generatedAt: number;
      accounts: Array<{
        accountId: string;
        lastActiveAt: number | null;
        lastIp: string | null;
        appVersion: string | null;
        deviceModel: string | null;
        sessions: Array<{ lastIp: string | null; appVersion: string | null; deviceModel: string | null }>;
      }>;
    };
    expect(report.generatedAt).toBe(context.now());
    expect(report.accounts).toHaveLength(2);
    const aliceReport = report.accounts.find((account) => account.accountId === alice.accountId);
    expect(aliceReport).toMatchObject({
      lastIp: '203.0.113.9',
      appVersion: '1.2.3',
      deviceModel: 'Pixel 7',
      lastActiveAt: context.now(),
    });
    const bobReport = report.accounts.find((account) => account.accountId === bob.accountId);
    expect(bobReport).toMatchObject({
      lastIp: '198.51.100.7',
      appVersion: '2.0.0',
      deviceModel: 'Xiaomi 14',
    });

    // 已登录设备再次请求时刷新最近活跃时间与客户端信息。
    context.advance(60_000);
    const heartbeat = await context.app.inject({
      method: 'GET',
      url: '/v1/sessions',
      remoteAddress: '203.0.113.10',
      headers: {
        ...authHeaders(aliceToken),
        'x-app-version': '1.2.4',
        'x-device-model': 'Pixel 8',
      },
    });
    expect(heartbeat.statusCode).toBe(200);

    const second = await context.app.inject({
      method: 'GET',
      url: '/v1/admin/diagnostics',
      headers: { 'x-admin-token': ADMIN_TOKEN },
    });
    const updated = (second.json() as typeof report).accounts.find(
      (account) => account.accountId === alice.accountId,
    );
    expect(updated).toMatchObject({
      lastIp: '203.0.113.10',
      appVersion: '1.2.4',
      deviceModel: 'Pixel 8',
      lastActiveAt: context.now(),
    });
    expect(bobToken).toBeTruthy();
  });
  it('节流普通鉴权写入，元数据变化立即更新', async () => {
    const context = createTestContext({ ADMIN_TOKEN });
    const identity = createIdentity();
    await register(context, identity);
    const ip = '203.0.113.9';
    const token = await loginWithClientInfo(context, identity, { ip, version: '1.0', model: 'Pixel' });
    const initial = context.now();
    const request = async (version: string) => {
      const response = await context.app.inject({
        method: 'GET', url: '/v1/sessions', remoteAddress: ip,
        headers: { ...authHeaders(token), 'x-app-version': version, 'x-device-model': 'Pixel' },
      });
      expect(response.statusCode).toBe(200);
    };
    const report = async () => {
      const response = await context.app.inject({
        method: 'GET', url: '/v1/admin/diagnostics', headers: { 'x-admin-token': ADMIN_TOKEN },
      });
      expect(response.statusCode).toBe(200);
      return response.json().accounts[0];
    };
    context.advance(10_000);
    await request('1.0');
    expect((await report()).lastActiveAt).toBe(initial);
    context.advance(20_000);
    await request('1.0');
    expect((await report()).lastActiveAt).toBe(context.now());
    context.advance(1_000);
    await request('1.1');
    expect(await report()).toMatchObject({ lastActiveAt: context.now(), appVersion: '1.1' });
  });
});