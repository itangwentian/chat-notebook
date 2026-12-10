import crypto from 'node:crypto';
import type { AppConfig } from './config';
import type { Db } from './db';
import { ApiError } from './errors';
import { intlLocale, translate, type Language } from './i18n';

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

/** 公开访客页的渲染结果：ok 为正常内容，其余为不可访问原因。 */
export type PublicSharePage =
  | { kind: 'ok'; html: string }
  | { kind: 'stopped' }
  | { kind: 'expired' }
  | { kind: 'missing' };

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
        throw new ApiError(409, 'share_exists', 'share_exists');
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
      if (!row) throw new ApiError(404, 'not_found', 'share_not_created');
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
      if (!row) throw new ApiError(404, 'not_found', 'share_not_created');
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

  /** 公开访客页：区分正常内容、已停止/已失效与不存在，便于访客看到友好提示。 */
  renderPublicPage(token: string, language: Language = 'zh'): PublicSharePage {
    if (!TOKEN_PATTERN.test(token)) return { kind: 'missing' };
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
    if (!row) return { kind: 'missing' };
    // 账号停用与分享开关无关，保持资源不存在，避免误导访客。
    if (row.account_status !== 'active') return { kind: 'missing' };
    if (row.revoked === 1) return { kind: 'expired' };
    if (row.enabled !== 1) return { kind: 'stopped' };
    if (row.conversation_deleted !== 0 || row.payload === null) return { kind: 'missing' };

    let conversation: SyncObject;
    try {
      conversation = JSON.parse(row.payload) as SyncObject;
    } catch {
      return { kind: 'missing' };
    }
    return { kind: 'ok', html: renderSharePage(conversation, language) };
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
      throw new ApiError(400, 'invalid_payload', 'conversation_id_invalid');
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
  /** 消息级气泡格式；客户端以表情记录保存，emoji 即格式 ID。 */
  formatId: string | null;
  /** 引用预览文本；为空字符串表示被引用消息已删除。 */
  quote: string | null;
  /** 同步载荷中的链接卡片；历史记录或抓取失败时为 null。 */
  linkCard: LinkCardEntry | null;
  isDeleted: boolean;
  createdAt: number;
}

interface LinkCardEntry {
  url: string;
  title: string;
  siteName: string;
  description: string;
}

/** 与客户端预览一致的日期分组：英文短月名，中文/日文长日期。 */
export function formatShareDay(epochMillis: number, language: Language, timeZone?: string): string {
  return new Intl.DateTimeFormat(intlLocale(language), {
    year: 'numeric',
    month: language === 'en' ? 'short' : 'long',
    day: 'numeric',
    ...(timeZone ? { timeZone } : {}),
  }).format(new Date(epochMillis));
}

