import { afterEach, describe, expect, it } from 'vitest';
import type { FastifyInstance } from 'fastify';
import { authHeaders, createIdentity, createTestContext, login, register, type TestContext } from './helpers';

let context: TestContext | undefined;
let app: FastifyInstance | undefined;

afterEach(async () => {
  await app?.close();
  context?.db.close();
  context = undefined;
  app = undefined;
});

const DEVICE_A = 'a'.repeat(32);
const DEVICE_B = 'b'.repeat(32);

async function heartbeat(
  ctx: TestContext,
  token: string,
  deviceId: string,
  extra: { name?: string; platform?: string } = {},
) {
  return ctx.app.inject({
    method: 'POST',
    url: '/v1/devices/heartbeat',
    headers: authHeaders(token),
    payload: { deviceId, ...extra },
  });
}

async function listDevices(ctx: TestContext, token: string) {
  const response = await ctx.app.inject({
    method: 'GET',
    url: '/v1/devices',
    headers: authHeaders(token),
  });
  expect(response.statusCode).toBe(200);
  return (response.json() as {
    devices: Array<{
      deviceId: string;
      name: string | null;
      platform: string | null;
      createdAt: number;
      lastSeenAt: number;
      online: boolean;
      current: boolean;
    }>;
  }).devices;
}

function deviceRows(ctx: TestContext): Array<{ device_id: string; name: string | null; created_at: number }> {
  return ctx.db
    .prepare('SELECT device_id, name, created_at FROM devices ORDER BY device_id')
    .all() as Array<{ device_id: string; name: string | null; created_at: number }>;
}

describe('设备注册表', () => {
  it('心跳幂等：重复心跳只保留一行且 created_at 不变，name 更新', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);

    const first = await heartbeat(ctx, session.accessToken, DEVICE_A, {
      name: '旧名字',
      platform: 'android',
    });
    expect(first.statusCode).toBe(204);
    const createdAt = deviceRows(ctx)[0]!.created_at;

    ctx.advance(5_000);
    const second = await heartbeat(ctx, session.accessToken, DEVICE_A, { name: '新名字' });
    expect(second.statusCode).toBe(204);

    const rows = deviceRows(ctx);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ device_id: DEVICE_A, name: '新名字', created_at: createdAt });
  });

  it('多设备列表：各自 current，按 last_seen_at 倒序并显示在线', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const first = await login(ctx, identity);
    const second = await login(ctx, identity);
    await heartbeat(ctx, first.accessToken, DEVICE_A, { name: '手机' });
    ctx.advance(1_000);
    await heartbeat(ctx, second.accessToken, DEVICE_B, { name: '平板' });

    // 本次请求通过 A 的令牌鉴权，会把 A 的 last_seen_at 刷新到最新，因此 A 排在最前。
    const fromA = await listDevices(ctx, first.accessToken);
    expect(fromA.map((item) => item.deviceId)).toEqual([DEVICE_A, DEVICE_B]);
    expect(fromA.map((item) => item.current)).toEqual([true, false]);
    expect(fromA.every((item) => item.online)).toBe(true);

    const fromB = await listDevices(ctx, second.accessToken);
    expect(fromB.find((item) => item.deviceId === DEVICE_B)?.current).toBe(true);
    expect(fromB.find((item) => item.deviceId === DEVICE_A)?.current).toBe(false);
  });

  it('超过 120 秒无鉴权请求的设备显示离线', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const first = await login(ctx, identity);
    const second = await login(ctx, identity);
    await heartbeat(ctx, first.accessToken, DEVICE_A);
    await heartbeat(ctx, second.accessToken, DEVICE_B);

    ctx.advance(120_001);
    const devices = await listDevices(ctx, first.accessToken);
    const deviceA = devices.find((item) => item.deviceId === DEVICE_A);
    const deviceB = devices.find((item) => item.deviceId === DEVICE_B);
    // 请求本身通过 A 的令牌鉴权，A 被刷新为在线；B 已超时。
    expect(deviceA?.online).toBe(true);
    expect(deviceB?.online).toBe(false);
  });

  it('设备退出登录后，其他设备列表立即显示离线', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const first = await login(ctx, identity);
    const second = await login(ctx, identity);
    await heartbeat(ctx, first.accessToken, DEVICE_A);
    await heartbeat(ctx, second.accessToken, DEVICE_B);

    const logout = await ctx.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: authHeaders(second.accessToken),
    });
    expect(logout.statusCode).toBe(204);

    const devices = await listDevices(ctx, first.accessToken);
    expect(devices.find((item) => item.deviceId === DEVICE_B)?.online).toBe(false);
    expect(devices.find((item) => item.deviceId === DEVICE_A)?.online).toBe(true);
  });

  it('移除其他设备会立即吊销其会话，当前设备返回 409', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const first = await login(ctx, identity);
    const second = await login(ctx, identity);
    await heartbeat(ctx, first.accessToken, DEVICE_A);
    await heartbeat(ctx, second.accessToken, DEVICE_B);

    const removeCurrent = await ctx.app.inject({
      method: 'DELETE',
      url: `/v1/devices/${DEVICE_A}`,
      headers: authHeaders(first.accessToken),
    });
    expect(removeCurrent.statusCode).toBe(409);
    expect((removeCurrent.json() as { code: string }).code).toBe('CANNOT_REMOVE_CURRENT');

    const removeOther = await ctx.app.inject({
      method: 'DELETE',
      url: `/v1/devices/${DEVICE_B}`,
      headers: authHeaders(first.accessToken),
    });
    expect(removeOther.statusCode).toBe(204);

    const revoked = await ctx.app.inject({
      method: 'GET',
      url: '/v1/devices',
      headers: authHeaders(second.accessToken),
    });
    expect(revoked.statusCode).toBe(401);

    const devices = await listDevices(ctx, first.accessToken);
    expect(devices.map((item) => item.deviceId)).toEqual([DEVICE_A]);
  });

  it('不同账号的设备互不可见', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const alice = createIdentity();
    const bob = createIdentity();
    await register(ctx, alice);
    await register(ctx, bob);
    const aliceSession = await login(ctx, alice);
    const bobSession = await login(ctx, bob);
    await heartbeat(ctx, aliceSession.accessToken, DEVICE_A);
    await heartbeat(ctx, bobSession.accessToken, DEVICE_B);

    const aliceDevices = await listDevices(ctx, aliceSession.accessToken);
    expect(aliceDevices.map((item) => item.deviceId)).toEqual([DEVICE_A]);
    const bobDevices = await listDevices(ctx, bobSession.accessToken);
    expect(bobDevices.map((item) => item.deviceId)).toEqual([DEVICE_B]);
  });

  it('升级前创建的老会话心跳后被绑定为当前设备', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);

    const before = ctx.db
      .prepare('SELECT device_id FROM sessions WHERE id = ?')
      .get(session.sessionId) as { device_id: string | null };
    expect(before.device_id).toBeNull();

    await heartbeat(ctx, session.accessToken, DEVICE_A);
    const after = ctx.db
      .prepare('SELECT device_id FROM sessions WHERE id = ?')
      .get(session.sessionId) as { device_id: string | null };
    expect(after.device_id).toBe(DEVICE_A);

    const devices = await listDevices(ctx, session.accessToken);
    expect(devices).toHaveLength(1);
    expect(devices[0]?.current).toBe(true);
  });
});