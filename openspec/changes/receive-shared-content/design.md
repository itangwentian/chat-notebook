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
- 接收其他应用分享的任意类型文件，消息中显示文件名与类型，点击用外部应用打开、长按走应用统一的消息菜单。
- 链接卡片作为一种消息内容与附件并列展示，不改动既有快照版本号。
- 旧数据、旧版本设备在读取新数据时都不出错。

**Non-Goals:**

- 不新增应用内选择文件的入口，添加附件仍只有图片与录音。
- 不做文件内容的应用内打开或预览。
- 不做链接的富预览（缩略图、网页截图），只取标题、简介与站点名。
- 不把应用内输入的文字消息自动升级成卡片，卡片只由分享入口生成。

## Decisions

### 分享入口放在 MainActivity，解析后一次性交给 ViewModel

清单为 `MainActivity` 增加 `ACTION_SEND` 与 `ACTION_SEND_MULTIPLE` 的 `*/*` intent-filter。`handleIntent` 解析出 `SharedPayload(text, uris)` 后写入 `MutableStateFlow`，Compose 侧用 `LaunchedEffect` 消费并调用 ViewModel，和现有提醒路由的写法一致。

为避免冷启动时系统重复投递同一个 Intent（创建与重建都会带原 Intent），解析完成后调用 `setIntent(Intent(this, MainActivity::class.java))` 把当前 Intent 清空，后续重建不再重复处理。备选方案是在 ViewModel 侧做内容去重，但会给正常连续分享相同内容带来误判。

### 任意文件按附件保存，图片与其他文件分流

`MessageAttachment` 增加可空字符串字段 `fileName`（`EncodeDefault.NEVER`，旧记录为空），`kind` 允许 `file`。仓库新增 `importFile(uri)`：读取 `ContentResolver.getType` 与 `OpenableColumns.DISPLAY_NAME`，MIME 缺失时按扩展名推断、再回退 `application/octet-stream`；通过临时文件流式复制到记录目录 `attachments/`，避免把大文件整体读入内存；存储名仍使用随机 id + 扩展名，原始文件名只用于展示。

`confirmShareTarget` 按 URI 的 MIME 分流：`image/*` 走 `importImage` 并受 9 张上限约束，其余类型走 `importFile`，文件不计入图片数量。外部分享的音频同样按文件处理，不自动当作录音播放。图片与文件混合分享作为同一条消息发送。

局域网同步的 `SyncAttachment` 同步增加 `fileName`，协议版本升到 4；旧版本设备会在协议检查阶段明确提示不兼容，而不是解析出错误消息。同步载荷仍为快照 JSON，其余结构不变。

### 分享先选择目标对话，确认后再导入与发送

`ChatViewModel.receiveShare()` 收到内容后只把文字与图片 URI 暂存到内存中的 `shareDraft`，并置起 `shareDraft` 状态；界面用与转发选择一致的 `ModalBottomSheet`（`ShareTargetSheet`）展示全部未删除对话，当前对话置顶并标注「当前」。用户确认时 `confirmShareTarget(sessionId)` 才导入图片、抓取链接标题并写入消息，随后切换到目标对话；取消时 `cancelShareDraft()` 直接清空草稿，不留下任何内容。图片导入与标题抓取延后到确认后执行，避免取消时产生多余文件与网络请求。

记录目录未就绪时不展示选择界面，改用既有兜底：把文字放进 `input` 并提示先选择记录目录；确认后写入失败时同样把文字与已导入图片退回输入栏。没有当前对话时先创建对话，再展示选择界面。

`switchToSession()` 不再清空 `shareDraft`：新建对话后仓库会话流的回调可能晚于 `receiveShare()` 的状态写入，若在该回调里清空会丢失待选择内容；选择器本身是模态的，用户无法在其他入口切换对话。确认与取消路径都会显式清空草稿。

### 链接卡片是消息的可选字段，不是附件

新增 `LinkCardRecord(url, title, siteName, description)`，在 `MessageRecord` 中作为可空字段 `linkCard`，同样使用 `EncodeDefault.NEVER`：

- `description` 依次取 `og:description`、`twitter:description`、普通 `description`，缺失时退回首段正文；标题与简介分别截断到 120 / 160 字，空白折叠为单空格并解码常见 HTML 实体。
- 响应头没有 charset 时按 HTML 内 `<meta charset>` 解码（不少中文站点只声明 GBK/GB2312，按 UTF-8 读会让标题与简介乱码）。
- 快照 `schemaVersion` 保持 1，旧版本读取新快照时依赖既有的 `ignoreUnknownKeys` 忽略该字段；`description` 为空时不写入 JSON，旧卡片重写后字节保持不变。
- Room `messages` 表新增 `linkCardJson TEXT NOT NULL DEFAULT ''`，数据库升到 v10 并新增 `MIGRATION_9_10`，映射函数按空串 ↔ null 处理。
- 局域网同步载荷就是快照 JSON，因此无需改同步协议。

