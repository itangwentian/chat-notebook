# Tasks

## 1. 数据模型与持久化

- [x] 1.1 在 `Snapshot.kt` 新增 `LinkCardRecord(url, title, siteName, description)`，为 `MessageRecord` 增加可空字段 `linkCard`（`EncodeDefault.NEVER`），验证旧快照解码后该字段为 null 且重新编码字节不变，旧卡片没有 `description` 时也能读取（快照兼容测试通过）
- [x] 1.2 在 `RecordDatabase.kt` 为 `messages` 增加 `linkCardJson TEXT NOT NULL DEFAULT ''` 列，数据库升到 v10 并新增 `MIGRATION_9_10`，验证旧库升级后可正常读取消息（迁移测试通过）
- [x] 1.3 更新记录与实体之间的映射，空串与 null 互转，验证带卡片的记录写入 Room 再读出后字段一致（仓库往返测试通过）

## 2. 链接判定与标题抓取

- [x] 2.1 实现分享文字中的链接提取：匹配第一个 http/https URL，忽略前后说明文字并去除尾随标点；无网页链接或仅有 `ftp`、`file` 协议时不生成卡片，验证覆盖混排文字、多个链接、标点结尾等边界（单元测试通过）
- [x] 2.2 实现 `LinkPreview` 内容抓取：OkHttp GET、3 秒连接/5 秒读取、只读前 64KB，解析 `og:title`/`<title>`/`og:site_name`，标题截断 120 字符，验证成功、超时、无标题与超长标题四种情况（单元测试通过，使用 MockWebServer）
- [x] 2.3 解析页面简介：依次取 `og:description`、`twitter:description`、普通 `description`，缺失时回退首段正文，截断 160 字符并折叠空白、解码常见 HTML 实体；响应头无 charset 时按 `<meta charset>` 解码，避免中文站点标题与简介乱码，验证各回退分支与 GBK 页面（单元测试通过）

## 3. 分享接收入口

- [x] 3.1 在 `AndroidManifest.xml` 为 `MainActivity` 注册 `ACTION_SEND`（`text/plain`、`image/*`）与 `ACTION_SEND_MULTIPLE`（`image/*`）intent-filter，验证 `adb shell cmd package query-activities` 能查到本应用接收对应类型
- [x] 3.2 在 `MainActivity` 解析分享 Intent 为 `SharedPayload(text, uris)`，处理后清空当前 Intent，冷启动与 `onNewIntent` 都走同一路径，验证同一次分享只被处理一次（单元测试覆盖解析与重复投递）

## 4. ViewModel 落地与目标选择

- [x] 4.1 新增 `ChatViewModel.receiveShare(text, uris)`：目录未就绪时把内容留在输入栏并提示；就绪时把内容暂存为内存中的 `shareDraft` 并展示目标对话选择，无对话时先新建，验证各分支（单元测试通过）
- [x] 4.2 新增 `cancelShareDraft()` 与 `confirmShareTarget(sessionId)`：取消直接丢弃且不改动输入框；确认后导入图片（最多 9 张、失败跳过并提示）并写入所选对话，随后切换到目标对话，验证取消、选择当前对话、选择其他对话三条路径（单元测试通过）
- [x] 4.3 分享文字含链接时，在用户确认目标后发送链接卡片消息（抓取标题并回退域名 + 链接）并保留完整分享文字，验证消息带 `linkCard` 且正文包含说明文字（单元测试通过）

## 5. 气泡渲染与菜单

- [x] 5.1 在 `ChatScreen.kt` 为带 `linkCard` 的消息渲染卡片气泡（标题、简介、站点、链接），简介为空时不显示该行，带说明文字时在卡片上方显示说明文字，纯链接时不重复显示文字行；卡片 `combinedClickable` 点击打开浏览器、长按弹菜单，多选状态下点击切换选中，验证 Compose 测试通过
- [x] 5.2 卡片消息的菜单隐藏「编辑」，复制只写入链接并提示「已复制」，引用与转发携带该消息，验证 Compose 测试与 ViewModel 测试通过
- [x] 5.3 为新增文案补充 `strings.xml`（分享失败、图片超限、链接打开失败等）并确认界面使用资源文本，验证 `lintDebug` 通过
- [x] 5.4 新增 `ShareTargetSheet` 目标对话选择界面：列出全部未删除对话、当前对话置顶并标注「当前」、预览分享文字与附件数量，确认回调目标 id，取消或下滑视为放弃；在 `ChatScreen` 与 `MainActivity` 接入 `shareDraft` 状态与回调，验证 Compose 测试通过

## 6. 集成验证

