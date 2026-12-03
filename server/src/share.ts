import crypto from 'node:crypto';
import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';

const SESSION_ID_PATTERN = /^[A-Za-z0-9._:-]{1,128}$/;
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{16,128}$/;

/** 与客户端 BubbleFormat 一致的颜色映射。 */
const COLOR_STYLES: Record<string, string> = {
  red: '#C62828',
  yellow: '#B26A00',
  green: '#2E7D32',
};

interface ShareRow {
  token: string;
  account_id: string;
  session_id: string;
  enabled: number;
  revoked: number;
  created_at: number;
  updated_at: number;
}

interface ConversationRow {
  session_id: string;
  deleted: number;
  payload: string | null;
}

export interface ShareStatus {
  token: string | null;
  url: string | null;
  enabled: boolean;
  sessionSynced: boolean;
}

/** 账户下的现行分享项，用于客户端在对话列表标记已分享会话。 */
export interface ShareSummary {
  sessionId: string;
  enabled: boolean;
}

interface SyncObject {
  [key: string]: unknown;
}

export class ShareService {
  private readonly db: Db;
  private readonly config: AppConfig;
  private readonly clock: () => number;

  constructor(options: { db: Db; config: AppConfig; clock?: () => number }) {
    this.db = options.db;
    this.config = options.config;
    this.clock = options.clock ?? (() => Date.now());
  }

  status(accountId: string, sessionId: string, baseUrl: string): ShareStatus {
    this.assertSessionId(sessionId);
    const row = this.currentRow(accountId, sessionId);
    return {
      token: row?.token ?? null,
      url: row ? this.linkUrl(row.token, baseUrl) : null,
      enabled: row?.enabled === 1,
      sessionSynced: this.sessionSynced(accountId, sessionId),
    };
  }

  /** 当前账户全部未撤销的分享；换链后旧记录已撤销，不会重复出现。 */
  list(accountId: string): ShareSummary[] {
    const rows = this.db
      .prepare(
        'SELECT session_id, enabled FROM share_links WHERE account_id = ? AND revoked = 0 ORDER BY created_at DESC',
      )
      .all(accountId) as Array<{ session_id: string; enabled: number }>;
    return rows.map((row) => ({ sessionId: row.session_id, enabled: row.enabled === 1 }));
  }

  create(accountId: string, sessionId: string, baseUrl: string): ShareStatus {
    this.assertSessionId(sessionId);
    const now = this.clock();
    const result = this.db.transaction(() => {
      if (this.currentRow(accountId, sessionId)) {
        throw new ApiError(409, 'share_exists', '该对话已有分享链接');
      }
      const token = newToken();
      this.db
        .prepare(
          `INSERT INTO share_links (token, account_id, session_id, enabled, revoked, created_at, updated_at)
           VALUES (?, ?, ?, 1, 0, ?, ?)`,
        )
        .run(token, accountId, sessionId, now, now);
      return token;
    })();
    return {
      token: result,
      url: this.linkUrl(result, baseUrl),
      enabled: true,
      sessionSynced: this.sessionSynced(accountId, sessionId),
    };
  }

  setEnabled(accountId: string, sessionId: string, enabled: boolean, baseUrl: string): ShareStatus {
    this.assertSessionId(sessionId);
    const now = this.clock();
    this.db.transaction(() => {
      const row = this.currentRow(accountId, sessionId);
      if (!row) throw new ApiError(404, 'not_found', '该对话尚未分享');
      this.db
        .prepare('UPDATE share_links SET enabled = ?, updated_at = ? WHERE token = ?')
        .run(enabled ? 1 : 0, now, row.token);
    })();
    return this.status(accountId, sessionId, baseUrl);
  }

  regenerate(accountId: string, sessionId: string, baseUrl: string): ShareStatus {
    this.assertSessionId(sessionId);
    const now = this.clock();
    const token = this.db.transaction(() => {
      const row = this.currentRow(accountId, sessionId);
      if (!row) throw new ApiError(404, 'not_found', '该对话尚未分享');
      const next = newToken();
      this.db
        .prepare('UPDATE share_links SET revoked = 1, enabled = 0, updated_at = ? WHERE token = ?')
        .run(now, row.token);
      this.db
        .prepare(
          `INSERT INTO share_links (token, account_id, session_id, enabled, revoked, created_at, updated_at)
           VALUES (?, ?, ?, ?, 0, ?, ?)`,
        )
        .run(next, accountId, sessionId, row.enabled, now, now);
      return next;
    })();
    return this.status(accountId, sessionId, baseUrl);
  }

