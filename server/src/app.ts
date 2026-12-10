import Fastify, {
  type FastifyInstance,
  type FastifyRequest,
  type FastifyServerOptions,
} from 'fastify';
import { Transform } from 'node:stream';
import { createGunzip } from 'node:zlib';
import { timingSafeEqual } from 'node:crypto';
import { z } from 'zod';
import { AuthService, type AuthContext } from './auth';
import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';
import { parseLanguage, translate } from './i18n';
import { ByteRateLimiter, SlidingWindowLimiter, enforceLimit } from './rateLimit';
import { diskFreeBytes as defaultDiskFreeBytes } from './disk';
import { MAX_BATCH_ITEMS, SyncService } from './sync';
import { ShareService, renderUnavailableSharePage } from './share';
import { maskAccountId, sha256Hex } from './security/tokens';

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

const heartbeatSchema = z
  .object({
    deviceId: z.string().min(16).max(64),
    name: z.string().min(1).max(50).optional(),
    platform: z.string().min(1).max(30).optional(),
  })
  .strict();

const fetchNotesSchema = z
  .object({
    ids: z.array(z.string().min(1).max(128)).min(1).max(MAX_BATCH_ITEMS),
  })
  .strict();

const batchNoteSchema = z
  .object({
    id: z.string().min(1).max(128),
    /** null 表示删除墓碑。 */
    payload: z.string().nullable(),
    digest: z.string().regex(/^[a-f0-9]{64}$/).nullable(),
    versions: z.record(z.string(), z.number()),
    author: z.string().min(1).max(128),
    baseDigest: z.string().regex(/^[a-f0-9]{64}$/).nullable(),
    createOnly: z.boolean().optional(),
  })
  .strict();

const batchNotesSchema = z
  .object({
    items: z.array(batchNoteSchema).min(1).max(MAX_BATCH_ITEMS),
  })
  .strict();

const shareEnableSchema = z
  .object({
    enabled: z.boolean(),
  })
  .strict();

