# Design

## Context

- 入口 Activity 为 [MainActivity](file:///d:/CODES/chat_notebook/app/src/main/java/com/chatnotebook/app/MainActivity.kt)，目前 `handleIntent` 只处理提醒跳转，`onNewIntent` 会调用 `setIntent` 后再次进入同一方法；清单中只有分享出去的 `<queries>`，没有接收分享的 intent-filter。
- 发送链路已存在：`ChatViewModel.send()` 读取 `input` 与 `draftAttachments`，调用 `ChatRepository.sendMessage(sessionId, text, attachments, quoteId)`；图片通过 `importImage(uri)` 复制到记录目录 `attachments/`，单条消息上限 9 张（`MAX_IMAGE_ATTACHMENTS`）。
- 消息模型 [Snapshot.kt](file:///d:/CODES/chat_notebook/app/src/main/java/com/chatnotebook/app/data/Snapshot.kt) 的 `MessageRecord` 使用可选字段 + `EncodeDefault.NEVER` 保持旧快照字节稳定，`schemaVersion` 固定为 1。
- Room 数据库当前为 v9，`messages` 表以 `attachmentsJson` 保存附件；实体与记录之间用位置参数映射。
- 气泡长按菜单已统一在 `MessageBubble` 的 `Surface`/缩略图 `combinedClickable` 上，菜单项由 `MessageActionSheet` 渲染。
- OkHttp 已是既有依赖，`AppUpdater` 展示了超时与最小解析的写法。

## Goals / Non-Goals

**Goals:**

- 分享接收与现有发送链路复用同一套仓库写入、附件导入与错误提示。
- 链接卡片作为一种消息内容与附件并列展示，不改动既有快照版本号。
- 旧数据、旧版本设备在读取新数据时都不出错。

**Non-Goals:**

- 不接收音频、视频、文件等其他分享类型。
- 不做链接的富预览（缩略图、正文摘要），只取标题与站点名。
- 不把普通文字消息里的链接自动升级成卡片。

## Decisions

### 分享入口放在 MainActivity，解析后一次性交给 ViewModel

清单为 `MainActivity` 增加 `ACTION_SEND`（`text/plain`、`image/*`）与 `ACTION_SEND_MULTIPLE`（`image/*`）的 intent-filter。`handleIntent` 解析出 `SharedPayload(text, uris)` 后写入 `MutableStateFlow`，Compose 侧用 `LaunchedEffect` 消费并调用 ViewModel，和现有提醒路由的写法一致。

为避免冷启动时系统重复投递同一个 Intent（创建与重建都会带原 Intent），解析完成后调用 `setIntent(Intent(this, MainActivity::class.java))` 把当前 Intent 清空，后续重建不再重复处理。备选方案是在 ViewModel 侧做内容去重，但会给正常连续分享相同内容带来误判。

### 分享直接发送，草稿只作为失败兜底

用户选择「直接发送」。`ChatViewModel.receiveShare()` 在记录目录可用时导入图片并立即写入消息；目录未就绪或写入失败时，把文字与图片放进 `input` 与 `draftAttachments` 并提示，保留用户内容以便重试。这样正常路径无二次确认，异常路径不丢内容。

没有当前对话时先走既有 `createSession()` 逻辑再发送。

### 链接卡片是消息的可选字段，不是附件

新增 `LinkCardRecord(url, title, siteName)`，在 `MessageRecord` 中作为可空字段 `linkCard`，同样使用 `EncodeDefault.NEVER`：

- 快照 `schemaVersion` 保持 1，旧版本读取新快照时依赖既有的 `ignoreUnknownKeys` 忽略该字段。
- Room `messages` 表新增 `linkCardJson TEXT NOT NULL DEFAULT ''`，数据库升到 v10 并新增 `MIGRATION_9_10`，映射函数按空串 ↔ null 处理。
- 局域网同步载荷就是快照 JSON，因此无需改同步协议。

备选方案是把链接塞进 `MessageAttachment` 的 `kind = "link"`，但附件语义要求文件路径与大小，会造成大量空值分支，且影响附件生命周期清理逻辑。

### 卡片消息保留链接为正文，编辑入口按卡片隐藏

卡片消息的 `currentContent` 仍保存链接地址，使复制、引用预览与转发开箱即用；气泡渲染时若 `linkCard != null` 则不显示文字行，改为卡片。菜单在卡片消息上去掉「编辑」，避免编辑文字后卡片与正文不一致。

### 标题抓取同步进行并严格限时

新增 `LinkPreview` 抓取器，用 OkHttp GET 页面，连接 3 秒、读取 5 秒，只读取响应前 64KB 查找 `og:title`、`<title>`、`og:site_name`，标题截断到 120 字符，失败或超时回退为域名 + 完整链接。抓取在发送消息前完成，最长等待 5 秒，期间界面显示既有发送中状态。

备选方案是先发消息再异步补标题，但会引入一次消息更新、同步冲突与「标题迟到」的界面跳变，收益不足以抵消复杂度。

### 卡片点击与长按都落在卡片自身

卡片内部使用 `combinedClickable(onClick = 打开链接, onLongClick = 打开菜单)`，与气泡外层保持同样的多选分支：多选状态下点击切换选中、长按不弹菜单。这样卡片整块区域都能触发长按菜单，而纯文字气泡的外层逻辑不需要改动。

## Risks / Trade-offs

- [冷启动重复投递分享 Intent 导致重复消息] → 解析后清空当前 Intent，并补充「一次分享只生成一条消息」的测试。
- [分享的图片 URI 授权在稍后失效] → 接收后立即复制到 `attachments/`，不依赖长期读取权限。
- [标题抓取拖慢发送] → 严格 3s/5s 超时并只读前 64KB，失败直接回退，不阻断消息写入。
- [旧版本设备收到带卡片字段的同步数据] → 依赖 `ignoreUnknownKeys`，在设计落地时确认 Snapshot 与同步解析均开启该选项，并补充兼容测试。
- [Room v9→v10 迁移遗漏] → 显式 `ALTER TABLE`，迁移测试覆盖旧库升级后读取消息。
- [卡片消息编辑造成状态不一致] → 卡片消息不提供编辑入口，复制只取链接。

## Migration Plan

1. 升级数据库版本并保留破坏式重建关闭；发布后旧库首次启动自动迁移，`linkCardJson` 默认空串即「无卡片」。
2. 快照字段为可选，无需回填；回滚到旧版本时可正常读取，仅不再显示卡片样式。
3. 打包后按既有流程在设备上验证：其他应用分享文字、图片、纯链接三类内容，重启后卡片仍在。