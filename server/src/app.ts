import Fastify, {
  type FastifyInstance,
  type FastifyRequest,
  type FastifyServerOptions,
} from 'fastify';
import { z } from 'zod';
import { AuthService, type AuthContext } from './auth';
import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';
import { ByteRateLimiter, SlidingWindowLimiter, enforceLimit } from './rateLimit';
import { diskFreeBytes as defaultDiskFreeBytes } from './disk';
import { SyncService } from './sync';
import { maskAccountId } from './security/tokens';

declare module 'fastify' {
  interface FastifyRequest {
    rawBody?: Buffer;
  }
}

export interface BuildAppOptions {
  config: AppConfig;
  db: Db;
  logger?: FastifyServerOptions['logger'];
  clock?: () => number;
  diskFreeBytes?: (directory: string) => number;
}

const publicKeySchema = z.string().min(1).max(4096);
const signatureSchema = z.string().min(1).max(4096);

const registerSchema = z
  .object({
    publicKey: publicKeySchema,
    deviceName: z.string().max(100).optional(),
    platform: z.string().max(50).optional(),
  })
  .strict();

const challengeSchema = z
  .object({
    accountId: z.string().min(1).max(128),
    purpose: z.enum(['login', 'delete_account']).optional(),
  })
  .strict();

const loginSchema = z
  .object({
    challengeId: z.string().min(1).max(128),
    signature: signatureSchema,
    deviceName: z.string().max(100).optional(),
    platform: z.string().max(50).optional(),
  })
  .strict();

const refreshSchema = z
  .object({
    refreshToken: z.string().min(1).max(512),
    signature: signatureSchema,
  })
  .strict();

function parseBody<T>(schema: z.ZodType<T>, body: unknown): T {
  const result = schema.safeParse(body ?? {});
  if (!result.success) {
    throw new ApiError(400, 'invalid_payload', '请求参数不正确');
  }
  return result.data;
}

function headerValue(request: FastifyRequest, name: string): string | undefined {
  const value = request.headers[name];
  if (Array.isArray(value)) return value[0];
  return value;
}

function parseVersionsHeader(raw: string | undefined): Record<string, number> {
  if (!raw || raw.length > 4096) {
    throw new ApiError(400, 'invalid_payload', '缺少或无效的版本向量');
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new ApiError(400, 'invalid_payload', '版本向量不是合法 JSON');
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    throw new ApiError(400, 'invalid_payload', '版本向量必须是 JSON 对象');
  }
  const versions: Record<string, number> = {};
  for (const [key, value] of Object.entries(parsed)) {
    if (typeof value !== 'number') {
      throw new ApiError(400, 'invalid_payload', '版本向量值必须是数字');
    }
    versions[key] = value;
  }
  return versions;
}

