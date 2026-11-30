# Proposal

## Why

当前应用只能把消息分享出去，无法接收其他应用分享过来的文字与图片：用户在微信、浏览器、相册里看到想留存的内容时，要手动复制再切换应用粘贴。补上接收分享的入口，并让纯链接以卡片气泡呈现，可以让「随手记」的路径缩短为一次系统分享。

## What Changes

- 注册系统分享接收入口，支持 `ACTION_SEND`（`text/plain`、`image/*`）与 `ACTION_SEND_MULTIPLE`（`image/*`），冷启动与已运行时均能接收。
- 分享内容落地到当前打开的对话并直接发送；没有可用对话时先新建一个对话再发送。
- 文字按原文作为一条用户消息发送；分享内容仅为一个 http/https 链接时，生成链接卡片消息而不是纯文字气泡。
- 链接卡片联网获取页面标题、简介与站点名，简介缺失时回退首段正文，抓取失败或超时回退为「域名 + 完整链接」，卡片点击用系统浏览器打开。
- 链接卡片作为聊天气泡支持与其他气泡一致的长按菜单：引用、转发、复制（复制链接）、删除、多选；卡片参与滚动定位与转发，不参与文字编辑。
- 图片分享复用既有附件导入流程，复制到所选记录目录的 `attachments/`，单条消息最多 9 张，超限与读取失败给出中文提示且不产生残缺消息。
- 链接卡片随消息持久化：快照增加可选字段，Room 增加列并提供 v9→v10 显式迁移，局域网同步载荷携带该字段，旧记录读取后视为无卡片。
- 标题抓取只针对用户主动分享的链接，使用短超时，不附带任何用户数据。

## Capabilities

### New Capabilities

- `shared-content-intake`: 接收第三方应用分享的文字、图片与链接，落入当前对话并直接发送，处理无目录、超限、读取失败与冷热启动等边界。
- `link-card-messages`: 纯链接消息以链接卡片气泡展示，包含标题抓取与回退、点击打开、长按菜单一致性、转发与持久化。

### Modified Capabilities

（无：现有 capability 的行为要求不变，图片导入与气泡附件展示沿用 `message-attachments`。）

## Impact

- `AndroidManifest.xml`：新增分享接收 intent-filter 与 `queries` 之外的共享 MIME 声明。
- `MainActivity.kt`：解析分享 Intent（含 `onNewIntent`），把内容交给 ViewModel。
- `ChatViewModel.kt`：新增接收分享的入口，复用草稿、附件导入与发送流程。
- `ChatRepository.kt` / `RecordRepository.kt`：发送链接卡片消息、写入与读取 `linkCard` 字段。
- `Snapshot.kt`：`MessageRecord` 新增可选 `linkCard`，保持 `schemaVersion = 1` 向后兼容。
- `RecordDatabase.kt`：`messages` 表新增列，数据库升到 v10 并新增 `MIGRATION_9_10`。
- `ChatScreen.kt`：新增链接卡片气泡渲染与打开逻辑，长按菜单沿用现有实现。
- `strings.xml`：新增分享接收与链接卡片相关中文文案。
- 测试：分享解析、链接判定与标题抓取、ViewModel 落地、链接卡片气泡与长按菜单、数据库迁移与快照兼容。