/** 支持 W/ 前缀与逗号分隔的 ETag 列表。 */
function etagMatches(header: string | undefined, etag: string): boolean {
  if (!header) return false;
  if (header.trim() === '*') return true;
  return header.split(',').some((part) => part.trim().replace(/^W\//, '') === etag);
}

function parseBody<T>(schema: z.ZodType<T>, body: unknown): T {
  const result = schema.safeParse(body ?? {});
  if (!result.success) {
    throw new ApiError(400, 'invalid_payload', 'invalid_payload');
  }
  return result.data;
}

function headerValue(request: FastifyRequest, name: string): string | undefined {
  const value = request.headers[name];
  if (Array.isArray(value)) return value[0];
  return value;
}

/** 客户端上报的 App 版本号；限制长度，避免异常头污染维测数据。 */
function appVersionOf(request: FastifyRequest): string | undefined {
  const raw = headerValue(request, 'x-app-version')?.trim();
  return raw ? raw.slice(0, 64) : undefined;
}

/** 客户端上报的设备型号；限制长度，避免异常头污染维测数据。 */
function deviceModelOf(request: FastifyRequest): string | undefined {
  const raw = headerValue(request, 'x-device-model')?.trim();
  return raw ? raw.slice(0, 64) : undefined;
}

/** 恒定时间比较管理员令牌，避免逐字符比较泄露前缀。 */
function adminTokenMatches(expected: string, provided: string | undefined): boolean {
  if (!provided) return false;
  const expectedBytes = Buffer.from(expected, 'utf8');
  const providedBytes = Buffer.from(provided, 'utf8');
  if (providedBytes.length !== expectedBytes.length) return false;
  return timingSafeEqual(providedBytes, expectedBytes);
}

function parseVersionsHeader(raw: string | undefined): Record<string, number> {
  if (!raw || raw.length > 4096) {
    throw new ApiError(400, 'invalid_payload', 'versions_missing');
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new ApiError(400, 'invalid_payload', 'versions_invalid_json');
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    throw new ApiError(400, 'invalid_payload', 'versions_not_object');
  }
  const versions: Record<string, number> = {};
  for (const [key, value] of Object.entries(parsed)) {
    if (typeof value !== 'number') {
      throw new ApiError(400, 'invalid_payload', 'versions_value_not_number');
    }
    versions[key] = value;
  }
  return versions;
}

function parseIfMatch(request: FastifyRequest, requireDigest: boolean): string | null {
  const raw = headerValue(request, 'if-match');
  if (!raw) {
    throw new ApiError(428, 'precondition_required', 'if_match_required');
  }
  if (raw === 'null' || raw === '"null"') {
    if (requireDigest) throw new ApiError(400, 'invalid_payload', 'base_digest_required');
    return null;
  }
  const value = raw.replace(/^W\//, '').replace(/"/g, '');
  if (!/^[a-f0-9]{64}$/.test(value)) {
    throw new ApiError(400, 'invalid_payload', 'if_match_invalid');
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
  const shares = new ShareService({ db, config, clock });

  const writeRequests = new SlidingWindowLimiter(config.rateLimits.writeRequestsMinute, 60_000);
  const writeBytes = new ByteRateLimiter(config.rateLimits.writeBytesMinute, 60_000);
  const shareReads = new SlidingWindowLimiter(config.rateLimits.shareReadIpMinute, 60_000);

  app.removeContentTypeParser('application/json');
  app.removeContentTypeParser('text/plain');
  app.addContentTypeParser('application/json', { parseAs: 'buffer' }, (request, body, done) => {
    const buffer = Buffer.isBuffer(body) ? body : Buffer.from(body);
    request.rawBody = buffer;
    try {
      done(null, JSON.parse(buffer.toString('utf8')));
    } catch {
      done(new ApiError(400, 'invalid_payload', 'invalid_json'));
    }
  });
  app.addContentTypeParser('*', { parseAs: 'buffer' }, (_request, _body, done) => {
    done(new ApiError(415, 'unsupported_media_type', 'unsupported_media_type'));
  });

  // 客户端可用 Content-Encoding: gzip 压缩请求体；解压后大小仍受 bodyLimit 限制。
  app.addHook('preParsing', async (request, _reply, payload) => {
    const encoding = headerValue(request, 'content-encoding')?.toLowerCase();
    if (!encoding || encoding === 'identity') return payload;
    if (encoding !== 'gzip') {
      throw new ApiError(415, 'unsupported_encoding', 'unsupported_encoding');
    }
    const limit = config.bodyLimitBytes;
    // 解压后的长度与压缩体长度不同，去掉 Content-Length 让解析器跳过长度校验。
    delete request.headers['content-length'];
    let size = 0;
    const gunzip = createGunzip();
    const counter = new Transform({
      transform(chunk: Buffer, _encoding, callback) {
        size += chunk.length;
        if (size > limit) {
          callback(new ApiError(413, 'payload_too_large', 'decompressed_payload_too_large'));
          return;
        }
        callback(null, chunk);
      },
    });
    gunzip.on('error', () => counter.destroy(new ApiError(400, 'invalid_payload', 'gzip_corrupted')));
    payload.pipe(gunzip).pipe(counter);
    return counter;
  });

  app.addHook('onRequest', async (request) => {
    if (config.requireHttps && request.url !== '/healthz' && request.protocol !== 'https') {
      throw new ApiError(403, 'https_required', 'https_required');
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
    const language = parseLanguage(headerValue(request, 'accept-language'));
    if (error instanceof ApiError) {
      const retryAfter = error.extra.retryAfterSeconds;
      if (typeof retryAfter === 'number') {
        reply.header('retry-after', String(retryAfter));
      }
      return reply.code(error.statusCode).send({
        code: error.code,
        message: translate(language, error.messageKey, error.params),
        ...error.extra,
      });
    }
    const code = (error as { code?: string }).code;
    if (code === 'FST_ERR_CTP_BODY_TOO_LARGE') {
      return reply.code(413).send({
        code: 'payload_too_large',
        message: translate(language, 'payload_too_large'),
      });
    }
    if (code === 'FST_ERR_CTP_INVALID_MEDIA_TYPE') {
      return reply.code(415).send({
        code: 'unsupported_media_type',
        message: translate(language, 'unsupported_media_type'),
      });
    }
    if (code === 'FST_ERR_CTP_EMPTY_JSON_BODY' || code === 'FST_ERR_CTP_INVALID_JSON_BODY') {
      return reply.code(400).send({
        code: 'invalid_payload',
        message: translate(language, 'invalid_json'),
      });
    }
    if ((error as { statusCode?: number }).statusCode === 400) {
      return reply.code(400).send({
        code: 'invalid_payload',
        message: translate(language, 'invalid_payload'),
      });
    }
    request.log.error(
      { err: { name: (error as Error).name, code } },
      'unhandled request error',
    );
    return reply.code(500).send({
      code: 'internal_error',
      message: translate(language, 'internal_error'),
    });
  });

  app.setNotFoundHandler((request, reply) => {
    const language = parseLanguage(headerValue(request, 'accept-language'));
    reply.code(404).send({ code: 'not_found', message: translate(language, 'not_found') });
  });

  const requireAuth = async (request: FastifyRequest): Promise<AuthContext> => {
    const header = request.headers.authorization;
    if (!header || !header.startsWith('Bearer ')) {
      throw new ApiError(401, 'unauthorized', 'unauthorized');
    }
    const token = header.slice('Bearer '.length).trim();
    if (!token) throw new ApiError(401, 'unauthorized', 'unauthorized');
    const appVersion = appVersionOf(request);
    const deviceModel = deviceModelOf(request);
    return auth.authenticate(token, {
      ip: request.ip,
      ...(appVersion ? { appVersion } : {}),
      ...(deviceModel ? { deviceModel } : {}),
    });
  };

  const requireCaptcha = (request: FastifyRequest): void => {
    if (!config.captchaEnabled) return;
    const token = headerValue(request, 'x-captcha-token');
    if (!token) {
      throw new ApiError(403, 'captcha_required', 'captcha_required');
    }
  };

  app.get('/healthz', async (_request, reply) => {
    reply.header('cache-control', 'no-store');
    return { status: 'ok' };
  });

  // ------------------------------------------------------------------ 维测

  // 需要管理员令牌；未配置 ADMIN_TOKEN 时按不存在处理，避免暴露管理入口。
  app.get('/v1/admin/diagnostics', async (request, reply) => {
    if (!config.adminToken) throw new ApiError(404, 'not_found', 'not_found');
    if (!adminTokenMatches(config.adminToken, headerValue(request, 'x-admin-token'))) {
      throw new ApiError(401, 'unauthorized', 'admin_token_invalid');
    }
    reply.header('cache-control', 'no-store');
    return auth.diagnostics();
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
    const appVersion = appVersionOf(request);
    const deviceModel = deviceModelOf(request);
    return auth.login({
      challengeId: body.challengeId,
      signature: body.signature,
      ip: request.ip,
      ...(body.deviceName ? { deviceName: body.deviceName } : {}),
      ...(body.platform ? { platform: body.platform } : {}),
      ...(appVersion ? { appVersion } : {}),
      ...(deviceModel ? { deviceModel } : {}),
    });
  });

  app.post('/v1/auth/refresh', async (request) => {
    const body = parseBody(refreshSchema, request.body);
    const appVersion = appVersionOf(request);
    const deviceModel = deviceModelOf(request);
    return auth.refresh({
      refreshToken: body.refreshToken,
      signature: body.signature,
      ip: request.ip,
      ...(appVersion ? { appVersion } : {}),
      ...(deviceModel ? { deviceModel } : {}),
    });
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

  app.post('/v1/devices/heartbeat', async (request, reply) => {
    const context = await requireAuth(request);
    const body = parseBody(heartbeatSchema, request.body);
    auth.heartbeat(context, {
      deviceId: body.deviceId,
      ...(body.name ? { name: body.name } : {}),
      ...(body.platform ? { platform: body.platform } : {}),
    });
    return reply.code(204).send();
  });

  app.get('/v1/devices', async (request) => {
    const context = await requireAuth(request);
    return { devices: auth.listDevices(context) };
  });

  app.delete('/v1/devices/:deviceId', async (request, reply) => {
    const context = await requireAuth(request);
    const params = request.params as { deviceId?: string };
    if (!params.deviceId) throw new ApiError(404, 'not_found', 'device_not_found');
    auth.removeDevice(context, params.deviceId);
    return reply.code(204).send();
  });

  app.delete('/v1/sessions/:id', async (request, reply) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(404, 'not_found', 'session_not_found');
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
      throw new ApiError(428, 'precondition_required', 'delete_account_challenge_required');
    }
    auth.deleteAccount(context, challengeId, signature);
    return reply.code(204).send();
  });

  // ------------------------------------------------------------------ 同步

  app.get('/v1/sync/manifest', async (request, reply) => {
    const context = await requireAuth(request);
    const manifest = sync.manifest(context.accountId, context.sessionId);
    // 以序列化结果计算 ETag：内容未变时客户端带 If-None-Match 即可拿到 304，省掉整份清单。
    const body = JSON.stringify(manifest);
    const etag = `"${sha256Hex(Buffer.from(body, 'utf8'))}"`;
    reply.header('etag', etag);
    reply.header('cache-control', 'private, no-cache');
    if (etagMatches(headerValue(request, 'if-none-match'), etag)) {
      return reply.code(304).send();
    }
    reply.header('content-type', 'application/json; charset=utf-8');
    return reply.send(body);
  });

  // 批量拉取：一次请求取回多个会话，显著减少移动网络的往返次数。
  app.post('/v1/sync/notes/fetch', async (request, reply) => {
    const context = await requireAuth(request);
    const body = parseBody(fetchNotesSchema, request.body);
    const notes = sync.getNotes(context.accountId, body.ids, context.sessionId);
    reply.header('content-type', 'application/json; charset=utf-8');
    return reply.send(JSON.stringify({ notes }));
  });

  // 批量提交：逐项返回 applied / conflict / error，单项失败不影响其余条目。
  app.post('/v1/sync/notes/batch', async (request) => {
    const context = await requireAuth(request);
    const body = parseBody(batchNotesSchema, request.body);
    const now = clock();
    // 批量不绕过限流：按条目数计次、按未压缩字节计量。
    for (let index = 0; index < body.items.length; index += 1) {
      enforceLimit(writeRequests.consume(`write:${context.accountId}`, now));
    }
    let totalBytes = 0;
    for (const item of body.items) {
      if (item.payload !== null) totalBytes += Buffer.byteLength(item.payload, 'utf8');
    }
    enforceLimit(writeBytes.consume(`bytes:${context.accountId}`, totalBytes, now));
    const results = sync.batchApply(
      body.items.map((item) => ({
        accountId: context.accountId,
        conversationId: item.id,
        rawBody: item.payload === null ? null : Buffer.from(item.payload, 'utf8'),
        declaredDigest: item.digest,
        versions: item.versions,
        author: item.author,
        createOnly: item.createOnly ?? item.baseDigest === null,
        baseDigest: item.baseDigest,
        writerSessionId: context.sessionId,
      })),
    );
    return { results };
  });

  app.get('/v1/sync/notes/:id', async (request, reply) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(404, 'not_found', 'conversation_not_found');
    const { entry, payload } = sync.getNote(context.accountId, params.id, context.sessionId);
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
    if (!params.id) throw new ApiError(400, 'invalid_payload', 'conversation_id_missing');
    if (!request.rawBody) throw new ApiError(400, 'invalid_payload', 'json_text_required');
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));
    enforceLimit(writeBytes.consume(`bytes:${context.accountId}`, request.rawBody.length, clock()));

    const declaredDigest = headerValue(request, 'x-sync-digest');
    if (!declaredDigest) throw new ApiError(400, 'invalid_payload', 'digest_missing');
    const versions = parseVersionsHeader(headerValue(request, 'x-sync-versions'));
    const author = headerValue(request, 'x-sync-author');
    if (!author) throw new ApiError(400, 'invalid_payload', 'author_missing');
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
      writerSessionId: context.sessionId,
    });
    return { entry };
  });

  app.delete('/v1/sync/notes/:id', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { id?: string };
    if (!params.id) throw new ApiError(400, 'invalid_payload', 'conversation_id_missing');
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));

    const baseDigest = parseIfMatch(request, true);
    const versions = parseVersionsHeader(headerValue(request, 'x-sync-versions'));
    const author = headerValue(request, 'x-sync-author');
    if (!author) throw new ApiError(400, 'invalid_payload', 'author_missing');
    const entry = sync.deleteNote({
      accountId: context.accountId,
      conversationId: params.id,
      baseDigest: baseDigest!,
      versions,
      author,
    });
    return { entry };
  });

  // ------------------------------------------------------------------ 分享

  const shareBaseUrl = (request: FastifyRequest): string =>
    config.publicBaseUrl ?? `${request.protocol}://${request.host}`;

  app.get('/v1/shares', async (request) => {
    const context = await requireAuth(request);
    return { shares: shares.list(context.accountId) };
  });

  app.get('/v1/share/:sessionId', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { sessionId?: string };
    if (!params.sessionId) throw new ApiError(404, 'not_found', 'conversation_not_found');
    return shares.status(context.accountId, params.sessionId, shareBaseUrl(request));
  });

  app.post('/v1/share/:sessionId', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { sessionId?: string };
    if (!params.sessionId) throw new ApiError(400, 'invalid_payload', 'conversation_id_missing');
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));
    return shares.create(context.accountId, params.sessionId, shareBaseUrl(request));
  });

  app.post('/v1/share/:sessionId/enable', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { sessionId?: string };
    if (!params.sessionId) throw new ApiError(400, 'invalid_payload', 'conversation_id_missing');
    const body = parseBody(shareEnableSchema, request.body);
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));
    return shares.setEnabled(context.accountId, params.sessionId, body.enabled, shareBaseUrl(request));
  });

  app.post('/v1/share/:sessionId/regenerate', async (request) => {
    const context = await requireAuth(request);
    const params = request.params as { sessionId?: string };
    if (!params.sessionId) throw new ApiError(400, 'invalid_payload', 'conversation_id_missing');
    enforceLimit(writeRequests.consume(`write:${context.accountId}`, clock()));
    return shares.regenerate(context.accountId, params.sessionId, shareBaseUrl(request));
  });

  // 公开访客页：免登录只读，仅展示最新成功同步版本的文字内容。
  app.get('/share/:token', async (request, reply) => {
    const params = request.params as { token?: string };
    const language = parseLanguage(headerValue(request, 'accept-language'));
    enforceLimit(shareReads.consume(`share:${request.ip}`, clock()));
    const page = params.token
      ? shares.renderPublicPage(params.token, language)
      : { kind: 'missing' as const };
    if (page.kind === 'ok') {
      reply.header('content-type', 'text/html; charset=utf-8');
      return reply.send(page.html);
    }
    if (page.kind === 'missing') throw new ApiError(404, 'not_found', 'not_found');
    // 停止分享或链接已失效时给出友好的 HTML 提示，而不是原始 JSON 错误。
    reply.code(404).header('content-type', 'text/html; charset=utf-8');
    return reply.send(renderUnavailableSharePage(page.kind, language));
  });

  return app;
}
