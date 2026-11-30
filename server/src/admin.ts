import { loadConfig, type AppConfig } from './config';
import { migrate, openDatabase, type Db } from './db';
import { maskAccountId } from './security/tokens';

interface AccountRow {
  id: string;
  account_id: string;
  status: string;
  usage_bytes: number;
  created_at: number;
}

export interface AdminOutcome {
  exitCode: number;
  result?: Record<string, unknown>;
  error?: string;
}

function usage(): void {
  console.error(`用法: npm run admin -- <command> [参数]

命令:
  usage <accountId>    查看账户用量（支持唯一前缀）
  disable <accountId>  停用账户并吊销全部令牌
  enable <accountId>   恢复账户
  delete <accountId>   删除账户及其云端数据
  gc                   立即清理过期墓碑
`);
}

function findAccount(db: Db, reference: string): { account?: AccountRow; matches: string[] } {
  if (!/^[a-f0-9]{1,64}$/.test(reference)) {
    return { matches: [] };
  }
  const rows = db
    .prepare(
      `SELECT id, account_id, status, usage_bytes, created_at
       FROM accounts WHERE account_id LIKE ? ORDER BY account_id`,
    )
    .all(`${reference}%`) as AccountRow[];
  if (rows.length === 1) return { account: rows[0], matches: rows.map((row) => row.account_id) };
  return { matches: rows.map((row) => row.account_id) };
}

export function adminCommand(
  db: Db,
  config: AppConfig,
  command: string,
  argument?: string,
): AdminOutcome {
  if (command === 'gc') {
    const cutoff = Date.now() - config.tombstones.retentionMs;
    const removed = db
      .prepare('DELETE FROM conversations WHERE deleted = 1 AND updated_at < ?')
      .run(cutoff);
    return { exitCode: 0, result: { removed: removed.changes } };
  }

  if (!argument) return { exitCode: 1, error: '缺少 accountId 参数' };
  const found = findAccount(db, argument.toLowerCase());
  if (found.matches.length === 0) {
    return { exitCode: 2, error: '账户不存在' };
  }
  if (found.matches.length > 1) {
    return {
      exitCode: 2,
      error: `accountId 前缀匹配到多个账户: ${found.matches.map(maskAccountId).join(', ')}`,
    };
  }
  const account = found.account!;

  if (command === 'usage') {
    const activeSessions = (
      db
        .prepare('SELECT COUNT(*) AS count FROM sessions WHERE account_id = ? AND revoked_at IS NULL')
        .get(account.id) as { count: number }
    ).count;
    return {
      exitCode: 0,
      result: {
        accountId: maskAccountId(account.account_id),
        status: account.status,
        usageBytes: account.usage_bytes,
        activeSessions,
        createdAt: account.created_at,
      },
    };
  }

  if (command === 'disable' || command === 'enable') {
    const status = command === 'disable' ? 'disabled' : 'active';
    const now = Date.now();
    db.transaction(() => {
      db.prepare('UPDATE accounts SET status = ?, updated_at = ? WHERE id = ?').run(status, now, account.id);
      if (status === 'disabled') {
        db.prepare('UPDATE sessions SET revoked_at = ? WHERE account_id = ? AND revoked_at IS NULL').run(
          now,
          account.id,
        );
        db.prepare('DELETE FROM access_tokens WHERE account_id = ?').run(account.id);
        db.prepare(
          `UPDATE refresh_tokens SET revoked_at = ?
           WHERE revoked_at IS NULL AND session_id IN (SELECT id FROM sessions WHERE account_id = ?)`,
        ).run(now, account.id);
      }
    })();
    return {
      exitCode: 0,
      result: { accountId: maskAccountId(account.account_id), status },
    };
  }

  if (command === 'delete') {
    db.transaction(() => {
      db.prepare('DELETE FROM auth_challenges WHERE account_id = ?').run(account.account_id);
      // 外键级联清理 conversations / sessions / access_tokens / refresh_tokens。
      db.prepare('DELETE FROM accounts WHERE id = ?').run(account.id);
    })();
    return {
      exitCode: 0,
      result: { accountId: maskAccountId(account.account_id), deleted: true },
    };
  }

  return { exitCode: 1, error: `未知命令: ${command}` };
}

export function main(argv: string[] = process.argv.slice(2)): number {
  const [command, argument] = argv;
  if (!command) {
    usage();
    return 1;
  }
  const config = loadConfig();
  const db = openDatabase(config.dataDir);
  migrate(db);
  try {
    const outcome = adminCommand(db, config, command, argument);
    if (outcome.result) console.log(JSON.stringify(outcome.result));
    if (outcome.error) console.error(outcome.error);
    return outcome.exitCode;
  } catch (error) {
    console.error('管理命令执行失败:', (error as Error).message);
    return 1;
  } finally {
    db.close();
  }
}

if (typeof require !== 'undefined' && require.main === module) {
  process.exitCode = main();
}