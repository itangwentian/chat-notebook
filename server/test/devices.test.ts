import { afterEach, describe, expect, it } from 'vitest';
import type { FastifyInstance } from 'fastify';
import { ONLINE_TTL_MS } from '../src/auth';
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

function deviceRows(
  ctx: TestContext,
): Array<{ device_id: string; name: string | null; created_at: number; last_seen_at: number }> {
  return ctx.db
    .prepare('SELECT device_id, name, created_at, last_seen_at FROM devices ORDER BY device_id')
    .all() as Array<{ device_id: string; name: string | null; created_at: number; last_seen_at: number }>;
}

function lastSeenAt(ctx: TestContext, deviceId: string): number {
  const row = ctx.db
    .prepare('SELECT last_seen_at FROM devices WHERE device_id = ?')
    .get(deviceId) as { last_seen_at: number } | undefined;
  if (!row) throw new Error(`设备 ${deviceId} 不存在`);
  return row.last_seen_at;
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

    // 30 秒节流窗口内，鉴权请求不会改写设备的 last_seen_at，
    // 因此列表仍按心跳记录的时间排序：后心跳的 B 在前。
    const throttled = await listDevices(ctx, first.accessToken);
    expect(throttled.map((item) => item.deviceId)).toEqual([DEVICE_B, DEVICE_A]);
    expect(throttled.map((item) => item.current)).toEqual([false, true]);
    expect(throttled.every((item) => item.online)).toBe(true);

    // 达到节流边界后，A 的鉴权请求会刷新自己的 last_seen_at，因此排到最前。
    ctx.advance(29_000);
    const refreshed = await listDevices(ctx, first.accessToken);
    expect(refreshed.map((item) => item.deviceId)).toEqual([DEVICE_A, DEVICE_B]);
    expect(refreshed.map((item) => item.current)).toEqual([true, false]);
    expect(refreshed.every((item) => item.online)).toBe(true);

    const fromB = await listDevices(ctx, second.accessToken);
    expect(fromB.find((item) => item.deviceId === DEVICE_B)?.current).toBe(true);
    expect(fromB.find((item) => item.deviceId === DEVICE_A)?.current).toBe(false);
  });

  it('设备活跃时间戳每 30 秒最多写入一次，恰好达到边界时刷新', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);
    await heartbeat(ctx, session.accessToken, DEVICE_A);

    const initial = lastSeenAt(ctx, DEVICE_A);
    expect(initial).toBe(ctx.now());

    // 距上次写入 29.999 秒，未达到 30 秒边界，不刷新。
    ctx.advance(29_999);
    await listDevices(ctx, session.accessToken);
    expect(lastSeenAt(ctx, DEVICE_A)).toBe(initial);

    // 恰好满 30 秒，刷新到当前时间。
    ctx.advance(1);
    await listDevices(ctx, session.accessToken);
    expect(lastSeenAt(ctx, DEVICE_A)).toBe(initial + 30_000);
  });

  it('持续活跃设备按节流刷新活跃时间，超过在线 TTL 后仍判定为在线', async () => {
    const ctx = createTestContext();
    context = ctx;
    app = ctx.app;
    const identity = createIdentity();
    await register(ctx, identity);
    const session = await login(ctx, identity);
    await heartbeat(ctx, session.accessToken, DEVICE_A);

    const start = ctx.now();
    // 每 20 秒发起一次鉴权请求，持续超过 120 秒在线 TTL。
    for (let elapsed = 0; elapsed < ONLINE_TTL_MS + 20_000; elapsed += 20_000) {
      ctx.advance(20_000);
      const devices = await listDevices(ctx, session.accessToken);
      const device = devices.find((item) => item.deviceId === DEVICE_A);
      expect(device?.online).toBe(true);
      // 节流保证落库时间最多滞后 30 秒，远小于 120 秒在线 TTL。
      expect(ctx.now() - lastSeenAt(ctx, DEVICE_A)).toBeLessThanOrEqual(30_000);
    }
    expect(ctx.now() - start).toBeGreaterThan(ONLINE_TTL_MS);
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