备选方案是把链接塞进 `MessageAttachment` 的 `kind = "link"`，但附件语义要求文件路径与大小，会造成大量空值分支，且影响附件生命周期清理逻辑。

### 卡片消息保留分享原文，说明文字与卡片并存

分享文字中取出第一个 http/https 链接生成卡片，`currentContent` 仍保存完整分享文字，说明文字不会丢失，复制、引用预览与转发保持原文。气泡渲染时，若正文去空白后与卡片链接完全相同则不重复显示文字行；若分享还带有说明文字，则先显示说明文字，再在下方显示卡片。菜单在卡片消息上去掉「编辑」，避免编辑文字后卡片与正文不一致。

链接提取使用 `SharedContent.linkInText()`：在自由文字中匹配第一个 `http`/`https` 地址，去掉尾随的中英文标点与紧贴链接的中文说明，再用 `toHttpUrlOrNull()` 校验；不含网页链接或仅有 `ftp`、`file` 等协议时照常发送普通文字。

### 标题抓取同步进行并严格限时

新增 `LinkPreview` 抓取器，用 OkHttp GET 页面，连接 3 秒、读取 5 秒，只读取响应前 64KB 查找 `og:title`、`<title>`、`og:site_name`，标题截断到 120 字符，失败或超时回退为域名 + 完整链接。抓取在发送消息前完成，最长等待 5 秒，期间界面显示既有发送中状态。

备选方案是先发消息再异步补标题，但会引入一次消息更新、同步冲突与「标题迟到」的界面跳变，收益不足以抵消复杂度。

### 卡片点击与长按都落在卡片自身

卡片内部使用 `combinedClickable(onClick = 打开链接, onLongClick = 打开菜单)`，与气泡外层保持同样的多选分支：多选状态下点击切换选中、长按不弹菜单。这样卡片整块区域都能触发长按菜单，而纯文字气泡的外层逻辑不需要改动。

### 文件条目的点击与长按行为

文件条目自身使用 `combinedClickable`：点击直接用 `Intent.createChooser` 展示应用选择器，选中的外部应用以 `ACTION_VIEW` 打开文件并带 `FLAG_GRANT_READ_URI_PERMISSION`；长按与长按消息气泡一致，打开 `MessageActionSheet`，复用复制、转发、引用、删除等既有操作。多选状态下点击与长按仍交给选中逻辑，不弹菜单。没有可处理的应用或启动失败时只提示，不改动消息。

## Risks / Trade-offs

- [冷启动重复投递分享 Intent 导致重复消息] → 解析后清空当前 Intent，并补充「一次分享只生成一条消息」的测试。
- [分享草稿只存在内存，进程被杀即丢失] → 与「取消即丢弃」的产品选择一致；不写入临时文件，避免留下半成品附件。
- [分享的图片 URI 授权在稍后失效] → 接收后立即复制到 `attachments/`，不依赖长期读取权限。
- [标题抓取拖慢发送] → 严格 3s/5s 超时并只读前 64KB，失败直接回退，不阻断消息写入。
- [旧版本设备收到带卡片字段的同步数据] → 依赖 `ignoreUnknownKeys`，在设计落地时确认 Snapshot 与同步解析均开启该选项，并补充兼容测试。
- [Room v9→v10 迁移遗漏] → 显式 `ALTER TABLE`，迁移测试覆盖旧库升级后读取消息。
- [卡片消息编辑造成状态不一致] → 卡片消息不提供编辑入口，复制只取链接。
- [大文件导入占用内存] → 文件导入使用临时文件流式复制，不整体读入内存。
- [记录目录 URI 无法授权给外部应用] → 打开时带 `FLAG_GRANT_READ_URI_PERMISSION`，失败时提示而不是崩溃；保存则通过 SAF 重新写入目标位置。
- [同步协议新增文件名字段] → 协议版本升到 4，旧版本在版本检查阶段明确拒绝，避免解析半结构化数据。

## Migration Plan

1. 升级数据库版本并保留破坏式重建关闭；发布后旧库首次启动自动迁移，`linkCardJson` 默认空串即「无卡片」。
2. 快照字段为可选，无需回填；回滚到旧版本时可正常读取，仅不再显示卡片样式。
3. 打包后按既有流程在设备上验证：其他应用分享文字、图片、纯链接三类内容，重启后卡片仍在。