# Design

## Context

服务端以 Fastify + better-sqlite3 保存每个账户的会话投影（`conversations` 表：payload 为规范化 JSON，deleted=1 为墓碑），已有严格鉴权与用量配额。客户端已有云端同步（`CloudSyncManager`/`CloudSyncScheduler` 持有 `CloudIdentityStore` 与 `CloudApi`，令牌可刷新）、会话长按菜单（重命名/删除/导出）、整理结果页（标题 + 滚动正文 + 底部导出按钮）与气泡格式渲染（`MessageFormatSegment` + `BubbleFormat`：bold/italic/strikethrough 与红黄绿颜色）。

公开分享页必须免登录、只读，而现有 `/v1/sync/*` 全部要求 Bearer 令牌，因此需要独立的公开端点与新的存储表。动机与需求见 proposal.md 与 specs。

## Goals / Non-Goals

**Goals:**

- 服务端保存分享链接（token、开关、永久撤销标记）并渲染只读 HTML 访客页。
- 客户端分享预览页与访客页使用同一套「网页文字渲染规则」，保证两侧一致。
- 删除对话/账户即永久撤销链接，不依赖客户端行为。

**Non-Goals:**

- 不提供密码、有效期、访问统计或按人撤销等高级分享能力。
- 不改变同步协议与载荷格式；访客页直接读取 `conversations.payload` 的规范化 JSON，不上传新数据。
- 不处理整理文档（`document`）里的历史文本：访客页只渲染消息气泡。

## Decisions

### 1. 服务端存储：新增 `share_links` 表（迁移 v4）

```sql
CREATE TABLE share_links (
  token       TEXT PRIMARY KEY,          -- 32 字节随机数 base64url
  account_id  TEXT NOT NULL,
  session_id  TEXT NOT NULL,
  enabled     INTEGER NOT NULL DEFAULT 0,
  revoked     INTEGER NOT NULL DEFAULT 0, -- 永久失效（换链或删除会话）
  created_at  INTEGER NOT NULL,
  updated_at  INTEGER NOT NULL,
  FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
);
CREATE INDEX idx_share_links_session ON share_links(account_id, session_id);
```

每个会话同一时刻至多一条「现行」链接（`revoked=0`）；重新生成时把旧行 `revoked=1` 并插入新行，`enabled` 沿用旧行开关值。`enabled=0` 且 `revoked=0` 表示「已停止」。账户删除靠外键级联清除；会话删除在 `deleteNote` 事务内执行 `UPDATE share_links SET revoked=1, enabled=0 WHERE account_id=? AND session_id=?`，保证「永久」且与墓碑写入原子。

替代方案：单行覆盖 token（无法保留旧链接失效状态）；或把分享状态写进 `conversations` 行（污染同步载荷、跨端传播复杂）。均不采用。

### 2. 服务端 API 形态

鉴权端点（复用 `requireAuth` 与写入限流）：

- `GET /v1/share/:sessionId` → `{ token, url, enabled, sessionSynced }`；`token`/`url` 为 null 表示从未分享，`sessionSynced` 仅表示服务端当前存在该会话的同步投影，不构成任何操作门槛。
- `POST /v1/share/:sessionId` → 创建首个链接；不要求该会话已有同步版本，访客页在首次同步成功后自动可访问。
- `POST /v1/share/:sessionId/enable` body `{enabled: boolean}` → 停止/重新开启现行链接；无现行链接返回 404。
- `POST /v1/share/:sessionId/regenerate` → 换链；不要求已有同步版本。
- `GET /v1/shares` → 当前账户所有未撤销链接的 `{ sessionId, enabled }` 列表，供客户端会话列表批量标记已分享对话。

响应中的 `url` 由服务端拼接：配置了 `PUBLIC_BASE_URL` 时用 `${PUBLIC_BASE_URL}/share/${token}`，否则用请求的 origin。客户端直接展示服务端返回的 URL，不自行拼接，避免公开地址与 API 地址不一致。