function parseIfMatch(request: FastifyRequest, requireDigest: boolean): string | null {
  const raw = headerValue(request, 'if-match');
  if (!raw) {
    throw new ApiError(428, 'precondition_required', '缺少 If-Match 前置条件');
  }
  if (raw === 'null' || raw === '"null"') {
    if (requireDigest) throw new ApiError(400, 'invalid_payload', '删除操作必须提供基线摘要');
    return null;
  }
  const value = raw.replace(/^W\//, '').replace(/"/g, '');
  if (!/^[a-f0-9]{64}$/.test(value)) {
    throw new ApiError(400, 'invalid_payload', 'If-Match 摘要格式不正确');
  }
  return value;
}

export function buildApp(options: BuildAppOptions): FastifyInstance {
  const { config, db } = options;
  const clock = options.clock ?? (() => Date.now());
  const diskFree = options.diskFreeBytes ?? defaultDiskFreeBytes;

  const app = Fastify({
    bodyLimit: config.bodyLimitBytes,
    trustProxy: config.trustProxy,
    logger: options.logger ?? false,
    disableRequestLogging: true,
    requestIdHeader: false,
  });

  app.server.requestTimeout = config.requestTimeoutMs;
  app.server.headersTimeout = config.requestTimeoutMs + 5_000;

  const auth = new AuthService({ db, config, clock });
  const sync = new SyncService({ db, config, clock, diskFreeBytes: diskFree });

  const writeRequests = new SlidingWindowLimiter(config.rateLimits.writeRequestsMinute, 60_000);
  const writeBytes = new ByteRateLimiter(config.rateLimits.writeBytesMinute, 60_000);

  app.removeContentTypeParser('application/json');
  app.removeContentTypeParser('text/plain');
  app.addContentTypeParser('application/json', { parseAs: 'buffer' }, (request, body, done) => {
    const buffer = Buffer.isBuffer(body) ? body : Buffer.from(body);
    request.rawBody = buffer;
    try {
      done(null, JSON.parse(buffer.toString('utf8')));
    } catch {
      done(new ApiError(400, 'invalid_payload', '请求体必须是合法 JSON'));
    }
  });
  app.addContentTypeParser('*', { parseAs: 'buffer' }, (_request, _body, done) => {
    done(new ApiError(415, 'unsupported_media_type', '只接受 application/json 文本请求'));
  });

  app.addHook('onRequest', async (request) => {
    if (config.requireHttps && request.url !== '/healthz' && request.protocol !== 'https') {
      throw new ApiError(403, 'https_required', '仅支持 HTTPS 访问');
    }
  });

  app.addHook('onSend', async (_request, reply, payload) => {
    reply.header('x-content-type-options', 'nosniff');
    reply.header('referrer-policy', 'no-referrer');
    reply.header('cache-control', 'no-store');
    if (config.requireHttps) {
      reply.header('strict-transport-security', 'max-age=31536000; includeSubDomains');
    }
    return payload;
  });

  app.addHook('onResponse', async (request, reply) => {
    request.log.info(
      {
        method: request.method,
        route: request.routeOptions.url ?? 'unknown',
        statusCode: reply.statusCode,
        durationMs: Math.round(reply.elapsedTime),
      },
      'request completed',
    );
  });

  app.setErrorHandler((error, request, reply) => {
    if (error instanceof ApiError) {
      const retryAfter = error.extra.retryAfterSeconds;
      if (typeof retryAfter === 'number') {
        reply.header('retry-after', String(retryAfter));
      }
      return reply.code(error.statusCode).send({ code: error.code, message: error.message, ...error.extra });
    }
    const code = (error as { code?: string }).code;
    if (code === 'FST_ERR_CTP_BODY_TOO_LARGE') {
      return reply.code(413).send({ code: 'payload_too_large', message: '请求体超过大小限制' });
    }
    if (code === 'FST_ERR_CTP_INVALID_MEDIA_TYPE') {
      return reply.code(415).send({ code: 'unsupported_media_type', message: '只接受 application/json 文本请求' });
    }
    if (code === 'FST_ERR_CTP_EMPTY_JSON_BODY' || code === 'FST_ERR_CTP_INVALID_JSON_BODY') {
      return reply.code(400).send({ code: 'invalid_payload', message: '请求体必须是合法 JSON' });
    }
    if ((error as { statusCode?: number }).statusCode === 400) {
      return reply.code(400).send({ code: 'invalid_payload', message: '请求参数不正确' });
    }
    request.log.error(
      { err: { name: (error as Error).name, code } },
      'unhandled request error',
    );
    return reply.code(500).send({ code: 'internal_error', message: '服务器内部错误' });
  });

  app.setNotFoundHandler((_request, reply) => {
    reply.code(404).send({ code: 'not_found', message: '资源不存在' });
  });

  const requireAuth = async (request: FastifyRequest): Promise<AuthContext> => {
    const header = request.headers.authorization;
    if (!header || !header.startsWith('Bearer ')) {
      throw new ApiError(401, 'unauthorized', '缺少访问令牌');
    }
    const token = header.slice('Bearer '.length).trim();
    if (!token) throw new ApiError(401, 'unauthorized', '缺少访问令牌');
    return auth.authenticate(token);
  };

  const requireCaptcha = (request: FastifyRequest): void => {
    if (!config.captchaEnabled) return;
    const token = headerValue(request, 'x-captcha-token');
    if (!token) {
      throw new ApiError(403, 'captcha_required', '需要完成人机验证');
    }
  };

  app.get('/healthz', async (_request, reply) => {
    reply.header('cache-control', 'no-store');
    return { status: 'ok' };
  });

  // ------------------------------------------------------------------ 认证

  app.post('/v1/auth/register', async (request) => {
    requireCaptcha(request);
    const body = parseBody(registerSchema, request.body);
    return auth.register({
      publicKey: body.publicKey,
      ip: request.ip,
      ...(body.deviceName ? { deviceName: body.deviceName } : {}),
      ...(body.platform ? { platform: body.platform } : {}),
    });
  });

  app.post('/v1/auth/challenge', async (request) => {
    const body = parseBody(challengeSchema, request.body);
    return auth.challenge({
      accountId: body.accountId,
      ...(body.purpose ? { purpose: body.purpose } : {}),
      ip: request.ip,
    });
  });

  app.post('/v1/auth/login', async (request) => {
    requireCaptcha(request);
    const body = parseBody(loginSchema, request.body);
    return auth.login({
      challengeId: body.challengeId,
      signature: body.signature,
      ip: request.ip,
      ...(body.deviceName ? { deviceName: body.deviceName } : {}),
      ...(body.platform ? { platform: body.platform } : {}),
    });
  });

  app.post('/v1/auth/refresh', async (request) => {
    const body = parseBody(refreshSchema, request.body);
    return auth.refresh({ refreshToken: body.refreshToken, signature: body.signature, ip: request.ip });
  });

  app.post('/v1/auth/logout', async (request, reply) => {
    const context = await requireAuth(request);
    auth.logout(context);
    return reply.code(204).send();
  });

  // ------------------------------------------------------------------ 会话与账户

  app.get('/v1/sessions', async (request) => {
    const context = await requireAuth(request);
    return auth.listSessions(context);
  });

  app.delete('/v1/sessions/:id', async (request, reply) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(404, 'not_found', '会话不存在');
    auth.revokeSession(context, params.id);
    return reply.code(204).send();
  });

  app.get('/v1/account', async (request) => {
    const context = await requireAuth(request);
    const account = auth.getAccountSummary(context);
    return {
      accountId: maskAccountId(account.accountId),
      createdAt: account.createdAt,
      usageBytes: account.usageBytes,
      quotas: {
        accountBytes: config.quotas.accountBytes,
        conversationBytes: config.quotas.conversationBytes,
        conversations: config.quotas.conversations,
        manifestBytes: config.quotas.manifestBytes,
      },
      activeSessions: account.activeSessions,
    };
  });

  app.delete('/v1/account', async (request, reply) => {
    const context = await requireAuth(request);
    const challengeId = headerValue(request, 'x-challenge-id');
    const signature = headerValue(request, 'x-challenge-signature');
    if (!challengeId || !signature) {
      throw new ApiError(428, 'precondition_required', '删除账户需要新的挑战签名');
    }
    auth.deleteAccount(context, challengeId, signature);
    return reply.code(204).send();
  });

  // ------------------------------------------------------------------ 同步

  app.get('/v1/sync/manifest', async (request) => {
    const context = await requireAuth(request);
    return sync.manifest(context.accountId);
  });

  app.get('/v1/sync/notes/:id', async (request, reply) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(404, 'not_found', '云端不存在该会话');
    const { entry, payload } = sync.getNote(context.accountId, params.id);
    reply.header('content-type', 'application/json; charset=utf-8');
    reply.header('etag', `"${entry.digest}"`);
    reply.header('x-sync-digest', entry.digest ?? '');
    reply.header('x-sync-versions', JSON.stringify(entry.versions));
    reply.header('x-sync-author', entry.author);
    return reply.send(payload);
  });

  app.put('/v1/sync/notes/:id', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(400, 'invalid_payload', '缺少会话 ID');
    if (!request.rawBody) throw new ApiError(400, 'invalid_payload', '请求体必须是 JSON 文本');
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));
    enforceLimit(writeBytes.consume(`bytes:${context.accountId}`, request.rawBody.length, clock()));

    const declaredDigest = headerValue(request, 'x-sync-digest');
    if (!declaredDigest) throw new ApiError(400, 'invalid_payload', '缺少内容摘要');
    const versions = parseVersionsHeader(headerValue(request, 'x-sync-versions'));
    const author = headerValue(request, 'x-sync-author');
    if (!author) throw new ApiError(400, 'invalid_payload', '缺少作者标识');
    const createOnly = headerValue(request, 'if-none-match') === '*';
    const baseDigest = createOnly ? null : parseIfMatch(request, false);

    const entry = sync.putNote({
      accountId: context.accountId,
      conversationId: params.id,
      payload: request.body,
      rawBody: request.rawBody,
      declaredDigest,
      versions,
      author,
      createOnly,
      baseDigest,
    });
    return { entry };
  });

  app.delete('/v1/sync/notes/:id', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(400, 'invalid_payload', '缺少会话 ID');
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));

    const baseDigest = parseIfMatch(request, true);
    const versions = parseVersionsHeader(headerValue(request, 'x-sync-versions'));
    const author = headerValue(request, 'x-sync-author');
    if (!author) throw new ApiError(400, 'invalid_payload', '缺少作者标识');
    const entry = sync.deleteNote({
      accountId: context.accountId,
      conversationId: params.id,
      baseDigest: baseDigest!,
      versions,
      author,
    });
    return { entry };
  });

  return app;
}