  /** 会话删除时在同一事务内调用：现行链接永久失效，之后不得复活。 */
  revokeForSession(accountId: string, sessionId: string, now = this.clock()): void {
    this.db
      .prepare(
        'UPDATE share_links SET revoked = 1, enabled = 0, updated_at = ? WHERE account_id = ? AND session_id = ? AND revoked = 0',
      )
      .run(now, accountId, sessionId);
  }

  /** 公开访客页：不可访问时返回 null，不区分原因。 */
  renderPublicPage(token: string): string | null {
    if (!TOKEN_PATTERN.test(token)) return null;
    const row = this.db
      .prepare(
        `SELECT sl.token, sl.account_id, sl.session_id, sl.enabled, sl.revoked, sl.created_at, sl.updated_at,
                a.status AS account_status, c.deleted AS conversation_deleted, c.payload AS payload
           FROM share_links sl
           JOIN accounts a ON a.id = sl.account_id
           LEFT JOIN conversations c ON c.account_id = sl.account_id AND c.session_id = sl.session_id
          WHERE sl.token = ?`,
      )
      .get(token) as
      | (ShareRow & { account_status: string; conversation_deleted: number | null; payload: string | null })
      | undefined;
    if (!row) return null;
    if (row.revoked === 1 || row.enabled !== 1 || row.account_status !== 'active') return null;
    if (row.conversation_deleted !== 0 || row.payload === null) return null;

    let conversation: SyncObject;
    try {
      conversation = JSON.parse(row.payload) as SyncObject;
    } catch {
      return null;
    }
    return renderSharePage(conversation);
  }

  private currentRow(accountId: string, sessionId: string): ShareRow | undefined {
    return this.db
      .prepare(
        'SELECT * FROM share_links WHERE account_id = ? AND session_id = ? AND revoked = 0 ORDER BY created_at DESC LIMIT 1',
      )
      .get(accountId, sessionId) as ShareRow | undefined;
  }

  private sessionSynced(accountId: string, sessionId: string): boolean {
    const row = this.db
      .prepare(
        'SELECT session_id, deleted, payload FROM conversations WHERE account_id = ? AND session_id = ?',
      )
      .get(accountId, sessionId) as ConversationRow | undefined;
    return row !== undefined && row.deleted === 0 && row.payload !== null;
  }

  private linkUrl(token: string, baseUrl: string): string {
    return `${baseUrl.replace(/\/+$/, '')}/share/${token}`;
  }

  private assertSessionId(sessionId: string): void {
    if (!SESSION_ID_PATTERN.test(sessionId)) {
      throw new ApiError(400, 'invalid_payload', '会话 ID 格式不正确');
    }
  }
}

function newToken(): string {
  return crypto.randomBytes(32).toString('base64url');
}

// ---------------------------------------------------------------- 页面渲染

interface MessageEntry {
  id: string;
  currentContent: string;
  formatSegments: Array<{ text: string; formatId: string | null }>;
  isDeleted: boolean;
  createdAt: number;
}

function renderSharePage(conversation: SyncObject): string {
  const title = typeof conversation.title === 'string' ? conversation.title : '分享笔记';
  const messages = (Array.isArray(conversation.messages) ? conversation.messages : []) as unknown[];
  const entries = messages
    .map((value) => pickMessage(value))
    .filter((message): message is MessageEntry => message !== null && !message.isDeleted)
    .sort((a, b) => a.createdAt - b.createdAt || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));

  const rendered: Array<[number, string]> = [];
  for (const message of entries) {
    const html = renderMessageText(message);
    if (html === null) continue;
    rendered.push([message.createdAt, html]);
  }
  // 日期分组与「HH:mm」全部交给浏览器按访问者本地时区计算，
  // 保证与客户端预览（设备时区）对同一同步版本展示一致。
  const payload = JSON.stringify(rendered).replace(/</g, '\\u003c');

  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(title)}</title>
