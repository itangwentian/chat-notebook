import crypto from 'node:crypto';
import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';
import { SlidingWindowLimiter, enforceLimit } from './rateLimit';
import {
  buildAuthMessage,
  buildDeleteAccountMessage,
  buildRefreshMessage,
  hashToken,
  isValidAccountId,
  parseP256PublicKey,
  randomToken,
  sha256Hex,
  verifyP256Signature,
} from './security/tokens';

export type ChallengePurpose = 'login' | 'delete_account';

/** 设备最近一次鉴权请求在此时长内视为在线。 */
export const ONLINE_TTL_MS = 120_000;
/** 普通鉴权请求的活跃信息最多每 30 秒持久化一次。 */
const ACTIVITY_WRITE_INTERVAL_MS = 30_000;

export interface AuthContext {
  /** 账户内部主键（accounts.id），供同步等内部逻辑使用。 */
  accountId: string;
  /** 对外账户标识：sha256(SPKI DER) 的小写十六进制。 */
  publicAccountId: string;
  sessionId: string;
  status: string;
}

export interface IssuedSession {
  accessToken: string;
  refreshToken: string;
  expiresIn: number;
  accountId: string;
  sessionId: string;
}

export interface ChallengeResult {
  challengeId: string;
  nonce: string;
  expiresAt: number;
}

export interface SessionSummary {
  id: string;
  deviceId: string | null;
  deviceName: string | null;
  platform: string | null;
  createdAt: number;
  lastActiveAt: number;
  current: boolean;
}

export interface DeviceSummary {
  deviceId: string;
  name: string | null;
  platform: string | null;
  createdAt: number;
  lastSeenAt: number;
  online: boolean;
  current: boolean;
}

export interface AccountSummary {
  accountId: string;
  status: string;
  usageBytes: number;
  createdAt: number;
  activeSessions: number;
}

/** 请求上下文中的可观测信息：用于维测记录最近的 IP 与 App 版本。 */
export interface RequestMeta {
  ip?: string;
  appVersion?: string;
  deviceModel?: string;
}

export interface DiagnosticsSession {
  sessionId: string;
  deviceName: string | null;
  platform: string | null;
  deviceModel: string | null;
  lastIp: string | null;
  appVersion: string | null;
  lastActiveAt: number;
  createdAt: number;
  revoked: boolean;
}

export interface DiagnosticsAccount {
  accountId: string;
  status: string;
  createdAt: number;
  /** 所有会话中最近一次活跃时间；无会话时为 null。 */
  lastActiveAt: number | null;
  /** 代表性会话（优先未吊销且最近活跃）记录的 IP。 */
  lastIp: string | null;
  appVersion: string | null;
  deviceModel: string | null;
  sessions: DiagnosticsSession[];
}

export interface DiagnosticsReport {
  generatedAt: number;
  accounts: DiagnosticsAccount[];
}

interface AccountRow {
  id: string;
  account_id: string;
  public_key_spki: string;
  status: string;
  usage_bytes: number;
  created_at: number;
  updated_at: number;
}

interface ChallengeRow {
  id: string;
  account_id: string;
  purpose: string;
  nonce_hash: string;
  expires_at: number;
  used_at: number | null;
  created_at: number;
}

interface SessionRow {
  id: string;
  account_id: string;
  device_id: string | null;
  device_name: string | null;
  platform: string | null;
  refresh_family_id: string;
  last_active_at: number;
  revoked_at: number | null;
  created_at: number;
}

interface DiagnosticsRow {
  account_id: string;
  status: string;
  created_at: number;
  session_id: string | null;
  device_name: string | null;
  platform: string | null;
  last_active_at: number | null;
  last_ip: string | null;
  app_version: string | null;
  device_model: string | null;
  revoked_at: number | null;
  session_created_at: number | null;
}

interface RefreshTokenRow {
  token_hash: string;
  session_id: string;
  family_id: string;
  expires_at: number;
  used_at: number | null;
  revoked_at: number | null;
  created_at: number;
}

