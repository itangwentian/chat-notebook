import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';
import { sha256Hex } from './security/tokens';

/** 与客户端 LAN_SYNC_VERSION 保持一致。 */
export const SYNC_PROTOCOL = 4;

const CONVERSATION_ID_PATTERN = /^[A-Za-z0-9._:-]{1,128}$/;
const AUTHOR_PATTERN = /^[A-Za-z0-9._:@-]{1,128}$/;
const DIGEST_PATTERN = /^[a-f0-9]{64}$/;
const MAX_TIME = 4_102_444_800_000; // 2100-01-01
const MAX_TITLE_LENGTH = 5_000;
const MAX_MESSAGE_TEXT = 200_000;
const MAX_MESSAGES = 20_000;
const MAX_ATTACHMENTS_PER_MESSAGE = 20;
const MAX_RECORD_LIST = 20_000;
/** 单次批量拉取 / 批量提交允许的最大条目数。 */
export const MAX_BATCH_ITEMS = 100;

const CONVERSATION_KEYS = new Set([
  'id',
  'title',
  'createdAt',
  'updatedAt',
  'messages',
  'editHistory',
  'quotes',
  'reactions',
  'mergeRelations',
  'messageMerges',
  'document',
  'reminders',
]);

const MESSAGE_KEYS = new Set([
  'id',
  'role',
  'rawContent',
  'currentContent',
  'contentVersion',
  'createdAt',
  'updatedAt',
  'isDeleted',
  'formatSegments',
  'attachments',
  'linkCard',
]);

const LINK_CARD_KEYS = new Set(['url', 'title', 'siteName', 'description']);

const ATTACHMENT_KEYS = new Set(['id', 'kind', 'mimeType', 'durationMs', 'createdAt', 'content', 'fileName']);
const ATTACHMENT_CONTENT_KEYS = new Set(['sha256', 'sizeBytes']);

export interface ManifestEntry {
  id: string;
  digest: string | null;
  versions: Record<string, number>;
  author: string;
}

export interface SyncManifest {
  protocol: number;
  conversations: ManifestEntry[];
}

interface ConversationRow {
  session_id: string;
  digest: string | null;
  versions_json: string;
  author: string;
  deleted: number;
  payload: string | null;
  bytes: number;
  updated_at: number;
}

export interface PutNoteInput {
  accountId: string;
  conversationId: string;
  payload: unknown;
  rawBody: Buffer;
  declaredDigest: string;
  versions: Record<string, number>;
  author: string;
  /** true 表示 If-None-Match: *，只能新建。 */
  createOnly: boolean;
  /** 客户端声明的基线摘要；null 表示服务端无记录或墓碑。 */
  baseDigest: string | null;
}

export interface DeleteNoteInput {
  accountId: string;
  conversationId: string;
  baseDigest: string;
  versions: Record<string, number>;
  author: string;
}

/** 批量读取的单条结果；[entry] / [payload] 为 null 表示云端不存在或已是墓碑。 */
export interface NotePayload {
  id: string;
  entry: ManifestEntry | null;
  payload: string | null;
}

/** 批量提交的单条输入；[rawBody] 为 null 表示删除墓碑。 */
export interface BatchNoteInput {
  accountId: string;
  conversationId: string;
  rawBody: Buffer | null;
  declaredDigest: string | null;
  versions: Record<string, number>;
  author: string;
  createOnly: boolean;
  baseDigest: string | null;
}

export type BatchNoteOutcome =
  | { id: string; status: 'applied'; entry: ManifestEntry }
  | { id: string; status: 'conflict'; entry: ManifestEntry | null }
  | { id: string; status: 'error'; code: string; message: string };

export interface SyncServiceOptions {
  db: Db;
  config: AppConfig;
  clock?: () => number;
  diskFreeBytes?: (directory: string) => number;
}

export class SyncService {
  private readonly db: Db;
  private readonly config: AppConfig;
  private readonly clock: () => number;
  private readonly diskFree: (directory: string) => number;