- [x] 6.1 运行 `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 全部通过
- [x] 6.2 在设备上分别从浏览器分享纯链接、从相册分享多张图片、从其他应用分享文字，确认消息落点、卡片展示、长按菜单与重启后卡片仍存在；记录实测结果
- [x] 6.3 在模拟器从外部应用分享，确认弹出目标对话选择、当前对话置顶标记、选择其他对话后发送并切换、取消后不产生消息；记录实测结果

实测记录（emulator-5554，Android 15；目标选择版本）：

- `adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT ...` 触发分享后弹出「分享到对话」底部面板，展示分享文字预览、全部对话与「当前」标记。
- 当前对话「草稿」置顶并标记；选择「极其重要」后界面切换到该对话，消息落在该对话，原对话不受影响。
- 再次分享并点「取消」后，面板关闭且消息气泡和输入框均无新增内容（`discard-check` 未出现）。
- 选择面板中置顶的「极其重要」（当前对话）确认后，消息直接进入当前对话且页面不切换。

实测记录（emulator-5554，Android 15）：

- 文字分享（`ACTION_SEND text/plain`）曾按「直接发送到当前对话」版本验证通过，输入框草稿保留。
- 纯链接分享生成卡片，联网抓到标题 `Example Domain` 与站点 `example.com`；长按菜单无「编辑」，复制写入链接并提示「已复制」。
- 分享「说明文字 + 链接」时消息保留说明文字，并在文字下方显示卡片（标题 `IANA-managed Reserved Domains`、简介、站点与链接）；此前该场景按普通文字发送、不生成卡片，已修复。
- 相册选择两张图片分享（`ACTION_SEND_MULTIPLE image/*`）在一条消息中展示两张图片。
- 冷启动分享落到上次打开的对话，不再新建重复对话（修复了恢复期间会话列表尚未刷新时的竞态）。
- 强制停止并重启后，卡片消息与图片消息均正常显示。

## 7. 第三方分享任意文件

- [x] 7.1 `AndroidManifest.xml` 的 `ACTION_SEND` 与 `ACTION_SEND_MULTIPLE` 改为接收 `*/*`；`SharedContent.isSupportedType` 不再限制 MIME 前缀，文字解析逻辑保持不变
- [x] 7.2 `MessageAttachment` 新增 `fileName`（`EncodeDefault.NEVER`），`ATTACHMENT_KINDS` 加入 `file`；同步载荷 `SyncAttachment` 携带文件名并把协议升到 4，更新兼容测试
- [x] 7.3 `ChatRepository` 新增 `mimeType(uri)` 与 `importFile(uri)`：读取原始文件名、MIME 与大小，流式复制到 `attachments/`，MIME 缺失时按扩展名推断（`file://` 分享回退路径末段作为文件名）
- [x] 7.4 `ChatViewModel.confirmShareTarget` 按 MIME 分流导入，图片受 9 张上限约束、文件全部保留；失败提示区分图片与文件，附件回退输入栏
- [x] 7.5 `ChatScreen` 渲染文件条目（类型徽标、文件名、类型文字）：点击直接用外部应用打开，长按复用消息长按菜单；多选状态不弹菜单；草稿区非图片附件显示文件条目
- [x] 7.6 `MainActivity` 接入 `ACTION_VIEW` 打开（`Intent.createChooser` 选择打开方式），失败提示；补充中文文案
- [x] 7.7 新增/更新单元测试与 Compose 测试：文件分享导入、文件名与类型展示、点击打开回调、长按弹出消息菜单、图片与文件混合分享
- [x] 7.8 运行 `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`，并在模拟器分享 PDF 验证展示与打开

实测记录（emulator-5554，Android 15，`am start -a android.intent.action.SEND -t application/pdf --eu android.intent.extra.STREAM ...`）：

- 分享 `report.pdf` 后弹出「分享到对话」，显示「1 个附件」，选择「草稿」后消息落到该对话。
- 消息气泡显示文件名 `report.pdf` 与类型 `PDF 文件`；同一批分享的 `sample.png` 仍按图片导入，说明图片与文件分流正常。
- 点击文件条目：设备未安装 PDF 查看器时弹出系统应用选择器，无可选项时提示「没有可以打开该文件的应用」，应用不崩溃。
- 长按文件条目：打开与消息一致的长按菜单（复制、转发、引用、删除等）。
- 说明：模拟分享使用的 `content://` URI 由 shell 发起时无法携带读取授权，会因 `SecurityException` 导入失败；改用同一文件的应用内可读 URI 复测通过，真实分享路径由系统授予读权限。

## Workflow follow-up

- 按项目约定更新 README/ABOUT 的功能说明与更新记录。
- 通过 OpenSpec 校验后归档本变更。