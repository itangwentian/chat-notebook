# Proposal

## Why

聊天记录只能按发送时间浏览，用户无法把一条记录挪到更符合阅读或整理习惯的位置。对本地优先的笔记应用来说，现有的「编辑内容」能力还缺少「调整位置」这一整理维度，长对话中的关键记录容易被时间顺序淹没。

## What Changes

- 聊天气泡支持左滑露出「拖拽排序」按钮；按住按钮可直接上下拖动气泡，松手后气泡落到新位置并自动收起按钮，恢复普通界面。
- 拖动排序只改变消息的展示位置，不修改消息时间戳；气泡时间、提醒与「今天/昨天」日期均保持原值。拖动排序仅允许在同一天的消息之间进行，消息不能跨日期移动。
- 排序结果写入会话记录并持久化：对话内展示、转发与合并选择、本地导出（Markdown/PDF/PNG）、公开分享预览与访客页、云端同步与局域网同步都遵循同一顺序。
- 手动顺序以会话级 `messageOrder`（消息 ID 列表）保存；未出现在列表中的消息（例如之后新发送的消息）在其所属日期内追加并按时间排序。
- 会话文件、Room 索引与同步载荷新增可选 `messageOrder` 字段；旧记录、旧客户端与未设置顺序的会话继续按 `createdAt`、`id` 升序展示。
- 对话与公开分享页始终按本地日期分组展示，日期标题每天只出现一次；手动顺序只决定同一天内消息的相对位置，跨日期的历史顺序会被规整为按天分组。
- 云端同步把 `messageOrder` 作为会话字段传输；两端顺序冲突时采用会话 `updatedAt` 较新一端的顺序，未包含的新消息在其日期内按时间追加。

## Capabilities

### New Capabilities

- `message-manual-ordering`: 聊天气泡的拖拽排序入口、同一天内的拖动与落位规则、消息顺序持久化，以及转发、导出、公开分享与同步对同一顺序的遵循。

### Modified Capabilities

- `session-file-storage`: 会话记录新增可选的 `messageOrder` 字段，旧文件与旧代数继续可读，保存时持久化手动顺序。
- `session-document-organization`: 整理与导出按本地日期分组，同一天内按手动顺序生成内容，无手动顺序时保持时间顺序。
- `web-share-links`: 公开分享预览与访客页按本地日期分组，同一天内按手动顺序渲染，日期标题每天只出现一次。
- `cloud-note-sync`: 同步载荷携带 `messageOrder`，合并时选择较新的会话顺序，未列出的新消息在其日期内按时间追加。
- `lan-note-sync`: 局域网交换的会话数据携带同一 `messageOrder`，对端按相同顺序展示并保持按天分组。

## Impact

- Android：`ChatScreen.kt` 消息列表与气泡手势、`ChatViewModel.kt` 顺序计算与排序动作、`ChatSessionService` / `ChatRepository` 顺序持久化、`Snapshot.kt` 会话模型、`RecordDatabase.kt` 会话表与迁移、`LocalSessionDocumentComposer.kt` / `SessionDocumentService.kt` 导出排序、同步相关 `SyncRecords.kt` / `SyncConflicts.kt` / `CloudSyncManager.kt`。
- 服务端：`server/src/sync.ts` 会话字段白名单与校验、`server/src/share.ts` 访客页排序；`server/test/` 同步与分享测试、`server/test/fixtures/contract-vectors.json` 契约样例。
- 兼容性：`messageOrder` 为空或缺省时行为与当前版本完全一致；旧客户端忽略该字段。服务端需部署后公开分享页才按手动顺序渲染。
- 不改变消息内容、时间戳、提醒、引用与合并关系；不做撤销/重做，也不支持对同一消息的多人同时拖动进行逐条合并。