  constructor(options: SyncServiceOptions) {
    this.db = options.db;
    this.config = options.config;
    this.clock = options.clock ?? (() => Date.now());
    this.diskFree = options.diskFreeBytes ?? (() => Number.MAX_SAFE_INTEGER);
  }

  manifest(accountId: string): SyncManifest {
    const rows = this.db
      .prepare('SELECT session_id, digest, versions_json, author, deleted FROM conversations WHERE account_id = ? ORDER BY session_id')
      .all(accountId) as Array<Pick<ConversationRow, 'session_id' | 'digest' | 'versions_json' | 'author' | 'deleted'>>;
    const manifest: SyncManifest = {
      protocol: SYNC_PROTOCOL,
      conversations: rows.map((row) => this.toEntry(row)),
    };
    const size = Buffer.byteLength(JSON.stringify(manifest), 'utf8');
    if (size > this.config.quotas.manifestBytes) {
      throw new ApiError(413, 'manifest_too_large', '同步清单超过大小限制，请减少会话数量或联系管理员');
    }
    return manifest;
  }

  getNote(accountId: string, conversationId: string): { entry: ManifestEntry; payload: string } {
    this.assertConversationId(conversationId);
    const row = this.db
      .prepare('SELECT * FROM conversations WHERE account_id = ? AND session_id = ?')
      .get(accountId, conversationId) as ConversationRow | undefined;
    if (!row || row.deleted === 1 || row.payload === null) {
      throw new ApiError(404, 'not_found', '云端不存在该会话');
    }
    return { entry: this.toEntry(row), payload: row.payload };
  }

  /**
   * 批量读取会话内容：一次查询取回多个会话，减少移动网络的往返次数。
   * 缺失或墓碑的条目返回 null；总字节超过配额时整体拒绝，由客户端拆分重试。
   */
  getNotes(accountId: string, ids: string[]): NotePayload[] {
    if (ids.length === 0) return [];
    if (ids.length > MAX_BATCH_ITEMS) {
      throw new ApiError(400, 'invalid_payload', `单次最多读取 ${MAX_BATCH_ITEMS} 个会话`);
    }
    const unique = [...new Set(ids)];
    for (const id of unique) this.assertConversationId(id);
    const placeholders = unique.map(() => '?').join(',');
    const rows = this.db
      .prepare(
        `SELECT session_id, digest, versions_json, author, deleted, payload, bytes
           FROM conversations
          WHERE account_id = ? AND session_id IN (${placeholders})`,
      )
      .all(accountId, ...unique) as Array<Pick<ConversationRow, 'session_id' | 'digest' | 'versions_json' | 'author' | 'deleted' | 'payload' | 'bytes'>>;
    const byId = new Map(rows.map((row) => [row.session_id, row]));
    const result: NotePayload[] = [];
    let totalBytes = 0;
    for (const id of unique) {
      const row = byId.get(id);
      if (!row || row.deleted === 1 || row.payload === null) {
        result.push({ id, entry: null, payload: null });
        continue;
      }
      totalBytes += row.bytes;
      if (totalBytes > this.config.quotas.fetchBytes) {
        throw new ApiError(413, 'response_too_large', '批量拉取超过大小限制，请拆分为更小的批次', {
          limitBytes: this.config.quotas.fetchBytes,
        });
      }
      result.push({ id, entry: this.toEntry(row), payload: row.payload });
    }
    return result;
  }