interface AccessTokenRow {
  accountId: string;
  publicAccountId: string;
  status: string;
  sessionId: string;
  deviceId: string | null;
  revokedAt: number | null;
  expiresAt: number;
  lastActiveAt: number;
  lastIp: string | null;
  appVersion: string | null;
  deviceModel: string | null;
  deviceLastSeenAt: number | null;
}

interface LoginFailure {
  count: number;
  lockedUntil: number;
}

export interface AuthServiceOptions {
  db: Db;
  config: AppConfig;
  clock?: () => number;
}

export class AuthService {
  private readonly db: Db;
  private readonly config: AppConfig;
  private readonly clock: () => number;
  /**
   * 挑战 nonce 由 challengeId 通过进程内密钥派生，数据库只保存它的 SHA-256。
   * 进程重启后旧挑战自动失效（TTL 仅 120 秒），不会留下可复用的明文 nonce。
   */
  private readonly challengeSecret = crypto.randomBytes(32);
  private readonly failures = new Map<string, LoginFailure>();
  private readonly registerIpHourly: SlidingWindowLimiter;
  private readonly registerIpDaily: SlidingWindowLimiter;
  private readonly challengeIpMinute: SlidingWindowLimiter;
  private readonly challengeAccountMinute: SlidingWindowLimiter;
  private readonly loginIpMinute: SlidingWindowLimiter;

  constructor(options: AuthServiceOptions) {
    this.db = options.db;
    this.config = options.config;
    this.clock = options.clock ?? (() => Date.now());
    this.registerIpHourly = new SlidingWindowLimiter(this.config.rateLimits.registerIpHourly, 60 * 60 * 1000);
    this.registerIpDaily = new SlidingWindowLimiter(this.config.rateLimits.registerIpDaily, 24 * 60 * 60 * 1000);
    this.challengeIpMinute = new SlidingWindowLimiter(this.config.rateLimits.challengeIpMinute, 60 * 1000);
    this.challengeAccountMinute = new SlidingWindowLimiter(
      this.config.rateLimits.challengeAccountMinute,
      60 * 1000,
    );
    this.loginIpMinute = new SlidingWindowLimiter(this.config.rateLimits.loginIpMinute, 60 * 1000);
  }

  register(input: {
    publicKey: string;
    ip: string;
    deviceName?: string;
    platform?: string;
  }): { accountId: string; created: boolean } {
    const now = this.clock();
    enforceLimit(this.registerIpHourly.consume(`ip:${input.ip}`, now));
    enforceLimit(this.registerIpDaily.consume(`ip:${input.ip}`, now));

    let parsed: ReturnType<typeof parseP256PublicKey>;
    try {
      parsed = parseP256PublicKey(input.publicKey);
    } catch {
      throw new ApiError(400, 'invalid_payload', 'public_key_invalid');
    }

    const accountId = sha256Hex(parsed.der);
    const encoded = parsed.der.toString('base64url');
    const existing = this.findAccountByPublicId(accountId);
    if (existing) {
      return { accountId: existing.account_id, created: false };
    }
    if (this.findAccountByPublicKey(encoded)) {
      // 同一公钥的规范化编码必然得到同一 accountId；此分支只用于防御异常数据。
      return { accountId, created: false };
    }

    try {
      this.db
        .prepare(
          `INSERT INTO accounts (id, account_id, public_key_spki, status, usage_bytes, created_at, updated_at)
           VALUES (?, ?, ?, 'active', 0, ?, ?)`,
        )
        .run(crypto.randomUUID(), accountId, encoded, now, now);
      return { accountId, created: true };
    } catch (error) {
      if ((error as { code?: string }).code?.startsWith('SQLITE_CONSTRAINT')) {
        const raced = this.findAccountByPublicId(accountId);
        if (raced) return { accountId: raced.account_id, created: false };
      }
      throw error;
    }
  }