function renderSharePage(conversation: SyncObject, language: Language): string {
  const title = typeof conversation.title === 'string' ? conversation.title : translate(language, 'share_default_title');
  const formats = collectFormats(conversation.reactions);
  const quotes = collectQuotes(conversation.quotes);
  const messages = (Array.isArray(conversation.messages) ? conversation.messages : []) as unknown[];
  const quoteDeletedLabel = translate(language, 'share_quote_deleted');
  // 手动拖拽顺序优先；未出现在顺序中的消息按时间追加，与客户端展示规则一致。
  const orderIndex = new Map<string, number>();
  if (Array.isArray(conversation.messageOrder)) {
    for (const id of conversation.messageOrder) {
      if (typeof id === 'string' && !orderIndex.has(id)) orderIndex.set(id, orderIndex.size);
    }
  }
  const entries = messages
    .map((value) => pickMessage(value, formats, quotes))
    .filter((message): message is MessageEntry => message !== null && !message.isDeleted)
    .sort((a, b) => {
      const left = orderIndex.get(a.id);
      const right = orderIndex.get(b.id);
      if (left !== undefined && right !== undefined && left !== right) return left - right;
      if (left !== undefined && right === undefined) return -1;
      if (left === undefined && right !== undefined) return 1;
      return a.createdAt - b.createdAt || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
    });

  const rendered: Array<[number, string, string | null]> = [];
  for (const message of entries) {
    const html = renderMessageText(message);
    const cardHtml = renderLinkCard(message.linkCard);
    if (html === null && cardHtml === null && message.quote === null) continue;
    const quoteHtml =
      message.quote === null
        ? null
        : escapeHtml(message.quote.length > 0 ? message.quote : quoteDeletedLabel);
    rendered.push([message.createdAt, (html ?? '') + (cardHtml ?? ''), quoteHtml]);
  }
  // 日期分组与「HH:mm」全部交给浏览器按访问者本地时区计算，
  // 保证与客户端预览（设备时区）对同一同步版本展示一致。
  const payload = JSON.stringify(rendered).replace(/</g, '\\u003c');

  return `<!doctype html>
<html lang="${intlLocale(language)}">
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
  .quote { margin: 0 0 6px; padding: 6px 8px; border-left: 3px solid #d8d8d4; border-radius: 4px; background: #f5f5f2; color: #666; font-size: 13px; line-height: 1.45; white-space: pre-wrap; overflow-wrap: break-word; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
  .quote:empty { display: none; }
  .text { white-space: pre-wrap; overflow-wrap: break-word; }
  .text a, .link-url { color: #2f6fdb; }
  .text a.link-card { color: inherit; }
  .link-card { display: block; margin-top: 8px; padding: 10px 12px; border: 1px solid #e4e4e0; border-radius: 10px; background: #fbfbf9; color: inherit; text-decoration: none; }
  .link-card:hover { background: #f3f3ef; }
  .link-title { display: block; font-weight: 600; overflow-wrap: break-word; }
  .link-desc { display: -webkit-box; margin-top: 4px; color: #666; font-size: 14px; line-height: 1.5; overflow: hidden; -webkit-line-clamp: 3; -webkit-box-orient: vertical; }
  .link-site { display: block; margin-top: 6px; color: #999; font-size: 12px; }
  .link-url { display: block; margin-top: 2px; font-size: 12px; overflow-wrap: break-word; }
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
  // 拖动排序只在同一天内生效：按访问者本地日期稳定分组，保留组内手动顺序。
  data.sort(function (a, b) {
    var da = new Date(a[0]), db = new Date(b[0]);
    return (da.getFullYear() - db.getFullYear()) ||
      (da.getMonth() - db.getMonth()) ||
      (da.getDate() - db.getDate());
  });
  function two(n) { return n < 10 ? '0' + n : '' + n; }
  function hhmm(ts) { var d = new Date(ts); return two(d.getHours()) + ':' + two(d.getMinutes()); }
  function day(ts) {
    return new Intl.DateTimeFormat(${JSON.stringify(intlLocale(language))}, {
      year: 'numeric',
      month: ${JSON.stringify(language === 'en' ? 'short' : 'long')},
      day: 'numeric'
    }).format(new Date(ts));
  }
  var root = document.getElementById('notes');
  var html = '';
  var currentDay = '';
  data.forEach(function (message) {
    var label = day(message[0]);
    if (label !== currentDay) {
      currentDay = label;
      html += '<div class="day"></div>';
    }
    html += '<div class="msg"><div class="time"></div><div class="quote"></div><div class="text"></div></div>';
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
    msgNodes[i].querySelector('.quote').innerHTML = message[2] || '';
    msgNodes[i].querySelector('.text').innerHTML = message[1];
  });
})();
</script>
</body>
</html>`;
}

/** 不可访问时的友好提示页；停止分享与链接失效使用不同文案。 */
export function renderUnavailableSharePage(kind: 'stopped' | 'expired', language: Language = 'zh'): string {
  const title = translate(language, kind === 'stopped' ? 'share_stopped_title' : 'share_expired_title');
  const message = translate(language, kind === 'stopped' ? 'share_stopped_message' : 'share_expired_message');
  const hint = translate(language, kind === 'stopped' ? 'share_stopped_hint' : 'share_expired_hint');
  return `<!doctype html>
<html lang="${intlLocale(language)}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(title)}</title>
<style>
  body { margin: 0; background: #f6f6f4; color: #222; font: 16px/1.6 -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif; }
  .page { min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 24px; }
  .card { background: #fff; border-radius: 14px; padding: 32px 24px; max-width: 360px; text-align: center; box-shadow: 0 2px 8px rgba(0,0,0,.06); }
  .icon { width: 48px; height: 48px; margin: 0 auto 16px; border-radius: 50%; background: #f1f1ef; color: #999; font-size: 24px; line-height: 48px; }
  h1 { font-size: 18px; margin: 0 0 8px; }
  p { margin: 0; color: #777; font-size: 14px; }
</style>
</head>
<body>
<div class="page">
  <div class="card">
    <div class="icon">!</div>
    <h1>${message}</h1>
    <p>${hint}</p>
  </div>
</div>
</body>
</html>`;
}

/** 从表情记录中提取每条消息的气泡格式；同一消息只采用首个有效格式。 */
function collectFormats(reactions: unknown): Map<string, string> {
  const formats = new Map<string, string>();
  if (!Array.isArray(reactions)) return formats;
  for (const value of reactions) {
    if (typeof value !== 'object' || value === null) continue;
    const reaction = value as Record<string, unknown>;
    if (typeof reaction.messageId !== 'string' || typeof reaction.emoji !== 'string') continue;
    if (formats.has(reaction.messageId)) continue;
    if (parseFormat(reaction.emoji) === null) continue;
    formats.set(reaction.messageId, reaction.emoji);
  }
  return formats;
}

/** 从引用记录中提取每条消息的引用预览；同一消息只采用首个有效引用。 */
function collectQuotes(quotes: unknown): Map<string, string> {
  const previews = new Map<string, string>();
  if (!Array.isArray(quotes)) return previews;
  for (const value of quotes) {
    if (typeof value !== 'object' || value === null) continue;
    const quote = value as Record<string, unknown>;
    if (typeof quote.messageId !== 'string' || typeof quote.preview !== 'string') continue;
    if (previews.has(quote.messageId)) continue;
    previews.set(quote.messageId, quote.preview);
  }
  return previews;
}