  /** 批量提交：逐项执行，单条冲突或校验失败只影响该项，不中断其余条目。 */
  batchApply(items: BatchNoteInput[]): BatchNoteOutcome[] {
    const outcomes: BatchNoteOutcome[] = [];
    for (const item of items) {
      try {
        const entry = item.rawBody === null
          ? this.deleteNote({
              accountId: item.accountId,
              conversationId: item.conversationId,
              baseDigest: item.baseDigest ?? '',
              versions: item.versions,
              author: item.author,
            })
          : this.putNote({
              accountId: item.accountId,
              conversationId: item.conversationId,
              payload: this.parsePayload(item),
              rawBody: item.rawBody,
              declaredDigest: item.declaredDigest ?? '',
              versions: item.versions,
              author: item.author,
              createOnly: item.createOnly,
              baseDigest: item.baseDigest,
            });
        outcomes.push({ id: item.conversationId, status: 'applied', entry });
      } catch (error) {
        if (error instanceof ApiError) {
          if (error.statusCode === 409) {
            const entry = (error.extra.entry ?? null) as ManifestEntry | null;
            outcomes.push({ id: item.conversationId, status: 'conflict', entry });
          } else {
            outcomes.push({
              id: item.conversationId,
              status: 'error',
              code: error.code,
              message: error.message,
            });
          }
          continue;
        }
        throw error;
      }
    }
    return outcomes;
  }

  private parsePayload(item: BatchNoteInput): unknown {
    if (!item.declaredDigest) {
      throw new ApiError(400, 'invalid_payload', '缺少内容摘要');
    }
    try {
      return JSON.parse(item.rawBody!.toString('utf8'));
    } catch {
      throw new ApiError(400, 'invalid_payload', '请求体必须是合法 JSON');
    }
  }

  putNote(input: PutNoteInput): ManifestEntry {
    this.assertConversationId(input.conversationId);
    this.assertVersions(input.versions, input.author);
    if (!DIGEST_PATTERN.test(input.declaredDigest)) {
      throw new ApiError(400, 'invalid_payload', '摘要格式不正确');
    }
    const actualDigest = sha256Hex(input.rawBody);
    if (actualDigest !== input.declaredDigest) {
      throw new ApiError(400, 'digest_mismatch', '内容摘要与请求体不一致');
    }
    if (input.rawBody.length > this.config.quotas.conversationBytes) {
      throw new ApiError(413, 'quota_exceeded', '单个会话超过大小限制', {
        limitBytes: this.config.quotas.conversationBytes,
      });
    }
    this.validateConversation(input.conversationId, input.payload);
    if (this.diskFree(this.config.dataDir) < this.config.disk.minFreeBytes) {
      throw new ApiError(503, 'disk_full', '服务器存储空间不足，暂时停止写入');
    }

    const now = this.clock();
    const payloadText = input.rawBody.toString('utf8');
    const payloadBytes = input.rawBody.length;
    const result = this.db.transaction(() => {
      const current = this.currentRow(input.accountId, input.conversationId);
      this.assertPrecondition(current, input, now);
      const previousBytes = current && current.deleted === 0 ? current.bytes : 0;

      if (!current || current.deleted === 1) {
        const count = (
          this.db
            .prepare('SELECT COUNT(*) AS count FROM conversations WHERE account_id = ? AND deleted = 0')
            .get(input.accountId) as { count: number }
        ).count;
        if (count >= this.config.quotas.conversations) {
          throw new ApiError(403, 'quota_exceeded', '会话数量已达上限', {
            limit: this.config.quotas.conversations,
          });
        }
      }

      const account = this.db
        .prepare('SELECT usage_bytes FROM accounts WHERE id = ?')
        .get(input.accountId) as { usage_bytes: number } | undefined;
      if (!account) throw new ApiError(401, 'unauthorized', '账户不存在');
      const nextUsage = account.usage_bytes - previousBytes + payloadBytes;
      if (nextUsage > this.config.quotas.accountBytes) {
        throw new ApiError(403, 'quota_exceeded', '账户存储空间已满', {
          usedBytes: account.usage_bytes,
          limitBytes: this.config.quotas.accountBytes,
        });
      }

      this.db
        .prepare(`
          INSERT INTO conversations
            (account_id, session_id, digest, versions_json, author, deleted, payload, bytes, updated_at)
          VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?)
          ON CONFLICT(account_id, session_id) DO UPDATE SET
            digest = excluded.digest,
            versions_json = excluded.versions_json,
            author = excluded.author,
            deleted = 0,
            payload = excluded.payload,
            bytes = excluded.bytes,
            updated_at = excluded.updated_at
        `)
        .run(
          input.accountId,
          input.conversationId,
          actualDigest,
          JSON.stringify(input.versions),
          input.author,
          payloadText,
          payloadBytes,
          now,
        );
      this.db.prepare('UPDATE accounts SET usage_bytes = ?, updated_at = ? WHERE id = ?').run(nextUsage, now, input.accountId);

      return {
        id: input.conversationId,
        digest: actualDigest,
        versions: input.versions,
        author: input.author,
      } satisfies ManifestEntry;
    });
    return result();
  }

