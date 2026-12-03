import 'dotenv/config';
import path from 'node:path';
import { z } from 'zod';

const boolean = (fallback: boolean) =>
  z
    .enum(['true', 'false'])
    .optional()
    .transform((value) => (value === undefined ? fallback : value === 'true'));

const integer = (fallback: number, min: number) =>
  z.coerce.number().int().min(min).optional().transform((value) => value ?? fallback);

const envSchema = z.object({
  NODE_ENV: z.enum(['development', 'test', 'production']).default('development'),
  HOST: z.string().min(1).default('127.0.0.1'),
  PORT: z.coerce.number().int().min(1).max(65535).default(8080),
  DATA_DIR: z.string().min(1).default('./data'),
  PUBLIC_BASE_URL: z.string().url().optional(),
  TRUST_PROXY: boolean(false),
  REQUIRE_HTTPS: boolean(false),
  BODY_LIMIT_BYTES: integer(1_572_864, 1024),
  REQUEST_TIMEOUT_MS: integer(15_000, 1000),

  CHALLENGE_TTL_SECONDS: integer(120, 30),
  ACCESS_TOKEN_TTL_SECONDS: integer(900, 60),
  REFRESH_TOKEN_TTL_SECONDS: integer(315_360_000, 60),

  QUOTA_ACCOUNT_BYTES: integer(52_428_800, 1024),
  QUOTA_CONVERSATION_BYTES: integer(1_048_576, 1024),
  QUOTA_CONVERSATIONS: integer(500, 1),
  QUOTA_MANIFEST_BYTES: integer(2_097_152, 1024),
  QUOTA_FETCH_BYTES: integer(8_388_608, 1024),

  RATE_REGISTER_IP_HOURLY: integer(5, 1),
  RATE_REGISTER_IP_DAILY: integer(20, 1),
  RATE_CHALLENGE_IP_MINUTE: integer(30, 1),
  RATE_CHALLENGE_ACCOUNT_MINUTE: integer(10, 1),
  RATE_LOGIN_IP_MINUTE: integer(30, 1),
  RATE_WRITE_REQUESTS_MINUTE: integer(120, 1),
  RATE_WRITE_BYTES_MINUTE: integer(10_485_760, 1024),
  RATE_SHARE_READ_IP_MINUTE: integer(120, 1),

  LOGIN_MAX_FAILURES: integer(5, 1),
  LOGIN_LOCKOUT_SECONDS: integer(900, 1),

  DISK_MIN_FREE_BYTES: integer(5_368_709_120, 0),
  TOMBSTONE_RETENTION_DAYS: integer(30, 0),

  CAPTCHA_ENABLED: boolean(false),

  /** 维测端点的访问令牌；未配置时不开放该端点。 */
  ADMIN_TOKEN: z.string().min(16).max(256).optional(),
});

export interface AppConfig {
  env: 'development' | 'test' | 'production';
  host: string;
  port: number;
  dataDir: string;
  publicBaseUrl?: string;
  trustProxy: boolean;
  requireHttps: boolean;
  bodyLimitBytes: number;
  requestTimeoutMs: number;
  tokens: {
    challengeTtlMs: number;
    accessTtlMs: number;
    refreshTtlMs: number;
  };
  quotas: {
    accountBytes: number;
    conversationBytes: number;
    conversations: number;
    manifestBytes: number;
    fetchBytes: number;
  };
  rateLimits: {
    registerIpHourly: number;
    registerIpDaily: number;
    challengeIpMinute: number;
    challengeAccountMinute: number;
    loginIpMinute: number;
    writeRequestsMinute: number;
    writeBytesMinute: number;
    shareReadIpMinute: number;
  };
  auth: {
    maxFailures: number;
    lockoutMs: number;
  };
  disk: {
    minFreeBytes: number;
  };
  tombstones: {
    retentionMs: number;
  };
  captchaEnabled: boolean;
  /** 未配置时维测端点不可用。 */
  adminToken?: string;
}

export function loadConfig(source: NodeJS.ProcessEnv = process.env): AppConfig {
  const env = envSchema.parse(source);
  const dataDir = env.DATA_DIR === ':memory:' ? ':memory:' : path.resolve(env.DATA_DIR);
  const config: AppConfig = {
    env: env.NODE_ENV,
    host: env.HOST,
    port: env.PORT,
    dataDir,
    publicBaseUrl: env.PUBLIC_BASE_URL,
    trustProxy: env.TRUST_PROXY,
    requireHttps: env.REQUIRE_HTTPS,
    bodyLimitBytes: env.BODY_LIMIT_BYTES,
    requestTimeoutMs: env.REQUEST_TIMEOUT_MS,
    tokens: {
      challengeTtlMs: env.CHALLENGE_TTL_SECONDS * 1000,
      accessTtlMs: env.ACCESS_TOKEN_TTL_SECONDS * 1000,
      refreshTtlMs: env.REFRESH_TOKEN_TTL_SECONDS * 1000,
    },
    quotas: {
      accountBytes: env.QUOTA_ACCOUNT_BYTES,
      conversationBytes: env.QUOTA_CONVERSATION_BYTES,
      conversations: env.QUOTA_CONVERSATIONS,
      manifestBytes: env.QUOTA_MANIFEST_BYTES,
      fetchBytes: env.QUOTA_FETCH_BYTES,
    },
    rateLimits: {
      registerIpHourly: env.RATE_REGISTER_IP_HOURLY,
      registerIpDaily: env.RATE_REGISTER_IP_DAILY,
      challengeIpMinute: env.RATE_CHALLENGE_IP_MINUTE,
      challengeAccountMinute: env.RATE_CHALLENGE_ACCOUNT_MINUTE,
      loginIpMinute: env.RATE_LOGIN_IP_MINUTE,
      writeRequestsMinute: env.RATE_WRITE_REQUESTS_MINUTE,
      writeBytesMinute: env.RATE_WRITE_BYTES_MINUTE,
      shareReadIpMinute: env.RATE_SHARE_READ_IP_MINUTE,
    },
    auth: {
      maxFailures: env.LOGIN_MAX_FAILURES,
      lockoutMs: env.LOGIN_LOCKOUT_SECONDS * 1000,
    },
    disk: {
      minFreeBytes: env.DISK_MIN_FREE_BYTES,
    },
    tombstones: {
      retentionMs: env.TOMBSTONE_RETENTION_DAYS * 24 * 60 * 60 * 1000,
    },
    captchaEnabled: env.CAPTCHA_ENABLED,
    ...(env.ADMIN_TOKEN ? { adminToken: env.ADMIN_TOKEN } : {}),
  };

  if (config.env === 'production' && !config.publicBaseUrl) {
    throw new Error('PUBLIC_BASE_URL is required in production');
  }
  return config;
}