function pickMessage(
  value: unknown,
  formats: Map<string, string>,
  quotes: Map<string, string>,
): MessageEntry | null {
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
    formatId: formats.get(raw.id) ?? null,
    quote: quotes.get(raw.id) ?? null,
    linkCard: pickLinkCard(raw.linkCard),
    isDeleted: raw.isDeleted as boolean,
    createdAt: raw.createdAt as number,
  };
}

/** 解析同步载荷里的链接卡片；链接必须是 http/https，否则整张卡片不展示。 */
function pickLinkCard(value: unknown): LinkCardEntry | null {
  if (typeof value !== 'object' || value === null) return null;
  const raw = value as Record<string, unknown>;
  if (typeof raw.url !== 'string' || !isHttpUrl(raw.url)) return null;
  if (typeof raw.title !== 'string' || raw.title.trim().length === 0) return null;
  return {
    url: raw.url,
    title: truncateText(raw.title, 120),
    siteName: typeof raw.siteName === 'string' ? truncateText(raw.siteName, 60) : '',
    description: typeof raw.description === 'string' ? truncateText(raw.description, 160) : '',
  };
}

function truncateText(text: string, limit: number): string {
  return text.slice(0, limit).trimEnd();
}

function isHttpUrl(value: string): boolean {
  try {
    const parsed = new URL(value);
    return parsed.protocol === 'http:' || parsed.protocol === 'https:';
  } catch {
    return false;
  }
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
  // 正文与卡片链接完全相同时只显示卡片，避免重复一行链接原文。
  if (message.linkCard !== null && message.currentContent.trim() === message.linkCard.url) return null;
  if (message.formatSegments.length > 0) {
    const parts = message.formatSegments.map((segment) => applyFormat(renderPlainText(segment.text), parseFormat(segment.formatId)));
    if (parts.every((part) => part === '')) return null;
    return parts.join('<br>');
  }
  if (message.currentContent.length === 0) return null;
  return applyFormat(renderPlainText(message.currentContent), parseFormat(message.formatId));
}

/** 站点名与链接域名相同时返回空，避免同一个网址在卡片里出现两次。 */
function siteLabel(card: LinkCardEntry): string {
  const site = card.siteName.trim();
  if (site.length === 0) return '';
  try {
    return site.toLowerCase() === new URL(card.url).hostname.toLowerCase() ? '' : site;
  } catch {
    return site;
  }
}

/** 链接卡片：整块可点击，展示标题、简介、站点与链接地址。 */
function renderLinkCard(card: LinkCardEntry | null): string | null {
  if (card === null) return null;
  const site = siteLabel(card);
  const description = card.description.trim();
  const siteHtml = site.length > 0 ? `<span class="link-site">${escapeHtml(site)}</span>` : '';
  const descriptionHtml =
    description.length > 0 ? `<span class="link-desc">${escapeHtml(description)}</span>` : '';
  return (
    `<a class="link-card" href="${escapeHtml(card.url)}" target="_blank" rel="noopener noreferrer">` +
    `<span class="link-title">${escapeHtml(card.title)}</span>` +
    descriptionHtml +
    siteHtml +
    `<span class="link-url">${escapeHtml(card.url)}</span>` +
    `</a>`
  );
}

/** 把纯文本中的 http/https 链接渲染为可点击外链，其余内容保持转义。 */
function renderPlainText(text: string): string {
  let result = '';
  let lastIndex = 0;
  for (const match of text.matchAll(INLINE_URL)) {
    const index = match.index ?? 0;
    const raw = match[0];
    const url = raw.replace(URL_TRAILING, '');
    result += escapeHtml(text.slice(lastIndex, index));
    if (isHttpUrl(url)) {
      result += `<a href="${escapeHtml(url)}" target="_blank" rel="noopener noreferrer">${escapeHtml(url)}</a>`;
      result += escapeHtml(raw.slice(url.length));
    } else {
      result += escapeHtml(raw);
    }
    lastIndex = index + raw.length;
  }
  result += escapeHtml(text.slice(lastIndex));
  return result;
}

function applyFormat(
  html: string,
  format: { bold: boolean; italic: boolean; strike: boolean; color: string | null } | null,
): string {
  if (!format) return html;
  let styled = html;
  if (format.bold) styled = `<strong>${styled}</strong>`;
  if (format.italic) styled = `<em>${styled}</em>`;
  if (format.strike) styled = `<s>${styled}</s>`;
  if (format.color) styled = `<span style="color:${format.color}">${styled}</span>`;
  return styled;
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

const INLINE_URL = /https?:\/\/[^\s<>"']+/gi;
/** 与应用一致：链接末尾的空白、句读标点与中文标点不计入地址。 */
const URL_TRAILING = /[\s。，；：！？、）》】」』,.;:!?'"\u4e00-\u9fff]+$/;
