import fs from 'node:fs';
import path from 'node:path';
import Database from 'better-sqlite3';

export type Db = Database.Database;

interface Migration {
  version: number;
  sql: string;
}

const MIGRATIONS: Migration[] = [
  {
    version: 1,
    sql: `
      CREATE TABLE accounts (
        id TEXT PRIMARY KEY,
        account_id TEXT NOT NULL UNIQUE,
        public_key_spki TEXT NOT NULL UNIQUE,
        status TEXT NOT NULL DEFAULT 'active',
        usage_bytes INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL
      );

      CREATE TABLE auth_challenges (
        id TEXT PRIMARY KEY,
        account_id TEXT NOT NULL,
        purpose TEXT NOT NULL,
        nonce_hash TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        used_at INTEGER,
        created_at INTEGER NOT NULL
      );
      CREATE INDEX idx_auth_challenges_nonce ON auth_challenges(nonce_hash);
      CREATE INDEX idx_auth_challenges_account ON auth_challenges(account_id, purpose);

      CREATE TABLE sessions (
        id TEXT PRIMARY KEY,
        account_id TEXT NOT NULL,
        device_name TEXT,
        platform TEXT,
        refresh_family_id TEXT NOT NULL,
        last_active_at INTEGER NOT NULL,
        revoked_at INTEGER,
        created_at INTEGER NOT NULL,
        FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
      );
      CREATE INDEX idx_sessions_account ON sessions(account_id, revoked_at);
      CREATE INDEX idx_sessions_family ON sessions(refresh_family_id);

      CREATE TABLE refresh_tokens (
        token_hash TEXT PRIMARY KEY,
        session_id TEXT NOT NULL,
        family_id TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        used_at INTEGER,
        revoked_at INTEGER,
        created_at INTEGER NOT NULL,
        FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE
      );
      CREATE INDEX idx_refresh_tokens_family ON refresh_tokens(family_id);

      CREATE TABLE access_tokens (
        token_hash TEXT PRIMARY KEY,
        session_id TEXT NOT NULL,
        account_id TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE,
        FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
      );
      CREATE INDEX idx_access_tokens_expiry ON access_tokens(expires_at);

      CREATE TABLE conversations (
        account_id TEXT NOT NULL,
        session_id TEXT NOT NULL,
        digest TEXT,
        versions_json TEXT NOT NULL,
        author TEXT NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        payload TEXT,
        bytes INTEGER NOT NULL DEFAULT 0,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (account_id, session_id),
        FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
      );
      CREATE INDEX idx_conversations_deleted ON conversations(deleted, updated_at);
    `,
  },
  {
    version: 2,
    sql: `
      CREATE TABLE devices (
        account_id   TEXT NOT NULL,
        device_id    TEXT NOT NULL,
        name         TEXT,
        platform     TEXT,
        created_at   INTEGER NOT NULL,
        last_seen_at INTEGER NOT NULL,
        PRIMARY KEY (account_id, device_id),
        FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
      );

      ALTER TABLE sessions ADD COLUMN device_id TEXT;
      CREATE INDEX idx_sessions_device ON sessions(account_id, device_id);
    `,
  },
  {
    version: 3,
    sql: `
      ALTER TABLE conversations ADD COLUMN projection_session_id TEXT;
      ALTER TABLE conversations ADD COLUMN projection_origin_versions_json TEXT;
    `,
  },
  {
    version: 4,
    sql: `
      CREATE TABLE share_links (
        token       TEXT PRIMARY KEY,
        account_id  TEXT NOT NULL,
        session_id  TEXT NOT NULL,
        enabled     INTEGER NOT NULL DEFAULT 0,
        revoked     INTEGER NOT NULL DEFAULT 0,
        created_at  INTEGER NOT NULL,
        updated_at  INTEGER NOT NULL,
        FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
      );
      CREATE INDEX idx_share_links_session ON share_links(account_id, session_id);
    `,
  },
  {
    version: 5,
    sql: `
      ALTER TABLE sessions ADD COLUMN last_ip TEXT;
      ALTER TABLE sessions ADD COLUMN app_version TEXT;
    `,
  },
  {
    version: 6,
    sql: `
      ALTER TABLE sessions ADD COLUMN device_model TEXT;
    `,
  },
];

export function openDatabase(dataDir: string, fileName = 'chat-notebook.sqlite'): Db {
  let file: string;
  if (dataDir === ':memory:') {
    file = ':memory:';
  } else {
    fs.mkdirSync(dataDir, { recursive: true, mode: 0o750 });
    file = path.join(dataDir, fileName);
  }
  const db = new Database(file);
  db.pragma('foreign_keys = ON');
  db.pragma('busy_timeout = 5000');
  if (file !== ':memory:') {
    db.pragma('journal_mode = WAL');
    db.pragma('synchronous = NORMAL');
  }
  return db;
}

/** 幂等迁移：空库与已迁移库都可重复执行。 */
export function migrate(db: Db): void {
  db.exec(`
    CREATE TABLE IF NOT EXISTS schema_migrations (
      version INTEGER PRIMARY KEY,
      applied_at INTEGER NOT NULL
    );
  `);
  const applied = new Set(
    (db.prepare('SELECT version FROM schema_migrations').all() as Array<{ version: number }>).map((row) => row.version),
  );
  const insert = db.prepare('INSERT INTO schema_migrations (version, applied_at) VALUES (?, ?)');
  const run = db.transaction(() => {
    for (const migration of MIGRATIONS) {
      if (applied.has(migration.version)) continue;
      db.exec(migration.sql);
      insert.run(migration.version, Date.now());
    }
  });
  run();
}
