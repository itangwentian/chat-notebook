import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';
import type { MessageKey } from './i18n';
import { sha256Hex } from './security/tokens';
import { ShareService } from './share';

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
  'messageOrder',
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
// 投影片段不是客户端提交的完整版本，不能复用其版本向量。
const PROJECTION_AUTHOR = ':server-projection';

class UnknownSyncField extends ApiError {
  constructor(field: MessageKey) {
    super(400, 'invalid_payload', 'field_unknown', { field });
  }
}

type SyncObject = Record<string, unknown>;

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
  projection_session_id: string | null;
  projection_origin_versions_json: string | null;
}

type EntryRow = Pick<ConversationRow, 'session_id' | 'digest' | 'versions_json' | 'author' | 'deleted' |
  'projection_session_id' | 'projection_origin_versions_json'>;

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
  writerSessionId?: string;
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
  writerSessionId?: string;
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
    this.shares = new ShareService({ db: options.db, config: options.config, clock: this.clock });
  }

  private readonly shares: ShareService;

  manifest(accountId: string, viewerSessionId?: string): SyncManifest {
    const rows = this.db
      .prepare(`SELECT session_id, digest, versions_json, author, deleted, projection_session_id,
                       projection_origin_versions_json FROM conversations WHERE account_id = ? ORDER BY session_id`)
      .all(accountId) as EntryRow[];
    const manifest: SyncManifest = {
      protocol: SYNC_PROTOCOL,
      conversations: rows.map((row) => this.toEntry(row, viewerSessionId)),
    };
    const size = Buffer.byteLength(JSON.stringify(manifest), 'utf8');
    if (size > this.config.quotas.manifestBytes) {
      throw new ApiError(413, 'manifest_too_large', 'manifest_too_large');
    }
    return manifest;
  }

  getNote(accountId: string, conversationId: string, viewerSessionId?: string): { entry: ManifestEntry; payload: string } {
    this.assertConversationId(conversationId);
    const row = this.db
      .prepare('SELECT * FROM conversations WHERE account_id = ? AND session_id = ?')
      .get(accountId, conversationId) as ConversationRow | undefined;
    if (!row || row.deleted === 1 || row.payload === null) {
      throw new ApiError(404, 'not_found', 'conversation_not_found');
    }
    return { entry: this.toEntry(row, viewerSessionId), payload: row.payload };
  }

  /**
   * 批量读取会话内容：一次查询取回多个会话，减少移动网络的往返次数。
   * 缺失或墓碑的条目返回 null；总字节超过配额时整体拒绝，由客户端拆分重试。
   */
  getNotes(accountId: string, ids: string[], viewerSessionId?: string): NotePayload[] {
    if (ids.length === 0) return [];
    if (ids.length > MAX_BATCH_ITEMS) {
      throw new ApiError(400, 'invalid_payload', 'batch_read_limit', { limit: MAX_BATCH_ITEMS });
    }
    const unique = [...new Set(ids)];
    for (const id of unique) this.assertConversationId(id);
    const placeholders = unique.map(() => '?').join(',');
    const rows = this.db
      .prepare(
        `SELECT session_id, digest, versions_json, author, deleted, payload, bytes,
                projection_session_id, projection_origin_versions_json
           FROM conversations
          WHERE account_id = ? AND session_id IN (${placeholders})`,
      )
      .all(accountId, ...unique) as Array<EntryRow & Pick<ConversationRow, 'payload' | 'bytes'>>;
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
        throw new ApiError(413, 'response_too_large', 'batch_read_too_large', {}, {
          limitBytes: this.config.quotas.fetchBytes,
        });
      }
      result.push({ id, entry: this.toEntry(row, viewerSessionId), payload: row.payload });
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
              ...(item.writerSessionId ? { writerSessionId: item.writerSessionId } : {}),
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
      throw new ApiError(400, 'invalid_payload', 'digest_missing');
    }
    try {
      return JSON.parse(item.rawBody!.toString('utf8'));
    } catch {
      throw new ApiError(400, 'invalid_payload', 'invalid_json');
    }
  }

  putNote(input: PutNoteInput): ManifestEntry {
    this.assertConversationId(input.conversationId);
    this.assertVersions(input.versions, input.author);
    if (!DIGEST_PATTERN.test(input.declaredDigest)) {
      throw new ApiError(400, 'invalid_payload', 'digest_format_invalid');
    }
    const actualDigest = sha256Hex(input.rawBody);
    if (actualDigest !== input.declaredDigest) {
      throw new ApiError(400, 'digest_mismatch', 'digest_mismatch');
    }
    if (input.rawBody.length > this.config.quotas.conversationBytes) {
      throw new ApiError(413, 'quota_exceeded', 'conversation_too_large', {}, {
        limitBytes: this.config.quotas.conversationBytes,
      });
    }
    const { conversation, skipped } = this.validateConversation(input.conversationId, input.payload);
    if (this.diskFree(this.config.dataDir) < this.config.disk.minFreeBytes) {
      throw new ApiError(503, 'disk_full', 'disk_full');
    }

    const now = this.clock();
    const result = this.db.transaction(() => {
      const current = this.currentRow(input.accountId, input.conversationId);
      this.assertPrecondition(current, input, now);
      const previousBytes = current && current.deleted === 0 ? current.bytes : 0;
      let payloadText = input.rawBody.toString('utf8');
      let digest = actualDigest;
      let versions = input.versions;
      let author = input.author;
      let originVersions: Record<string, number> | null = null;
      const previousVersions = current ? this.parseStoredVersions(current.versions_json) : {};

      if (skipped.size > 0) {
        const previous = current && current.deleted === 0 && current.payload !== null
          ? JSON.parse(current.payload) as SyncObject
          : undefined;
        payloadText = JSON.stringify(this.projectConversation(conversation, skipped, previous));
        digest = sha256Hex(payloadText);
        // 同一投影反复上传不会重写内容或推进版本。
        if (current && current.deleted === 0 && current.digest === digest) return this.toEntry(current, input.writerSessionId);

        // 至少保留一份尚未被云端确认的客户端修订，避免投影覆盖上传端的完整记录。
        const pendingRevision = Object.entries(input.versions).find(([key, version]) =>
          key !== PROJECTION_AUTHOR && version > (previousVersions[key] ?? 0));
        if (!pendingRevision) {
          throw new ApiError(409, 'conflict', 'conflict_merge', {}, {
            entry: current ? this.toEntry(current) : null,
          });
        }
        const projectionVersion = Math.max(previousVersions[PROJECTION_AUTHOR] ?? 0, input.versions[PROJECTION_AUTHOR] ?? 0) + 1;
        versions = { ...previousVersions, [PROJECTION_AUTHOR]: projectionVersion };
        author = PROJECTION_AUTHOR;
        this.assertVersions(versions, author);
        // 上传会话看到一个严格落后于完整本地版本的向量；不要把保留的旧消息合并回上传端。
        // 其他设备仍看到已发布的投影版本。只更改向量视图，不伪造摘要或已保存的内容。
        if (input.writerSessionId) {
          const [key, version] = pendingRevision;
          originVersions = { ...input.versions };
          if (version > 1) originVersions[key] = version - 1;
          else delete originVersions[key];
        }
      } else {
        versions = this.carryProjectionVersion(input.versions, previousVersions);
      }

      const payloadBytes = Buffer.byteLength(payloadText, 'utf8');
      if (payloadBytes > this.config.quotas.conversationBytes) {
        throw new ApiError(413, 'quota_exceeded', 'conversation_too_large', {}, {
          limitBytes: this.config.quotas.conversationBytes,
        });
      }

      if (!current || current.deleted === 1) {
        const count = (
          this.db
            .prepare('SELECT COUNT(*) AS count FROM conversations WHERE account_id = ? AND deleted = 0')
            .get(input.accountId) as { count: number }
        ).count;
        if (count >= this.config.quotas.conversations) {
          throw new ApiError(403, 'quota_exceeded', 'conversation_limit', {}, {
            limit: this.config.quotas.conversations,
          });
        }
      }

      const account = this.db
        .prepare('SELECT usage_bytes FROM accounts WHERE id = ?')
        .get(input.accountId) as { usage_bytes: number } | undefined;
      if (!account) throw new ApiError(401, 'unauthorized', 'account_not_found');
      const nextUsage = account.usage_bytes - previousBytes + payloadBytes;
      if (nextUsage > this.config.quotas.accountBytes) {
        throw new ApiError(403, 'quota_exceeded', 'account_storage_full', {}, {
          usedBytes: account.usage_bytes,
          limitBytes: this.config.quotas.accountBytes,
        });
      }

      this.db
        .prepare(`
          INSERT INTO conversations
            (account_id, session_id, digest, versions_json, author, deleted, payload, bytes, updated_at,
             projection_session_id, projection_origin_versions_json)
          VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)
          ON CONFLICT(account_id, session_id) DO UPDATE SET
            digest = excluded.digest,
            versions_json = excluded.versions_json,
            author = excluded.author,
            deleted = 0,
            payload = excluded.payload,
            bytes = excluded.bytes,
            updated_at = excluded.updated_at,
            projection_session_id = excluded.projection_session_id,
            projection_origin_versions_json = excluded.projection_origin_versions_json
        `)
        .run(
          input.accountId,
          input.conversationId,
          digest,
          JSON.stringify(versions),
          author,
          payloadText,
          payloadBytes,
          now,
          originVersions ? input.writerSessionId : null,
          originVersions ? JSON.stringify(originVersions) : null,
        );
      this.db.prepare('UPDATE accounts SET usage_bytes = ?, updated_at = ? WHERE id = ?').run(nextUsage, now, input.accountId);

      return {
        id: input.conversationId,
        digest,
        versions: originVersions ?? versions,
        author: originVersions ? Object.keys(originVersions)[0] ?? author : author,
      } satisfies ManifestEntry;
    });
    return result();
  }

  deleteNote(input: DeleteNoteInput): ManifestEntry {
    this.assertConversationId(input.conversationId);
    this.assertVersions(input.versions, input.author);
    if (!DIGEST_PATTERN.test(input.baseDigest)) {
      throw new ApiError(400, 'invalid_payload', 'digest_format_invalid');
    }
    if (this.diskFree(this.config.dataDir) < this.config.disk.minFreeBytes) {
      throw new ApiError(503, 'disk_full', 'disk_full');
    }
    const now = this.clock();
    const run = this.db.transaction(() => {
      const current = this.currentRow(input.accountId, input.conversationId);
      if (!current || current.deleted === 1 || current.digest === null || current.digest !== input.baseDigest) {
        throw new ApiError(409, 'conflict', 'conflict_merge', {}, {
          entry: current ? this.toEntry(current) : null,
        });
      }
      const account = this.db
        .prepare('SELECT usage_bytes FROM accounts WHERE id = ?')
        .get(input.accountId) as { usage_bytes: number } | undefined;
      if (!account) throw new ApiError(401, 'unauthorized', 'account_not_found');
      const nextUsage = Math.max(0, account.usage_bytes - current.bytes);
      const versions = this.carryProjectionVersion(input.versions, this.parseStoredVersions(current.versions_json));
      this.db
        .prepare(`
          UPDATE conversations
             SET digest = NULL, versions_json = ?, author = ?, deleted = 1, payload = NULL, bytes = 0, updated_at = ?,
                 projection_session_id = NULL, projection_origin_versions_json = NULL
           WHERE account_id = ? AND session_id = ?
        `)
        .run(JSON.stringify(versions), input.author, now, input.accountId, input.conversationId);
      // 删除会话即永久撤销其分享链接，之后不得因恢复或重新同步而复活。
      this.shares.revokeForSession(input.accountId, input.conversationId, now);
      this.db.prepare('UPDATE accounts SET usage_bytes = ?, updated_at = ? WHERE id = ?').run(nextUsage, now, input.accountId);
      return {
        id: input.conversationId,
        digest: null,
        versions,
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
        throw new ApiError(409, 'conflict', 'conversation_exists', {}, { entry: this.toEntry(current) });
      }
      return;
    }
    const currentDigest = current && current.deleted === 0 ? current.digest : null;
    if (currentDigest !== input.baseDigest) {
      throw new ApiError(409, 'conflict', 'conflict_merge', {}, {
        entry: current ? this.toEntry(current) : null,
      });
    }
    void now;
  }

  private toEntry(row: EntryRow, viewerSessionId?: string): ManifestEntry {
    const origin = viewerSessionId && viewerSessionId === row.projection_session_id && row.projection_origin_versions_json;
    const versions = this.parseStoredVersions(origin || row.versions_json);
    return {
      id: row.session_id,
      digest: row.deleted === 1 ? null : row.digest,
      versions,
      author: origin ? Object.keys(versions)[0] ?? row.author : row.author,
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

  private carryProjectionVersion(incoming: Record<string, number>, previous: Record<string, number>): Record<string, number> {
    const projection = previous[PROJECTION_AUTHOR] ?? 0;
    // 上传端未看到该投影计数；完整提交（或墓碑）仍须让已拉取投影的设备认出新版本。
    if (projection <= (incoming[PROJECTION_AUTHOR] ?? 0)) return incoming;
    return { ...incoming, [PROJECTION_AUTHOR]: projection };
  }

  private assertConversationId(id: string): void {
    if (!CONVERSATION_ID_PATTERN.test(id)) {
      throw new ApiError(400, 'invalid_payload', 'conversation_id_invalid');
    }
  }

  private assertVersions(versions: Record<string, number>, author: string): void {
    if (!AUTHOR_PATTERN.test(author)) {
      throw new ApiError(400, 'invalid_payload', 'author_invalid');
    }
    const keys = Object.keys(versions);
    if (keys.length === 0 || keys.filter((key) => key !== PROJECTION_AUTHOR).length > 50) {
      throw new ApiError(400, 'invalid_payload', 'versions_empty_or_too_many');
    }
    for (const key of keys) {
      const value = versions[key];
      if (!AUTHOR_PATTERN.test(key) || !Number.isSafeInteger(value) || (value ?? 0) <= 0) {
        throw new ApiError(400, 'invalid_payload', 'versions_format_invalid');
      }
    }
    if (versions[author] === undefined) {
      throw new ApiError(400, 'invalid_payload', 'versions_author_missing');
    }
  }

  /**
   * 严格校验会话与已知字段。消息级字段错误（未知字段、类型或取值不合法等）
   * 只跳过该消息及其相关新记录；会话级字段错误仍然拒绝整个提交。
   */
  private validateConversation(conversationId: string, payload: unknown): { conversation: SyncObject; skipped: Set<string> } {
    const conversation = this.asObject(payload, 'label.conversation');
    this.assertKnownKeys(conversation, CONVERSATION_KEYS, 'label.conversation');
    if (conversation.id !== conversationId) {
      throw new ApiError(400, 'invalid_payload', 'conversation_id_mismatch');
    }
    this.assertString(conversation.title, 'label.title', MAX_TITLE_LENGTH);
    this.assertTime(conversation.createdAt, 'label.createdAt');
    this.assertTime(conversation.updatedAt, 'label.updatedAt');
    this.assertArray(conversation.messages, 'label.messages', MAX_MESSAGES);
    const skipped = new Set<string>();
    const seen = new Set<string>();
    for (const value of conversation.messages as unknown[]) {
      const message = this.asObject(value, 'label.message');
      this.assertString(message.id, 'label.messageId', 128);
      const id = message.id as string;
      if (seen.has(id)) throw new ApiError(400, 'invalid_payload', 'message_id_duplicate');
      seen.add(id);
      try {
        this.validateMessage(message);
      } catch {
        // 单条消息字段无效时跳过该气泡，避免影响同会话其他消息与其他会话的同步。
        skipped.add(id);
      }
    }
    this.assertList(conversation.editHistory, 'label.editHistory');
    this.assertList(conversation.quotes, 'label.quotes');
    this.assertList(conversation.reactions, 'label.reactions');
    this.assertList(conversation.mergeRelations, 'label.mergeRelations');
    this.assertList(conversation.messageMerges, 'label.messageMerges');
    if (conversation.document !== undefined && conversation.document !== null) {
      this.asObject(conversation.document, 'label.document');
    }
    if (conversation.reminders !== undefined) {
      this.assertList(conversation.reminders, 'label.reminders');
    }
    if (conversation.messageOrder !== undefined) {
      this.assertMessageOrder(conversation.messageOrder);
    }
    return { conversation, skipped };
  }

  /** 手动顺序必须是去重后的消息 ID 字符串数组，数量不超过消息上限。 */
  private assertMessageOrder(value: unknown): void {
    this.assertArray(value, 'label.messageOrder', MAX_MESSAGES);
    const seen = new Set<string>();
    for (const item of value as unknown[]) {
      if (typeof item !== 'string' || item.length === 0 || item.length > 128 || seen.has(item)) {
        throw new ApiError(400, 'invalid_payload', 'message_order_invalid');
      }
      seen.add(item);
    }
  }

  private projectConversation(conversation: SyncObject, skipped: ReadonlySet<string>, previous?: SyncObject): SyncObject {
    const projection = { ...conversation };
    const listed = (object: SyncObject | undefined, key: string) =>
      (object?.[key] ?? []) as SyncObject[];
    const matches = (value: unknown) => typeof value === 'string' && skipped.has(value);
    const maps: Array<[string, (row: SyncObject) => boolean, string[]]> = [
      ['messages', (x) => matches(x.id), ['id']],
      ['editHistory', (x) => matches(x.messageId), ['messageId', 'fromVersion', 'toVersion']],
      ['quotes', (x) => matches(x.messageId) || matches(x.quotedMessageId), ['messageId']],
      ['reactions', (x) => matches(x.messageId), ['messageId', 'emoji']],
      ['mergeRelations', (x) =>
        (x.sourceSessionId === conversation.id && matches(x.sourceMessageId)) ||
        (x.targetSessionId === conversation.id && matches(x.targetMessageId)) ||
        (x.rootSourceSessionId === conversation.id && matches(x.rootSourceMessageId)),
      ['id', 'sourceSessionId', 'sourceMessageId', 'targetMessageId', 'rootSourceSessionId', 'rootSourceMessageId']],
      ['messageMerges', (x) => matches(x.messageId) ||
        (Array.isArray(x.sourceMessageIds) && x.sourceMessageIds.some(matches)), ['messageId']],
      ['reminders', (x) => matches(x.messageId), ['id']],
    ];
    for (const [key, refersToSkipped, sortKeys] of maps) {
      const picked = listed(conversation, key).filter((x) => !refersToSkipped(x));
      const retained = listed(previous, key).filter(refersToSkipped);
      if (retained.length > 0) {
        picked.push(...retained);
        picked.sort((a, b) => {
          for (const field of sortKeys) {
            const left = a[field];
            const right = b[field];
            if (left === right) continue;
            if (left == null) return -1;
            if (right == null) return 1;
            if (typeof left === 'number' && typeof right === 'number') return left - right;
            return String(left) < String(right) ? -1 : 1;
          }
          return 0;
        });
      }
      // 客户端省略默认空值 reminders；不能改变规范化摘要。
      if (key === 'reminders' && picked.length === 0) delete projection.reminders;
      else projection[key] = picked;
    }
    // 整理文档可能包含被跳过的正文，不能使用本次提交的文档覆盖云端版本。
    projection.document = previous?.document ?? null;
    return projection;
  }

  private validateMessage(message: SyncObject): void {
    this.assertKnownKeys(message, MESSAGE_KEYS, 'label.message');
    this.assertString(message.role, 'label.role', 32);
    this.assertString(message.rawContent, 'label.rawContent', MAX_MESSAGE_TEXT);
    this.assertString(message.currentContent, 'label.currentContent', MAX_MESSAGE_TEXT);
    if (!Number.isSafeInteger(message.contentVersion) || (message.contentVersion as number) < 0) {
      throw new ApiError(400, 'invalid_payload', 'message_content_version_invalid');
    }
    this.assertTime(message.createdAt, 'label.messageCreatedAt');
    this.assertTime(message.updatedAt, 'label.messageUpdatedAt');
    if (typeof message.isDeleted !== 'boolean') {
      throw new ApiError(400, 'invalid_payload', 'message_deleted_flag_invalid');
    }
    this.assertList(message.formatSegments, 'label.formatSegments');
    this.assertArray(message.attachments, 'label.attachments', MAX_ATTACHMENTS_PER_MESSAGE);
    for (const attachment of message.attachments as unknown[]) {
      this.validateAttachment(attachment);
    }
    if (message.linkCard !== undefined && message.linkCard !== null) {
      this.validateLinkCard(message.linkCard);
    }
  }

  private validateLinkCard(value: unknown): void {
    const card = this.asObject(value, 'label.linkCard');
    this.assertKnownKeys(card, LINK_CARD_KEYS, 'label.linkCard');
    this.assertString(card.url, 'label.linkUrl', 4_096);
    if (!(card.url as string).startsWith('http')) {
      throw new ApiError(400, 'invalid_payload', 'link_url_invalid');
    }
    this.assertString(card.title, 'label.linkTitle', MAX_TITLE_LENGTH);
    this.assertString(card.siteName, 'label.siteName', 1_000);
    if (card.description !== undefined) {
      this.assertString(card.description, 'label.linkDescription', 10_000);
    }
  }

  private validateAttachment(value: unknown): void {
    const attachment = this.asObject(value, 'label.attachment');
    this.assertKnownKeys(attachment, ATTACHMENT_KEYS, 'label.attachment');
    this.assertString(attachment.id, 'label.attachmentId', 128);
    this.assertString(attachment.kind, 'label.attachmentKind', 32);
    this.assertString(attachment.mimeType, 'label.attachmentMime', 128);
    if (!Number.isSafeInteger(attachment.durationMs) || (attachment.durationMs as number) < 0) {
      throw new ApiError(400, 'invalid_payload', 'attachment_duration_invalid');
    }
    this.assertTime(attachment.createdAt, 'label.attachmentCreatedAt');
    if (attachment.fileName !== undefined) {
      this.assertString(attachment.fileName, 'label.attachmentFileName', 255);
    }
    const content = this.asObject(attachment.content, 'label.attachmentContent');
    this.assertKnownKeys(content, ATTACHMENT_CONTENT_KEYS, 'label.attachmentContent');
    if (typeof content.sha256 !== 'string' || !DIGEST_PATTERN.test(content.sha256)) {
      throw new ApiError(400, 'invalid_payload', 'attachment_digest_invalid');
    }
    if (!Number.isSafeInteger(content.sizeBytes) || (content.sizeBytes as number) < 0) {
      throw new ApiError(400, 'invalid_payload', 'attachment_size_invalid');
    }
  }

  private asObject(value: unknown, field: MessageKey): Record<string, unknown> {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      throw new ApiError(400, 'invalid_payload', 'field_must_be_object', { field });
    }
    return value as Record<string, unknown>;
  }

  private assertKnownKeys(
    value: Record<string, unknown>,
    allowed: Set<string>,
    field: MessageKey,
  ): void {
    for (const key of Object.keys(value)) {
      if (!allowed.has(key)) {
        throw new UnknownSyncField(field);
      }
    }
  }

  private assertString(value: unknown, field: MessageKey, maxLength: number): void {
    if (typeof value !== 'string' || value.length > maxLength) {
      throw new ApiError(400, 'invalid_payload', 'field_invalid', { field });
    }
  }

  private assertTime(value: unknown, field: MessageKey): void {
    if (!Number.isSafeInteger(value) || (value as number) < 0 || (value as number) > MAX_TIME) {
      throw new ApiError(400, 'invalid_payload', 'field_invalid', { field });
    }
  }

  private assertArray(value: unknown, field: MessageKey, maxLength: number): void {
    if (!Array.isArray(value) || value.length > maxLength) {
      throw new ApiError(400, 'invalid_payload', 'field_invalid', { field });
    }
  }

  private assertList(value: unknown, field: MessageKey): void {
    this.assertArray(value, field, MAX_RECORD_LIST);
    for (const item of value as unknown[]) {
      this.asObject(item, field);
    }
  }
}
