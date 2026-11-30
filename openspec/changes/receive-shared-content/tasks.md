# Tasks

## 1. 数据模型与持久化

- [x] 1.1 在 `Snapshot.kt` 新增 `LinkCardRecord(url, title, siteName)`，为 `MessageRecord` 增加可空字段 `linkCard`（`EncodeDefault.NEVER`），验证旧快照解码后该字段为 null 且重新编码字节不变（快照兼容测试通过）
- [x] 1.2 在 `RecordDatabase.kt` 为 `messages` 增加 `linkCardJson TEXT NOT NULL DEFAULT ''` 列，数据库升到 v10 并新增 `MIGRATION_9_10`，验证旧库升级后可正常读取消息（迁移测试通过）
- [x] 1.3 更新记录与实体之间的映射，空串与 null 互转，验证带卡片的记录写入 Room 再读出后字段一致（仓库往返测试通过）

## 2. 链接判定与标题抓取

- [x] 2.1 实现纯链接判定：去空白后仅一个 http/https URL 才视为链接，`ftp`、`file` 与夹杂说明文字的文本不判定，验证覆盖三种边界（单元测试通过）
- [x] 2.2 实现 `LinkPreview` 标题抓取：OkHttp GET、3 秒连接/5 秒读取、只读前 64KB、解析 `og:title`/`<title>`/`og:site_name`，标题截断 120 字符，验证成功、超时、无标题与超长标题四种情况（单元测试通过，使用 MockWebServer）

## 3. 分享接收入口

- [x] 3.1 在 `AndroidManifest.xml` 为 `MainActivity` 注册 `ACTION_SEND`（`text/plain`、`image/*`）与 `ACTION_SEND_MULTIPLE`（`image/*`）intent-filter，验证 `adb shell cmd package query-activities` 能查到本应用接收对应类型
- [x] 3.2 在 `MainActivity` 解析分享 Intent 为 `SharedPayload(text, uris)`，处理后清空当前 Intent，冷启动与 `onNewIntent` 都走同一路径，验证同一次分享只被处理一次（单元测试覆盖解析与重复投递）

## 4. ViewModel 落地与发送

- [x] 4.1 新增 `ChatViewModel.receiveShare(text, uris)`：目录未就绪或写入失败时把内容留在输入栏与草稿附件并提示；成功时导入图片（最多 9 张、失败跳过并提示）后直接作为一条用户消息发送，无当前对话时先新建，验证各分支（单元测试通过）
- [x] 4.2 纯链接分享改为发送链接卡片消息（抓取标题并回退域名 + 链接），验证发送后消息带 `linkCard` 且正文为链接（单元测试通过）

## 5. 气泡渲染与菜单

- [x] 5.1 在 `ChatScreen.kt` 为带 `linkCard` 的消息渲染卡片气泡（标题、站点、链接），卡片 `combinedClickable` 点击打开浏览器、长按弹菜单，多选状态下点击切换选中，验证 Compose 测试通过
- [x] 5.2 卡片消息的菜单隐藏「编辑」，复制只写入链接并提示「已复制」，引用与转发携带该消息，验证 Compose 测试与 ViewModel 测试通过
- [x] 5.3 为新增文案补充 `strings.xml`（分享失败、图片超限、链接打开失败等）并确认界面使用资源文本，验证 `lintDebug` 通过

## 6. 集成验证

- [x] 6.1 运行 `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 全部通过
- [x] 6.2 在设备上分别从浏览器分享纯链接、从相册分享多张图片、从其他应用分享文字，确认消息落点、卡片展示、长按菜单与重启后卡片仍存在；记录实测结果

实测记录（emulator-5554，Android 15）：

- 文字分享（`ACTION_SEND text/plain`）直接发送到当前对话，输入框草稿保留。
- 纯链接分享生成卡片，联网抓到标题 `Example Domain` 与站点 `example.com`；长按菜单无「编辑」，复制写入链接并提示「已复制」。
- 相册选择两张图片分享（`ACTION_SEND_MULTIPLE image/*`）在一条消息中展示两张图片。
- 冷启动分享落到上次打开的对话，不再新建重复对话（修复了恢复期间会话列表尚未刷新时的竞态）。
- 强制停止并重启后，卡片消息与图片消息均正常显示。

## Workflow follow-up

- 按项目约定更新 README/ABOUT 的功能说明与更新记录。
- 通过 OpenSpec 校验后归档本变更。