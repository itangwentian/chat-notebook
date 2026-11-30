import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterAll, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app';
import { loadConfig } from '../src/config';
import { migrate, openDatabase, type Db } from '../src/db';
import {
  authHeaders,
  conversation,
  createIdentity,
  login,
  noteHeaders,
  register,
  serialized,
  type TestContext,
} from './helpers';

const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-notebook-restart-'));
const config = loadConfig({
  NODE_ENV: 'test',
  DATA_DIR: directory,
  REQUIRE_HTTPS: 'false',
  RATE_REGISTER_IP_HOURLY: '1000',
  RATE_REGISTER_IP_DAILY: '1000',
  RATE_CHALLENGE_IP_MINUTE: '1000',
  RATE_CHALLENGE_ACCOUNT_MINUTE: '1000',
  RATE_LOGIN_IP_MINUTE: '1000',
  RATE_WRITE_REQUESTS_MINUTE: '1000',
  RATE_WRITE_BYTES_MINUTE: '104857600',
});

let app: FastifyInstance | undefined;
let db: Db | undefined;

function start(): FastifyInstance {
  db = openDatabase(directory);
  migrate(db);
  app = buildApp({ config, db });
  return app;
}

async function stop(): Promise<void> {
  await app?.close();
  db?.close();
  app = undefined;
  db = undefined;
}

afterAll(async () => {
  await stop();
  fs.rmSync(directory, { recursive: true, force: true });
});

describe('故障恢复：服务端重启', () => {
  it('重启后笔记、用量与访问令牌仍然可用且不产生重复数据', async () => {
    const identity = createIdentity();
    const first = start();
    const context = { app: first } as TestContext;
    await register(context, identity);
    const session = await login(context, identity);

    const payload = conversation('restart-1');
    const { raw, digest } = serialized(payload);
    const created = await first.inject({
      method: 'PUT',
      url: '/v1/sync/notes/restart-1',
      headers: noteHeaders({ token: session.accessToken, digest, createOnly: true }),
      payload: raw,
    });
    expect(created.statusCode).toBe(200);
    await stop();

    const second = start();
    expect(second).toBeDefined();
    const afterRestart = { app: second } as TestContext;

    const manifestWithOldToken = await second.inject({
      method: 'GET',
      url: '/v1/sync/manifest',
      headers: authHeaders(session.accessToken),
    });
    expect(manifestWithOldToken.statusCode).toBe(200);
    expect(manifestWithOldToken.json()).toEqual({
      protocol: 4,
      conversations: [{ id: 'restart-1', digest, versions: { 'device-a': 1 }, author: 'device-a' }],
    });

    const note = await second.inject({
      method: 'GET',
      url: '/v1/sync/notes/restart-1',
      headers: authHeaders(session.accessToken),
    });
    expect(note.statusCode).toBe(200);
    expect(note.body).toBe(raw);

    // 重启后重新挑战登录仍可用，重复注册幂等，不新增账户。
    expect((await register(afterRestart, identity)).created).toBe(false);
    const relogin = await login(afterRestart, identity);
    expect(relogin.accountId).toBe(identity.accountId);
    const account = await second.inject({
      method: 'GET',
      url: '/v1/account',
      headers: authHeaders(relogin.accessToken),
    });
    expect(account.statusCode).toBe(200);
    expect((account.json() as { usageBytes: number }).usageBytes).toBe(Buffer.byteLength(raw, 'utf8'));
    expect(db?.prepare('SELECT COUNT(*) AS count FROM accounts').get()).toEqual({ count: 1 });
  });
});