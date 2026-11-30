import crypto from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { buildApp } from '../src/app';
import { loadConfig, type AppConfig } from '../src/config';
import { migrate, openDatabase, type Db } from '../src/db';
import { sha256Hex } from '../src/security/tokens';

export interface TestContext {
  app: FastifyInstance;
  db: Db;
  config: AppConfig;
  now: () => number;
  advance: (ms: number) => void;
  setDiskFree: (bytes: number) => void;
}

export function createTestContext(env: Record<string, string> = {}): TestContext {
  const config = loadConfig({
    NODE_ENV: 'test',
    DATA_DIR: ':memory:',
    REQUIRE_HTTPS: 'false',
    RATE_REGISTER_IP_HOURLY: '1000',
    RATE_REGISTER_IP_DAILY: '1000',
    RATE_CHALLENGE_IP_MINUTE: '1000',
    RATE_CHALLENGE_ACCOUNT_MINUTE: '1000',
    RATE_LOGIN_IP_MINUTE: '1000',
    RATE_WRITE_REQUESTS_MINUTE: '1000',
    RATE_WRITE_BYTES_MINUTE: '104857600',
    ...env,
  });
  const db = openDatabase(':memory:');
  migrate(db);
  let currentTime = 1_700_000_000_000;
  let diskFree = Number.MAX_SAFE_INTEGER;
  const app = buildApp({
    config,
    db,
    clock: () => currentTime,
    diskFreeBytes: () => diskFree,
  });
  return {
    app,
    db,
    config,
    now: () => currentTime,
    advance: (ms) => {
      currentTime += ms;
    },
    setDiskFree: (bytes) => {
      diskFree = bytes;
    },
  };
}

export interface Identity {
  privateKey: crypto.KeyObject;
  publicKey: crypto.KeyObject;
  publicKeySpki: string;
  accountId: string;
}

export function createIdentity(): Identity {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const spki = publicKey.export({ type: 'spki', format: 'der' }).toString('base64url');
  return {
    privateKey,
    publicKey,
    publicKeySpki: spki,
    accountId: sha256Hex(Buffer.from(spki, 'base64url')),
  };
}

export function sign(identity: Identity, message: string): string {
  return crypto
    .sign('sha256', Buffer.from(message, 'utf8'), { key: identity.privateKey, dsaEncoding: 'der' })
    .toString('base64url');
}

export interface RegisterResult {
  accountId: string;
  created: boolean;
}

export async function register(
  context: TestContext,
  identity: Identity,
  extra: { deviceName?: string; platform?: string } = {},
): Promise<RegisterResult> {
  const response = await context.app.inject({
    method: 'POST',
    url: '/v1/auth/register',
    payload: { publicKey: identity.publicKeySpki, ...extra },
  });
  if (response.statusCode !== 200) {
    throw new Error(`注册失败 ${response.statusCode}: ${response.body}`);
  }
  return response.json() as RegisterResult;
}

export interface ChallengeResult {
  challengeId: string;
  nonce: string;
  expiresAt: number;
}

export async function requestChallenge(
  context: TestContext,
  identity: Identity,
  purpose?: 'login' | 'delete_account',
): Promise<ChallengeResult> {
  const response = await context.app.inject({
    method: 'POST',
    url: '/v1/auth/challenge',
    payload: { accountId: identity.accountId, ...(purpose ? { purpose } : {}) },
  });
  if (response.statusCode !== 200) {
    throw new Error(`获取挑战失败 ${response.statusCode}: ${response.body}`);
  }
  return response.json() as ChallengeResult;
}

export interface LoginResult {
  accessToken: string;
  refreshToken: string;
  expiresIn: number;
  accountId: string;
  sessionId: string;
}

export async function login(
  context: TestContext,
  identity: Identity,
  extra: { deviceName?: string; platform?: string } = {},
): Promise<LoginResult> {
  const challenge = await requestChallenge(context, identity);
  const signature = sign(identity, `chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}`);
  const response = await context.app.inject({
    method: 'POST',
    url: '/v1/auth/login',
    payload: { challengeId: challenge.challengeId, signature, ...extra },
  });
  if (response.statusCode !== 200) {
    throw new Error(`登录失败 ${response.statusCode}: ${response.body}`);
  }
  return response.json() as LoginResult;
}

export async function refresh(
  context: TestContext,
  identity: Identity,
  refreshToken: string,
): Promise<{ statusCode: number; body: { code?: string; accessToken?: string; refreshToken?: string } }> {
  const signature = sign(identity, `chat-notebook-refresh-v1:${refreshToken}`);
  const response = await context.app.inject({
    method: 'POST',
    url: '/v1/auth/refresh',
    payload: { refreshToken, signature },
  });
  return { statusCode: response.statusCode, body: response.json() };
}

export async function deleteAccount(
  context: TestContext,
  identity: Identity,
  accessToken: string,
): Promise<{ statusCode: number; body: { code?: string } }> {
  const challenge = await requestChallenge(context, identity, 'delete_account');
  const signature = sign(
    identity,
    `chat-notebook-delete-account-v1:${challenge.challengeId}:${challenge.nonce}`,
  );
  const response = await context.app.inject({
    method: 'DELETE',
    url: '/v1/account',
    headers: {
      ...authHeaders(accessToken),
      'x-challenge-id': challenge.challengeId,
      'x-challenge-signature': signature,
    },
  });
  return {
    statusCode: response.statusCode,
    body: response.body ? (JSON.parse(response.body) as { code?: string }) : {},
  };
}

export function authHeaders(token: string): Record<string, string> {
  return { authorization: `Bearer ${token}` };
}

export function conversation(id: string, overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id,
    title: '测试会话',
    createdAt: 1_700_000_000_000,
    updatedAt: 1_700_000_000_000,
    messages: [
      {
        id: `${id}-m1`,
        role: 'user',
        rawContent: '你好',
        currentContent: '你好',
        contentVersion: 1,
        createdAt: 1_700_000_000_000,
        updatedAt: 1_700_000_000_000,
        isDeleted: false,
        formatSegments: [],
        attachments: [],
      },
    ],
    editHistory: [],
    quotes: [],
    reactions: [],
    mergeRelations: [],
    messageMerges: [],
    document: null,
    reminders: [],
    ...overrides,
  };
}

export function noteHeaders(options: {
  token: string;
  author?: string;
  versions?: Record<string, number>;
  digest: string;
  createOnly?: boolean;
  baseDigest?: string | null;
}): Record<string, string> {
  const author = options.author ?? 'device-a';
  const versions = options.versions ?? { [author]: 1 };
  const headers: Record<string, string> = {
    authorization: `Bearer ${options.token}`,
    'content-type': 'application/json',
    'x-sync-digest': options.digest,
    'x-sync-versions': JSON.stringify(versions),
    'x-sync-author': author,
  };
  if (options.createOnly) headers['if-none-match'] = '*';
  else headers['if-match'] = options.baseDigest ?? 'null';
  return headers;
}

export function serialized(payload: unknown): { raw: string; digest: string } {
  const raw = JSON.stringify(payload);
  return { raw, digest: sha256Hex(raw) };
}