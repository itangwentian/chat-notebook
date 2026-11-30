import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { loadConfig } from '../src/config';
import { adminCommand } from '../src/admin';
import { migrate, openDatabase, type Db } from '../src/db';

let db: Db | undefined;
let directory: string | undefined;

afterEach(() => {
  db?.close();
  db = undefined;
  if (directory) fs.rmSync(directory, { recursive: true, force: true });
  directory = undefined;
});

function setup(): { db: Db; config: ReturnType<typeof loadConfig> } {
  directory = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-notebook-admin-'));
  db = openDatabase(path.join(directory, 'data.db'));
  migrate(db);
  const config = loadConfig({ NODE_ENV: 'test', DATA_DIR: directory });
  return { db, config };
}

function insertAccount(instance: Db, accountId: string, status = 'active'): string {
  const id = crypto.randomUUID();
  const now = 1_700_000_000_000;
  instance
    .prepare(
      `INSERT INTO accounts (id, account_id, public_key_spki, status, usage_bytes, created_at, updated_at)
       VALUES (?, ?, ?, ?, 0, ?, ?)`,
    )
    .run(id, accountId, `spki-${accountId}`, status, now, now);
  return id;
}

function insertData(instance: Db, internalId: string, publicAccountId: string): void {
  const now = 1_700_000_000_000;
  const sessionId = crypto.randomUUID();
  instance
    .prepare(
      `INSERT INTO sessions (id, account_id, device_name, platform, refresh_family_id, last_active_at, revoked_at, created_at)
       VALUES (?, ?, 'Pixel', 'android', ?, ?, NULL, ?)`,
    )
    .run(sessionId, internalId, sessionId, now, now);
  instance
    .prepare(
      `INSERT INTO refresh_tokens (token_hash, session_id, family_id, expires_at, used_at, revoked_at, created_at)
       VALUES (?, ?, ?, ?, NULL, NULL, ?)`,
    )
    .run('a'.repeat(64), sessionId, sessionId, now + 1_000_000, now);
  instance
    .prepare(
      `INSERT INTO access_tokens (token_hash, session_id, account_id, expires_at, created_at)
       VALUES (?, ?, ?, ?, ?)`,
    )
    .run('b'.repeat(64), sessionId, internalId, now + 1_000_000, now);
  instance
    .prepare(
      `INSERT INTO auth_challenges (id, account_id, purpose, nonce_hash, expires_at, used_at, created_at)
       VALUES (?, ?, 'login', ?, ?, NULL, ?)`,
    )
    .run('challenge-1', publicAccountId, 'c'.repeat(64), now + 1_000_000, now);
  instance
    .prepare(
      `INSERT INTO conversations (account_id, session_id, digest, versions_json, author, deleted, payload, bytes, updated_at)
       VALUES (?, 'conv-1', NULL, '{}', 'device-a', 0, '{}', 2, ?)`,
    )
    .run(internalId, now);
}

describe('管理命令', () => {
  it('按 accountId 唯一前缀查询，多个匹配或不存在时报错', () => {
    const { db: instance, config } = setup();
    const internalId = insertAccount(instance, `${'a'.repeat(8)}${'0'.repeat(56)}`);
    insertAccount(instance, `${'a'.repeat(8)}${'1'.repeat(56)}`);
    insertAccount(instance, `${'b'.repeat(8)}${'0'.repeat(56)}`);

    const ambiguous = adminCommand(instance, config, 'usage', 'aaaaaaaa');
    expect(ambiguous.exitCode).toBe(2);
    expect(ambiguous.error).toContain('多个账户');

    const unknown = adminCommand(instance, config, 'usage', 'ffff');
    expect(unknown.exitCode).toBe(2);

    const usage = adminCommand(instance, config, 'usage', 'aaaaaaaa0000');
    expect(usage.exitCode).toBe(0);
    expect(usage.result).toMatchObject({ status: 'active', usageBytes: 0, activeSessions: 0 });
    expect(String(usage.result?.accountId)).toContain('…');

    expect(instance.prepare('SELECT COUNT(*) AS count FROM accounts').get()).toMatchObject({ count: 3 });
    expect(internalId).toBeTruthy();
  });

  it('停用立即吊销全部令牌，重新启用不恢复旧会话', () => {
    const { db: instance, config } = setup();
    const accountId = `${'d'.repeat(8)}${'0'.repeat(56)}`;
    const internalId = insertAccount(instance, accountId);
    insertData(instance, internalId, accountId);

    const disabled = adminCommand(instance, config, 'disable', accountId.slice(0, 12));
    expect(disabled.exitCode).toBe(0);
    expect(instance.prepare('SELECT status FROM accounts WHERE id = ?').get(internalId)).toMatchObject({
      status: 'disabled',
    });
    expect(instance.prepare('SELECT COUNT(*) AS count FROM access_tokens').get()).toMatchObject({ count: 0 });
    expect(
      instance.prepare('SELECT COUNT(*) AS count FROM sessions WHERE revoked_at IS NOT NULL').get(),
    ).toMatchObject({ count: 1 });
    expect(
      instance.prepare('SELECT COUNT(*) AS count FROM refresh_tokens WHERE revoked_at IS NOT NULL').get(),
    ).toMatchObject({ count: 1 });

    const enabled = adminCommand(instance, config, 'enable', accountId);
    expect(enabled.exitCode).toBe(0);
    expect(instance.prepare('SELECT status FROM accounts WHERE id = ?').get(internalId)).toMatchObject({
      status: 'active',
    });
    expect(
      instance.prepare('SELECT COUNT(*) AS count FROM sessions WHERE revoked_at IS NULL').get(),
    ).toMatchObject({ count: 0 });
  });

  it('删除账户清理会话、令牌、挑战与笔记', () => {
    const { db: instance, config } = setup();
    const accountId = `${'e'.repeat(8)}${'0'.repeat(56)}`;
    const internalId = insertAccount(instance, accountId);
    insertData(instance, internalId, accountId);

    const removed = adminCommand(instance, config, 'delete', accountId);
    expect(removed.exitCode).toBe(0);
    for (const table of ['accounts', 'sessions', 'access_tokens', 'refresh_tokens', 'auth_challenges', 'conversations']) {
      expect(instance.prepare(`SELECT COUNT(*) AS count FROM ${table}`).get()).toMatchObject({ count: 0 });
    }
  });
});