  challenge(input: { accountId: string; purpose?: ChallengePurpose; ip: string }): ChallengeResult {
    const now = this.clock();
    const purpose = input.purpose ?? 'login';
    enforceLimit(this.challengeIpMinute.consume(`ip:${input.ip}`, now));
    if (!isValidAccountId(input.accountId)) {
      throw new ApiError(400, 'invalid_payload', 'account_id_invalid');
    }
    const account = this.findAccountByPublicId(input.accountId);
    if (!account) {
      throw new ApiError(404, 'account_not_found', 'account_not_found');
    }
    enforceLimit(this.challengeAccountMinute.consume(`account:${account.account_id}`, now));

    const challengeId = crypto.randomBytes(16).toString('base64url');
    const nonce = this.deriveNonce(challengeId, purpose);
    const expiresAt = now + this.config.tokens.challengeTtlMs;
    this.db
      .prepare(
        `INSERT INTO auth_challenges (id, account_id, purpose, nonce_hash, expires_at, used_at, created_at)
         VALUES (?, ?, ?, ?, ?, NULL, ?)`,
      )
      .run(challengeId, account.account_id, purpose, sha256Hex(nonce), expiresAt, now);
    return { challengeId, nonce, expiresAt };
  }

  login(input: {
    challengeId: string;
    signature: string;
    ip: string;
    deviceName?: string;
    platform?: string;
    appVersion?: string;
    deviceModel?: string;
  }): IssuedSession {
    const now = this.clock();
    enforceLimit(this.loginIpMinute.consume(`ip:${input.ip}`, now));

    const challenge = this.getChallenge(input.challengeId);
    if (!challenge || challenge.purpose !== 'login') {
      throw new ApiError(401, 'challenge_expired', 'challenge_invalid');
    }
    if (challenge.used_at !== null) {
      throw new ApiError(401, 'challenge_used', 'challenge_used');
    }
    // 原子消费挑战：并发请求只有一个能拿到 changes === 1。
    this.markChallengeUsed(challenge.id, now);
    this.ensureNotLocked(challenge.account_id, now);
    if (challenge.expires_at <= now) {
      throw new ApiError(401, 'challenge_expired', 'challenge_expired');
    }

    const account = this.findAccountByPublicId(challenge.account_id);
    if (!account) {
      throw new ApiError(404, 'account_not_found', 'account_not_found');
    }
    if (account.status !== 'active') {
      throw new ApiError(403, 'account_disabled', 'account_disabled');
    }

    const nonce = this.deriveNonce(challenge.id, 'login');
    if (sha256Hex(nonce) !== challenge.nonce_hash) {
      throw new ApiError(401, 'challenge_expired', 'challenge_invalid');
    }
    const publicKey = crypto.createPublicKey({
      key: Buffer.from(account.public_key_spki, 'base64url'),
      format: 'der',
      type: 'spki',
    });
    if (!verifyP256Signature(publicKey, buildAuthMessage(challenge.id, nonce), input.signature)) {
      this.recordFailure(account.account_id);
      throw new ApiError(401, 'invalid_signature', 'invalid_signature');
    }
    this.failures.delete(account.account_id);
    return this.createSession(account, {
      ...(input.deviceName ? { deviceName: input.deviceName } : {}),
      ...(input.platform ? { platform: input.platform } : {}),
      ip: input.ip,
      ...(input.appVersion ? { appVersion: input.appVersion } : {}),
      ...(input.deviceModel ? { deviceModel: input.deviceModel } : {}),
    });
  }