  deleteNote(input: DeleteNoteInput): ManifestEntry {
    this.assertConversationId(input.conversationId);
    this.assertVersions(input.versions, input.author);
    if (!DIGEST_PATTERN.test(input.baseDigest)) {
      throw new ApiError(400, 'invalid_payload', '摘要格式不正确');
    }
    if (this.diskFree(this.config.dataDir) < this.config.disk.minFreeBytes) {
      throw new ApiError(503, 'disk_full', '服务器存储空间不足，暂时停止写入');
    }
    const now = this.clock();
    const run = this.db.transaction(() => {
      const current = this.currentRow(input.accountId, input.conversationId);
      if (!current || current.deleted === 1 || current.digest === null || current.digest !== input.baseDigest) {
        throw new ApiError(409, 'conflict', '云端版本已变化，请先合并', {
          entry: current ? this.toEntry(current) : null,
        });
      }
      const account = this.db
        .prepare('SELECT usage_bytes FROM accounts WHERE id = ?')
        .get(input.accountId) as { usage_bytes: number } | undefined;
      if (!account) throw new ApiError(401, 'unauthorized', '账户不存在');
      const nextUsage = Math.max(0, account.usage_bytes - current.bytes);
      this.db
        .prepare(`
          UPDATE conversations
             SET digest = NULL, versions_json = ?, author = ?, deleted = 1, payload = NULL, bytes = 0, updated_at = ?
           WHERE account_id = ? AND session_id = ?
        `)
        .run(JSON.stringify(input.versions), input.author, now, input.accountId, input.conversationId);
      this.db.prepare('UPDATE accounts SET usage_bytes = ?, updated_at = ? WHERE id = ?').run(nextUsage, now, input.accountId);
      return {
        id: input.conversationId,
        digest: null,
        versions: input.versions,
        author: input.author,
      } satisfies ManifestEntry;
    });
    return run();
  }

  /** 清理过期墓碑，并重算受影响账户的用量。 */
  gcTombstones(now = this.clock()): number {
    const cutoff = now - this.config.tombstones.retentionMs;
    const rows = this.db
      .prepare('SELECT account_id FROM conversations WHERE deleted = 1 AND updated_at < ?')
      .all(cutoff) as Array<{ account_id: string }>;
    if (rows.length === 0) return 0;
    const accounts = [...new Set(rows.map((row) => row.account_id))];
    const remove = this.db.prepare('DELETE FROM conversations WHERE deleted = 1 AND updated_at < ?');
    const recompute = this.db.prepare(`
      UPDATE accounts
         SET usage_bytes = (SELECT COALESCE(SUM(bytes), 0) FROM conversations WHERE account_id = accounts.id)
       WHERE id = ?
    `);
    this.db.transaction(() => {
      remove.run(cutoff);
      for (const accountId of accounts) recompute.run(accountId);
    })();
    return rows.length;
  }

  private currentRow(accountId: string, conversationId: string): ConversationRow | undefined {
    return this.db
      .prepare('SELECT * FROM conversations WHERE account_id = ? AND session_id = ?')
      .get(accountId, conversationId) as ConversationRow | undefined;
  }

  private assertPrecondition(
    current: ConversationRow | undefined,
    input: PutNoteInput,
    now: number,
  ): void {
    if (input.createOnly) {
      if (current) {
        throw new ApiError(409, 'conflict', '云端已存在该会话', { entry: this.toEntry(current) });
      }
      return;
    }
    const currentDigest = current && current.deleted === 0 ? current.digest : null;
    if (currentDigest !== input.baseDigest) {
      throw new ApiError(409, 'conflict', '云端版本已变化，请先合并', {
        entry: current ? this.toEntry(current) : null,
      });
    }
    void now;
  }