公开端点：`GET /share/:token` 返回 `text/html`。仅当 token 存在、`revoked=0`、`enabled=1`、账户 `status='active'`、对应会话 `deleted=0` 且 payload 非空时渲染页面，其余一律 404（不区分原因，避免探测）。公开读取按来源 IP 用滑动窗口限流（新增 `RATE_SHARE_READ_IP_MINUTE` 配置，默认 120）。

### 3. 访客页渲染规则（网页文字规则）

服务端从 `conversations.payload` 取 `messages`，过滤 `isDeleted !== true`，按 `createdAt`、`id` 升序；按本地日期分组（标题「yyyy年M月d日」），每条消息显示「HH:mm」时间与正文。正文规则：

- `formatSegments` 非空时逐段渲染，段间换行；每段按 `formatId` 应用 bold（`<strong>`）、italic（`<em>`）、strikethrough（`<s>`）与颜色（red `#C62828`、yellow `#B26A00`、green `#2E7D32`）。
- `formatSegments` 为空时渲染 `currentContent` 纯文本，保留换行。
- 所有文本 HTML 转义；不渲染附件、`linkCard`、引用预览与已删除消息。

时间用各端本地时区：访客页内嵌纪元毫秒，由浏览器 JS 以访问者本地时区格式化；客户端预览用设备时区格式化，保证「预览和访客页对同一同步版本一致」在同城/同设备验证场景下成立。

### 4. 客户端状态机与数据源

`ChatViewModel` 增加分享状态：`shareSessionId`、`shareMessages`（预览用消息）、`shareState`（`NeverShared / Shared(url) / Stopped(url)`）、`shareBusy` 与两个确认框标志（停止、重新生成）。

- 打开预览页：立即用本地记录渲染（过滤已删除消息，应用网页文字规则），不发起任何网络请求；随后仅在已登录时后台查询 `GET /v1/share/:sessionId` 刷新状态。未登录或查询失败 → 保持本地预览并标注「尚未发布」。
- 状态为 `Shared`/`Stopped` 时，通过 `CloudApi.peer(token).note(sessionId)` 拉取服务端投影并解码为消息，替换预览内容（访客可见版本）；拉取失败时回退本地内容并在页面标注，不改变分享状态。
- 所有操作成功后用服务端响应覆盖 `shareState`；失败时保留原状态并提示错误（`notice`），绝不本地猜测成功。

客户端接口：`ChatRepository` 新增 `shareStatus/createShareLink/setShareEnabled/regenerateShareLink/fetchSyncedMessages(sessionId)`；`CloudApi` 新增对应方法（`HttpCloudApi` 实现，测试用内存实现）。复制链接用系统剪贴板，提示「已复制分享链接」。

### 5. UI 结构

会话菜单在「删除」与「导出」之间插入「分享」（testTag `share_session_<id>`）。新建 `SessionShareScreen` 组合：顶栏（标题 + 返回）、状态说明区（尚未发布/分享中/已停止 + 链接）、日期分组消息列表（复用气泡渲染的 `buildSegmentsText`，将其提升为 internal 共享函数）、底部操作区按状态显示按钮。确认对话框：停止分享提示「重新开启后，之前持有当前链接的人可以再次访问」；重新生成提示「旧链接将永久失效且无法恢复」。

## Risks / Trade-offs

- 公开页面 HTML 注入 → 所有文本经 HTML 转义后才输出；格式只映射到固定的有限标签与颜色。
- 公开端点被刷 → 按 IP 限流 + 无令牌页面不返回任何内容差异。
- 删除会话与撤销链接的非原子性 → 撤销放在 `deleteNote` 同一事务内；墓碑 GC 后 share 行仍存在但页面自然 404，无安全问题。
- 客户端「以已同步版本为准」依赖拉取服务端投影 → 拉取失败时回退本地并明确标注，避免误展示未同步内容。
- 旧服务端未部署新端点时客户端分享功能不可用 → 客户端对 404/5xx 统一走「失败保留原状态」路径，不影响其他功能。