  refresh(input: {
    refreshToken: string;
    signature: string;
    ip: string;
    appVersion?: string;
    deviceModel?: string;
  }): IssuedSession {
    const now = this.clock();
    enforceLimit(this.loginIpMinute.consume(`refresh:${input.ip}`, now));

    const row = this.db
      .prepare('SELECT * FROM refresh_tokens WHERE token_hash = ?')
      .get(hashToken(input.refreshToken)) as RefreshTokenRow | undefined;
    if (!row) {
      throw new ApiError(401, 'token_invalid', 'refresh_token_invalid');
    }
    if (row.used_at !== null) {
      this.revokeFamily(row.family_id, now);
      throw new ApiError(401, 'token_reused', 'refresh_token_reused');
    }
    if (row.revoked_at !== null) {
      throw new ApiError(401, 'token_invalid', 'refresh_token_revoked');
    }
    if (row.expires_at <= now) {
      throw new ApiError(401, 'token_expired', 'refresh_token_expired');
    }

    const session = this.getSession(row.session_id);
    if (!session || session.revoked_at !== null) {
      throw new ApiError(401, 'token_invalid', 'session_invalid');
    }
    const account = this.findAccountById(session.account_id);
    if (!account) {
      throw new ApiError(401, 'token_invalid', 'account_not_found');
    }
    if (account.status !== 'active') {
      throw new ApiError(403, 'account_disabled', 'account_disabled');
    }
    this.ensureNotLocked(account.account_id, now);

    const publicKey = crypto.createPublicKey({
      key: Buffer.from(account.public_key_spki, 'base64url'),
      format: 'der',
      type: 'spki',
    });
    if (!verifyP256Signature(publicKey, buildRefreshMessage(input.refreshToken), input.signature)) {
      this.recordFailure(account.account_id);
      throw new ApiError(401, 'invalid_signature', 'invalid_signature');
    }
    this.failures.delete(account.account_id);

    const accessToken = randomToken(32);
    const refreshToken = randomToken(32);
    const accessExpiresAt = now + this.config.tokens.accessTtlMs;
    const refreshExpiresAt = now + this.config.tokens.refreshTtlMs;
    this.db.transaction(() => {
      const changed = this.db
        .prepare('UPDATE refresh_tokens SET used_at = ? WHERE token_hash = ? AND used_at IS NULL')
        .run(now, row.token_hash);
      if (changed.changes !== 1) {
        throw new ApiError(401, 'token_reused', 'refresh_token_already_used');
      }
      this.db
        .prepare(
          `INSERT INTO refresh_tokens (token_hash, session_id, family_id, expires_at, used_at, revoked_at, created_at)
           VALUES (?, ?, ?, ?, NULL, NULL, ?)`,
        )
        .run(hashToken(refreshToken), row.session_id, row.family_id, refreshExpiresAt, now);
      this.db
        .prepare(
          `INSERT INTO access_tokens (token_hash, session_id, account_id, expires_at, created_at)
           VALUES (?, ?, ?, ?, ?)`,
        )
        .run(hashToken(accessToken), row.session_id, account.id, accessExpiresAt, now);
      this.db
        .prepare(
          `UPDATE sessions
           SET last_active_at = ?, last_ip = COALESCE(?, last_ip),
               app_version = COALESCE(?, app_version), device_model = COALESCE(?, device_model)
           WHERE id = ?`,
        )
        .run(now, input.ip, input.appVersion ?? null, input.deviceModel ?? null, row.session_id);
      if (session.device_id) this.touchDevice(account.id, session.device_id, now);
    })();

    return {
      accessToken,
      refreshToken,
      expiresIn: Math.floor(this.config.tokens.accessTtlMs / 1000),
      accountId: account.account_id,
      sessionId: row.session_id,
    };
  }

  logout(context: AuthContext): void {
    this.revokeSession(context, context.sessionId);
  }