<style>
  body { margin: 0; background: #f6f6f4; color: #222; font: 16px/1.6 -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif; }
  .page { max-width: 640px; margin: 0 auto; padding: 24px 16px 48px; }
  h1 { font-size: 22px; margin: 0 0 16px; }
  .day { margin: 20px 0 8px; color: #777; font-size: 13px; }
  .msg { background: #fff; border-radius: 10px; padding: 10px 12px; margin: 8px 0; box-shadow: 0 1px 2px rgba(0,0,0,.05); }
  .time { color: #999; font-size: 12px; margin-bottom: 2px; }
  .text { white-space: pre-wrap; overflow-wrap: break-word; }
</style>
</head>
<body>
<div class="page">
  <h1>${escapeHtml(title)}</h1>
  <div id="notes"></div>
</div>
<script>
(function () {
  var data = ${payload};
  function two(n) { return n < 10 ? '0' + n : '' + n; }
  function hhmm(ts) { var d = new Date(ts); return two(d.getHours()) + ':' + two(d.getMinutes()); }
  function day(ts) { var d = new Date(ts); return d.getFullYear() + '年' + (d.getMonth() + 1) + '月' + d.getDate() + '日'; }
  var root = document.getElementById('notes');
  var html = '';
  var currentDay = '';
  data.forEach(function (message) {
    var label = day(message[0]);
    if (label !== currentDay) {
      currentDay = label;
      html += '<div class="day"></div>';
    }
    html += '<div class="msg"><div class="time"></div><div class="text"></div></div>';
  });
  root.innerHTML = html;
  var dayNodes = root.querySelectorAll('.day');
  var msgNodes = root.querySelectorAll('.msg');
  var dayIndex = 0;
  var label = '';
  data.forEach(function (message, i) {
    var next = day(message[0]);
    if (next !== label) {
      label = next;
      dayNodes[dayIndex++].textContent = label;
    }
    msgNodes[i].querySelector('.time').textContent = hhmm(message[0]);
    msgNodes[i].querySelector('.text').innerHTML = message[1];
  });
})();
</script>
</body>
</html>`;
}

function pickMessage(value: unknown): MessageEntry | null {
  if (typeof value !== 'object' || value === null) return null;
  const raw = value as Record<string, unknown>;
  if (typeof raw.id !== 'string') return null;
  if (typeof raw.currentContent !== 'string') return null;
  if (raw.isDeleted !== false && raw.isDeleted !== true) return null;
  if (!Number.isSafeInteger(raw.createdAt)) return null;
  const segments = Array.isArray(raw.formatSegments)
    ? raw.formatSegments
        .map((segment): { text: string; formatId: string | null } | null => {
          if (typeof segment !== 'object' || segment === null) return null;
          const item = segment as Record<string, unknown>;
          if (typeof item.text !== 'string') return null;
          return {
            text: item.text,
            formatId: typeof item.formatId === 'string' && item.formatId.length > 0 ? item.formatId : null,
          };
        })
        .filter((segment): segment is { text: string; formatId: string | null } => segment !== null)
    : [];
  return {
    id: raw.id,
    currentContent: raw.currentContent,
    formatSegments: segments,
    isDeleted: raw.isDeleted as boolean,
    createdAt: raw.createdAt as number,
  };
}

/** 与客户端一致的格式解析：任意未知片段或重复片段都视为无效，按纯文本渲染。 */
function parseFormat(formatId: string | null): { bold: boolean; italic: boolean; strike: boolean; color: string | null } | null {
  if (!formatId) return null;
  const styles = new Set<string>();
  let color: string | null = null;
  for (const part of formatId.split('+')) {
    if (part === 'bold' || part === 'italic' || part === 'strikethrough') {
      if (styles.has(part)) return null;
      styles.add(part);
    } else if (COLOR_STYLES[part]) {
      if (color !== null) return null;
      color = COLOR_STYLES[part];
    } else {
      return null;
    }
  }
  if (styles.size === 0 && color === null) return null;
  return {
    bold: styles.has('bold'),
    italic: styles.has('italic'),
    strike: styles.has('strikethrough'),
    color,
  };
}

/** 单条消息正文的 HTML；返回 null 表示没有可展示的文字。 */
function renderMessageText(message: MessageEntry): string | null {
  if (message.formatSegments.length > 0) {
    const parts = message.formatSegments.map((segment) => {
      const text = escapeHtml(segment.text);
      const format = parseFormat(segment.formatId);
      let html = text;
      if (format?.bold) html = `<strong>${html}</strong>`;
      if (format?.italic) html = `<em>${html}</em>`;
      if (format?.strike) html = `<s>${html}</s>`;
      if (format?.color) html = `<span style="color:${format.color}">${html}</span>`;
      return html;
    });
    if (parts.every((part) => part === '')) return null;
    return parts.join('<br>');
  }
  if (message.currentContent.length === 0) return null;
  return escapeHtml(message.currentContent);
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}