  private toEntry(row: {
    session_id: string;
    digest: string | null;
    versions_json: string;
    author: string;
    deleted: number;
  }): ManifestEntry {
    return {
      id: row.session_id,
      digest: row.deleted === 1 ? null : row.digest,
      versions: this.parseStoredVersions(row.versions_json),
      author: row.author,
    };
  }

  private parseStoredVersions(raw: string): Record<string, number> {
    try {
      const parsed = JSON.parse(raw) as Record<string, number>;
      return parsed && typeof parsed === 'object' ? parsed : {};
    } catch {
      return {};
    }
  }

  private assertConversationId(id: string): void {
    if (!CONVERSATION_ID_PATTERN.test(id)) {
      throw new ApiError(400, 'invalid_payload', '会话 ID 格式不正确');
    }
  }

  private assertVersions(versions: Record<string, number>, author: string): void {
    if (!AUTHOR_PATTERN.test(author)) {
      throw new ApiError(400, 'invalid_payload', '作者标识格式不正确');
    }
    const keys = Object.keys(versions);
    if (keys.length === 0 || keys.length > 50) {
      throw new ApiError(400, 'invalid_payload', '版本向量不能为空或过多');
    }
    for (const key of keys) {
      const value = versions[key];
      if (!AUTHOR_PATTERN.test(key) || !Number.isSafeInteger(value) || (value ?? 0) <= 0) {
        throw new ApiError(400, 'invalid_payload', '版本向量格式不正确');
      }
    }
    if (versions[author] === undefined) {
      throw new ApiError(400, 'invalid_payload', '作者必须包含在版本向量中');
    }
  }

  /**
   * 严格校验会话 JSON：拒绝未知字段、非文本内容与超长文本。
   * 附件只允许元数据，任何二进制内容字段都会被拒绝。
   */
  private validateConversation(conversationId: string, payload: unknown): void {
    const conversation = this.asObject(payload, '会话');
    this.assertKnownKeys(conversation, CONVERSATION_KEYS, '会话');
    if (conversation.id !== conversationId) {
      throw new ApiError(400, 'invalid_payload', '会话 ID 与请求路径不一致');
    }
    this.assertString(conversation.title, '标题', MAX_TITLE_LENGTH);
    this.assertTime(conversation.createdAt, '创建时间');
    this.assertTime(conversation.updatedAt, '更新时间');
    this.assertArray(conversation.messages, '消息列表', MAX_MESSAGES);
    for (const message of conversation.messages as unknown[]) {
      this.validateMessage(message);
    }
    this.assertList(conversation.editHistory, '编辑记录');
    this.assertList(conversation.quotes, '引用记录');
    this.assertList(conversation.reactions, '表情记录');
    this.assertList(conversation.mergeRelations, '合并关系');
    this.assertList(conversation.messageMerges, '消息合并');
    if (conversation.document !== undefined && conversation.document !== null) {
      this.asObject(conversation.document, '文档');
    }
    if (conversation.reminders !== undefined) {
      this.assertList(conversation.reminders, '提醒');
    }
  }

  private validateMessage(value: unknown): void {
    const message = this.asObject(value, '消息');
    this.assertKnownKeys(message, MESSAGE_KEYS, '消息');
    this.assertString(message.id, '消息 ID', 128);
    this.assertString(message.role, '角色', 32);
    this.assertString(message.rawContent, '原始文本', MAX_MESSAGE_TEXT);
    this.assertString(message.currentContent, '当前文本', MAX_MESSAGE_TEXT);
    if (!Number.isSafeInteger(message.contentVersion) || (message.contentVersion as number) < 0) {
      throw new ApiError(400, 'invalid_payload', '消息内容版本不正确');
    }
    this.assertTime(message.createdAt, '消息创建时间');
    this.assertTime(message.updatedAt, '消息更新时间');
    if (typeof message.isDeleted !== 'boolean') {
      throw new ApiError(400, 'invalid_payload', '消息删除标记不正确');
    }
    this.assertList(message.formatSegments, '格式片段');
    this.assertArray(message.attachments, '附件列表', MAX_ATTACHMENTS_PER_MESSAGE);
    for (const attachment of message.attachments as unknown[]) {
      this.validateAttachment(attachment);
    }
    if (message.linkCard !== undefined && message.linkCard !== null) {
      this.validateLinkCard(message.linkCard);
    }
  }