  authenticate(token: string, meta: RequestMeta = {}): AuthContext {
    const row = this.db
      .prepare(
        `SELECT a.id AS accountId, a.account_id AS publicAccountId, a.status AS status,
                s.id AS sessionId, s.device_id AS deviceId, s.revoked_at AS revokedAt,
                t.expires_at AS expiresAt, s.last_active_at AS lastActiveAt,
                s.last_ip AS lastIp, s.app_version AS appVersion, s.device_model AS deviceModel,
                d.last_seen_at AS deviceLastSeenAt
         FROM access_tokens t
         JOIN sessions s ON s.id = t.session_id
         JOIN accounts a ON a.id = t.account_id
         LEFT JOIN devices d ON d.account_id = a.id AND d.device_id = s.device_id
         WHERE t.token_hash = ?`,
      )
      .get(hashToken(token)) as AccessTokenRow | undefined;
    if (!row) {
      throw new ApiError(401, 'unauthorized', 'invalid_access_token');
    }
    const now = this.clock();
    if (row.expiresAt <= now) {
      throw new ApiError(401, 'token_expired', 'access_token_expired');
    }
    if (row.revokedAt !== null) {
      throw new ApiError(401, 'unauthorized', 'session_invalid');
    }
    if (row.status !== 'active') {
      throw new ApiError(403, 'account_disabled', 'account_disabled');
    }
    // 直接复用鉴权查询中的已持久化字段，无需额外查询或无界内存缓存。
    const metadataChanged =
      (meta.ip != null && meta.ip !== row.lastIp) ||
      (meta.appVersion != null && meta.appVersion !== row.appVersion) ||
      (meta.deviceModel != null && meta.deviceModel !== row.deviceModel);
    if (metadataChanged || now - row.lastActiveAt >= ACTIVITY_WRITE_INTERVAL_MS || now < row.lastActiveAt) {
      this.db
        .prepare(
          `UPDATE sessions
           SET last_active_at = ?, last_ip = COALESCE(?, last_ip),
               app_version = COALESCE(?, app_version), device_model = COALESCE(?, device_model)
           WHERE id = ?`,
        )
        .run(now, meta.ip ?? null, meta.appVersion ?? null, meta.deviceModel ?? null, row.sessionId);
    }
    // 设备状态独立节流；显式心跳、登录、刷新及吊销仍保持原行为。
    if (row.deviceId && (row.deviceLastSeenAt === null ||
        now - row.deviceLastSeenAt >= ACTIVITY_WRITE_INTERVAL_MS || now < row.deviceLastSeenAt)) {
      this.touchDevice(row.accountId, row.deviceId, now);
    }
    return {
      accountId: row.accountId,
      publicAccountId: row.publicAccountId,
      sessionId: row.sessionId,
      status: row.status,
    };
  }

  listSessions(context: AuthContext): SessionSummary[] {
    const rows = this.db
      .prepare(
        `SELECT id, device_id, device_name, platform, created_at, last_active_at
         FROM sessions
         WHERE account_id = ? AND revoked_at IS NULL
         ORDER BY created_at DESC, id DESC`,
      )
      .all(context.accountId) as Array<{
      id: string;
      device_id: string | null;
      device_name: string | null;
      platform: string | null;
      created_at: number;
      last_active_at: number;
    }>;
    return rows.map((row) => ({
      id: row.id,
      deviceId: row.device_id,
      deviceName: row.device_name,
      platform: row.platform,
      createdAt: row.created_at,
      lastActiveAt: row.last_active_at,
      current: row.id === context.sessionId,
    }));
  }

  heartbeat(context: AuthContext, input: { deviceId: string; name?: string; platform?: string }): void {
    const now = this.clock();
    this.db.transaction(() => {
      this.db
        .prepare(
          `INSERT INTO devices (account_id, device_id, name, platform, created_at, last_seen_at)
           VALUES (?, ?, ?, ?, ?, ?)
           ON CONFLICT(account_id, device_id) DO UPDATE SET
             name = COALESCE(excluded.name, devices.name),
             platform = COALESCE(excluded.platform, devices.platform),
             last_seen_at = excluded.last_seen_at`,
        )
        .run(
          context.accountId,
          input.deviceId,
          input.name ?? null,
          input.platform ?? null,
          now,
          now,
        );
      this.db
        .prepare('UPDATE sessions SET device_id = ? WHERE id = ? AND account_id = ?')
        .run(input.deviceId, context.sessionId, context.accountId);
    })();
  }

  listDevices(context: AuthContext): DeviceSummary[] {
    const now = this.clock();
    const session = this.getSession(context.sessionId);
    const currentDeviceId = session?.account_id === context.accountId ? session.device_id : null;
    const rows = this.db
      .prepare(
        `SELECT d.device_id, d.name, d.platform, d.created_at, d.last_seen_at,
                EXISTS(
                  SELECT 1 FROM sessions s
                  WHERE s.account_id = d.account_id
                    AND s.device_id = d.device_id
                    AND s.revoked_at IS NULL
                ) AS has_session
         FROM devices d
         WHERE d.account_id = ?
         ORDER BY d.last_seen_at DESC, d.device_id ASC`,
      )
      .all(context.accountId) as Array<{
      device_id: string;
      name: string | null;
      platform: string | null;
      created_at: number;
      last_seen_at: number;
      has_session: number;
    }>;
    return rows.map((row) => ({
      deviceId: row.device_id,
      name: row.name,
      platform: row.platform,
      createdAt: row.created_at,
      lastSeenAt: row.last_seen_at,
      online: row.has_session === 1 && now - row.last_seen_at <= ONLINE_TTL_MS,
      current: row.device_id === currentDeviceId,
    }));
  }

