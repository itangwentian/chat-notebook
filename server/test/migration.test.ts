import { describe, expect, it } from 'vitest';
import { migrate, openDatabase } from '../src/db';

describe('数据库迁移', () => {
  it('空库可迁移，重复执行保持幂等', () => {
    const db = openDatabase(':memory:');
    migrate(db);
    migrate(db);

    const tables = db
      .prepare("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
      .all() as Array<{ name: string }>;
    const names = tables.map((table) => table.name);
    for (const expected of [
      'accounts',
      'access_tokens',
      'auth_challenges',
      'conversations',
      'devices',
      'refresh_tokens',
      'schema_migrations',
      'sessions',
      'share_links',
    ]) {
      expect(names).toContain(expected);
    }
    expect(names).not.toContain('email_tokens');

    const versions = db.prepare('SELECT COUNT(*) AS count FROM schema_migrations').get() as { count: number };
    expect(versions.count).toBe(4);
    const columns = (db.prepare('PRAGMA table_info(conversations)').all() as Array<{ name: string }>)
      .map((column) => column.name);
    expect(columns).toEqual(expect.arrayContaining(['projection_session_id', 'projection_origin_versions_json']));

    const foreignKeys = db.pragma('foreign_keys', { simple: true });
    expect(foreignKeys).toBe(1);
    db.close();
  });

  it('账户表不含邮箱、密码或私钥字段', () => {
    const db = openDatabase(':memory:');
    migrate(db);
    const accountColumns = (
      db.prepare('PRAGMA table_info(accounts)').all() as Array<{ name: string }>
    ).map((column) => column.name);
    for (const forbidden of ['email', 'email_normalized', 'password_hash', 'private_key']) {
      expect(accountColumns).not.toContain(forbidden);
    }
    expect(accountColumns).toContain('public_key_spki');
    expect(accountColumns).toContain('account_id');

    const challengeColumns = (
      db.prepare('PRAGMA table_info(auth_challenges)').all() as Array<{ name: string }>
    ).map((column) => column.name);
    expect(challengeColumns).toContain('nonce_hash');
    expect(challengeColumns).not.toContain('nonce');
    db.close();
  });
});