  private validateLinkCard(value: unknown): void {
    const card = this.asObject(value, '链接卡片');
    this.assertKnownKeys(card, LINK_CARD_KEYS, '链接卡片');
    this.assertString(card.url, '链接地址', 4_096);
    if (!(card.url as string).startsWith('http')) {
      throw new ApiError(400, 'invalid_payload', '链接地址不正确');
    }
    this.assertString(card.title, '链接标题', MAX_TITLE_LENGTH);
    this.assertString(card.siteName, '站点名称', 1_000);
    if (card.description !== undefined) {
      this.assertString(card.description, '链接简介', 10_000);
    }
  }

  private validateAttachment(value: unknown): void {
    const attachment = this.asObject(value, '附件');
    this.assertKnownKeys(attachment, ATTACHMENT_KEYS, '附件');
    this.assertString(attachment.id, '附件 ID', 128);
    this.assertString(attachment.kind, '附件类型', 32);
    this.assertString(attachment.mimeType, '附件 MIME 类型', 128);
    if (!Number.isSafeInteger(attachment.durationMs) || (attachment.durationMs as number) < 0) {
      throw new ApiError(400, 'invalid_payload', '附件时长不正确');
    }
    this.assertTime(attachment.createdAt, '附件创建时间');
    if (attachment.fileName !== undefined) {
      this.assertString(attachment.fileName, '附件文件名', 255);
    }
    const content = this.asObject(attachment.content, '附件内容');
    this.assertKnownKeys(content, ATTACHMENT_CONTENT_KEYS, '附件内容');
    if (typeof content.sha256 !== 'string' || !DIGEST_PATTERN.test(content.sha256)) {
      throw new ApiError(400, 'invalid_payload', '附件摘要不正确');
    }
    if (!Number.isSafeInteger(content.sizeBytes) || (content.sizeBytes as number) < 0) {
      throw new ApiError(400, 'invalid_payload', '附件大小不正确');
    }
  }

  private asObject(value: unknown, label: string): Record<string, unknown> {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      throw new ApiError(400, 'invalid_payload', `${label}必须是 JSON 对象`);
    }
    return value as Record<string, unknown>;
  }

  private assertKnownKeys(
    value: Record<string, unknown>,
    allowed: Set<string>,
    label: string,
  ): void {
    for (const key of Object.keys(value)) {
      if (!allowed.has(key)) {
        throw new ApiError(400, 'invalid_payload', `${label}包含未知字段`);
      }
    }
  }

  private assertString(value: unknown, label: string, maxLength: number): void {
    if (typeof value !== 'string' || value.length > maxLength) {
      throw new ApiError(400, 'invalid_payload', `${label}不正确`);
    }
  }

  private assertTime(value: unknown, label: string): void {
    if (!Number.isSafeInteger(value) || (value as number) < 0 || (value as number) > MAX_TIME) {
      throw new ApiError(400, 'invalid_payload', `${label}不正确`);
    }
  }

  private assertArray(value: unknown, label: string, maxLength: number): void {
    if (!Array.isArray(value) || value.length > maxLength) {
      throw new ApiError(400, 'invalid_payload', `${label}不正确`);
    }
  }

  private assertList(value: unknown, label: string): void {
    this.assertArray(value, label, MAX_RECORD_LIST);
    for (const item of value as unknown[]) {
      this.asObject(item, label);
    }
  }
}