  removeDevice(context: AuthContext, deviceId: string): void {
    const session = this.getSession(context.sessionId);
    if (!session || session.account_id !== context.accountId) {
      throw new ApiError(401, 'unauthorized', 'session_invalid');
    }
    if (session.device_id === deviceId) {
      throw new ApiError(409, 'CANNOT_REMOVE_CURRENT', 'remove_current_device');
    }
    this.db.transaction(() => {
      // 外键级联会清理这些会话的 refresh_tokens / access_tokens。
      this.db
        .prepare('DELETE FROM sessions WHERE account_id = ? AND device_id = ?')
        .run(context.accountId, deviceId);
      this.db
        .prepare('DELETE FROM devices WHERE account_id = ? AND device_id = ?')
        .run(context.accountId, deviceId);
    })();
  }

  revokeSession(context: AuthContext, sessionId: string): void {
    const session = this.getSession(sessionId);
    if (!session || session.account_id !== context.accountId) {
      throw new ApiError(404, 'not_found', 'session_not_found');
    }
    const now = this.clock();
    this.db.transaction(() => {
      this.db
        .prepare('UPDATE sessions SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL')
        .run(now, sessionId);
      this.db.prepare('DELETE FROM access_tokens WHERE session_id = ?').run(sessionId);
      this.db
        .prepare('UPDATE refresh_tokens SET revoked_at = ? WHERE session_id = ? AND revoked_at IS NULL')
        .run(now, sessionId);
    })();
  }

  getAccountSummary(context: AuthContext): AccountSummary {
    const account = this.findAccountById(context.accountId);
    if (!account) {
      throw new ApiError(401, 'unauthorized', 'account_not_found');
    }
    const activeSessions = (
      this.db
        .prepare('SELECT COUNT(*) AS count FROM sessions WHERE account_id = ? AND revoked_at IS NULL')
        .get(account.id) as { count: number }
    ).count;
    return {
      accountId: account.account_id,
      status: account.status,
      usageBytes: account.usage_bytes,
      createdAt: account.created_at,
      activeSessions,
    };
  }

  deleteAccount(context: AuthContext, challengeId: string, signature: string): void {
    const now = this.clock();
    const challenge = this.getChallenge(challengeId);
    if (!challenge || challenge.purpose !== 'delete_account') {
      throw new ApiError(401, 'challenge_expired', 'challenge_invalid');
    }
    if (challenge.used_at !== null) {
      throw new ApiError(401, 'challenge_used', 'challenge_used');
    }
    // 原子消费挑战：并发请求只有一个能拿到 changes === 1。
    this.markChallengeUsed(challenge.id, now);
    if (challenge.expires_at <= now) {
      throw new ApiError(401, 'challenge_expired', 'challenge_expired');
    }
    if (challenge.account_id !== context.publicAccountId) {
      throw new ApiError(401, 'challenge_expired', 'challenge_mismatch');
    }
    const account = this.findAccountById(context.accountId);
    if (!account) {
      throw new ApiError(401, 'unauthorized', 'account_not_found');
    }
    const nonce = this.deriveNonce(challenge.id, 'delete_account');
    if (sha256Hex(nonce) !== challenge.nonce_hash) {
      throw new ApiError(401, 'challenge_expired', 'challenge_invalid');
    }
    const publicKey = crypto.createPublicKey({
      key: Buffer.from(account.public_key_spki, 'base64url'),
      format: 'der',
      type: 'spki',
    });
    if (!verifyP256Signature(publicKey, buildDeleteAccountMessage(challenge.id, nonce), signature)) {
      throw new ApiError(401, 'invalid_signature', 'invalid_signature');
    }

    this.db.transaction(() => {
      this.db.prepare('DELETE FROM auth_challenges WHERE account_id = ?').run(account.account_id);
      // 外键级联会清理 conversations / sessions / access_tokens / refresh_tokens。
      this.db.prepare('DELETE FROM accounts WHERE id = ?').run(account.id);
    })();
    this.failures.delete(account.account_id);
  }

  /**
   * 维测数据：按账户汇总最近 IP、App 版本与活跃时间，并附带每个会话的明细。
   * 仅由配置了 ADMIN_TOKEN 的受保护端点调用。
   */
  diagnostics(): DiagnosticsReport {
    const rows = this.db
      .prepare(
        `SELECT a.account_id AS account_id, a.status AS status, a.created_at AS created_at,
                s.id AS session_id, s.device_name AS device_name, s.platform AS platform,
                s.last_active_at AS last_active_at, s.last_ip AS last_ip,
                s.app_version AS app_version, s.device_model AS device_model,
                s.revoked_at AS revoked_at,
                s.created_at AS session_created_at
         FROM accounts a
         LEFT JOIN sessions s ON s.account_id = a.id
         ORDER BY a.created_at DESC, s.last_active_at DESC`,
      )
      .all() as DiagnosticsRow[];

    const accounts = new Map<string, DiagnosticsAccount>();
    for (const row of rows) {
      let account = accounts.get(row.account_id);
      if (!account) {
        account = {
          accountId: row.account_id,
          status: row.status,
          createdAt: row.created_at,
          lastActiveAt: null,
          lastIp: null,
          appVersion: null,
          deviceModel: null,
          sessions: [],
        };
        accounts.set(row.account_id, account);
      }
      if (!row.session_id) continue;
      const session: DiagnosticsSession = {
        sessionId: row.session_id,
        deviceName: row.device_name,
        platform: row.platform,
        deviceModel: row.device_model,
        lastIp: row.last_ip,
        appVersion: row.app_version,
        lastActiveAt: row.last_active_at ?? 0,
        createdAt: row.session_created_at ?? 0,
        revoked: row.revoked_at !== null,
      };
      account.sessions.push(session);
      if (account.lastActiveAt === null || session.lastActiveAt > account.lastActiveAt) {
        account.lastActiveAt = session.lastActiveAt;
      }
    }

    const result = [...accounts.values()];
    for (const account of result) {
      // 未吊销的会话优先，其次按最近活跃排序，用第一条作为账户的 IP/版本代表值。
      account.sessions.sort((left, right) => {
        if (left.revoked !== right.revoked) return left.revoked ? 1 : -1;
        return right.lastActiveAt - left.lastActiveAt;
      });
      const representative = account.sessions[0];
      account.lastIp = representative?.lastIp ?? null;
      account.appVersion = representative?.appVersion ?? null;
      account.deviceModel = representative?.deviceModel ?? null;
    }
    result.sort((left, right) => {
      if (left.lastActiveAt === null && right.lastActiveAt === null) return 0;
      if (left.lastActiveAt === null) return 1;
      if (right.lastActiveAt === null) return -1;
      return right.lastActiveAt - left.lastActiveAt;
    });

    return { generatedAt: this.clock(), accounts: result };
  }

  // ------------------------------------------------------------------ 内部辅助

  private deriveNonce(challengeId: string, purpose: ChallengePurpose): string {
    return crypto
      .createHmac('sha256', this.challengeSecret)
      .update(`${purpose}:${challengeId}`)
      .digest('base64url');
  }

  private createSession(
    account: AccountRow,
    options: {
      deviceName?: string;
      platform?: string;
      ip?: string;
      appVersion?: string;
      deviceModel?: string;
    } = {},
  ): IssuedSession {
    const now = this.clock();
    const sessionId = crypto.randomUUID();
    const familyId = sessionId;
    const accessToken = randomToken(32);
    const refreshToken = randomToken(32);
    this.db.transaction(() => {
      this.db
        .prepare(
          `INSERT INTO sessions
             (id, account_id, device_name, platform, refresh_family_id, last_active_at, revoked_at, created_at,
              last_ip, app_version, device_model)
           VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?)`,
        )
        .run(
          sessionId,
          account.id,
          options.deviceName ?? null,
          options.platform ?? null,
          familyId,
          now,
          now,
          options.ip ?? null,
          options.appVersion ?? null,
          options.deviceModel ?? null,
        );
      this.db
        .prepare(
          `INSERT INTO refresh_tokens (token_hash, session_id, family_id, expires_at, used_at, revoked_at, created_at)
           VALUES (?, ?, ?, ?, NULL, NULL, ?)`,
        )
        .run(
          hashToken(refreshToken),
          sessionId,
          familyId,
          now + this.config.tokens.refreshTtlMs,
          now,
        );
      this.db
        .prepare(
          `INSERT INTO access_tokens (token_hash, session_id, account_id, expires_at, created_at)
           VALUES (?, ?, ?, ?, ?)`,
        )
        .run(hashToken(accessToken), sessionId, account.id, now + this.config.tokens.accessTtlMs, now);
    })();
    return {
      accessToken,
      refreshToken,
      expiresIn: Math.floor(this.config.tokens.accessTtlMs / 1000),
      accountId: account.account_id,
      sessionId,
    };
  }

  private revokeFamily(familyId: string, now: number): void {
    this.db.transaction(() => {
      this.db
        .prepare('UPDATE sessions SET revoked_at = ? WHERE refresh_family_id = ? AND revoked_at IS NULL')
        .run(now, familyId);
      this.db
        .prepare(
          'DELETE FROM access_tokens WHERE session_id IN (SELECT id FROM sessions WHERE refresh_family_id = ?)',
        )
        .run(familyId);
      this.db
        .prepare('UPDATE refresh_tokens SET revoked_at = ? WHERE family_id = ? AND revoked_at IS NULL')
        .run(now, familyId);
    })();
  }

  private markChallengeUsed(challengeId: string, now: number): void {
    const result = this.db
      .prepare('UPDATE auth_challenges SET used_at = ? WHERE id = ? AND used_at IS NULL')
      .run(now, challengeId);
    if (result.changes !== 1) {
      throw new ApiError(401, 'challenge_used', 'challenge_used');
    }
  }

  private ensureNotLocked(publicAccountId: string, now: number): void {
    const failure = this.failures.get(publicAccountId);
    if (!failure || failure.lockedUntil === 0) return;
    if (failure.lockedUntil > now) {
      throw new ApiError(429, 'rate_limited', 'login_too_many_failures', {}, {
        retryAfterSeconds: Math.max(1, Math.ceil((failure.lockedUntil - now) / 1000)),
      });
    }
    this.failures.delete(publicAccountId);
  }

  private recordFailure(publicAccountId: string): void {
    const now = this.clock();
    const current = this.failures.get(publicAccountId);
    const count = (current?.count ?? 0) + 1;
    if (count >= this.config.auth.maxFailures) {
      this.failures.set(publicAccountId, { count: 0, lockedUntil: now + this.config.auth.lockoutMs });
      return;
    }
    this.failures.set(publicAccountId, { count, lockedUntil: 0 });
  }

  private touchDevice(accountId: string, deviceId: string, now: number): void {
    this.db
      .prepare('UPDATE devices SET last_seen_at = ? WHERE account_id = ? AND device_id = ?')
      .run(now, accountId, deviceId);
  }

  private findAccountByPublicId(accountId: string): AccountRow | undefined {
    return this.db.prepare('SELECT * FROM accounts WHERE account_id = ?').get(accountId) as
      | AccountRow
      | undefined;
  }

  private findAccountByPublicKey(encoded: string): AccountRow | undefined {
    return this.db.prepare('SELECT * FROM accounts WHERE public_key_spki = ?').get(encoded) as
      | AccountRow
      | undefined;
  }

  private findAccountById(id: string): AccountRow | undefined {
    return this.db.prepare('SELECT * FROM accounts WHERE id = ?').get(id) as AccountRow | undefined;
  }

  private getChallenge(id: string): ChallengeRow | undefined {
    return this.db.prepare('SELECT * FROM auth_challenges WHERE id = ?').get(id) as
      | ChallengeRow
      | undefined;
  }

  private getSession(id: string): SessionRow | undefined {
    return this.db.prepare('SELECT * FROM sessions WHERE id = ?').get(id) as SessionRow | undefined;
  }
}