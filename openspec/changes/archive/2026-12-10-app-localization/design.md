# Design

## Context

应用为 Kotlin 原生 Android + Compose，数据与网络层没有统一的字符串注入入口；`values/strings.xml` 已存在约 140 个中文键，但大量文案仍硬编码在 `ChatScreen`、`SettingsScreen`、`CloudSyncPanel`、`LanSyncPanel`、`LegalScreens`、`SessionShareScreen`、`ChatViewModel`、`LocalSessionDocumentComposer`、`LocalReminderParser` 及服务端 `server/src/*.ts` 中。服务端错误响应为 `{ code, message }`，消息在 `ApiError` 中直接以中文格式化；访客页由 `share.ts` 输出 HTML，日期分组在页面脚本中按中文格式生成。

本次需要把默认语言从中文切换为英文，并在不改变快照格式、同步载荷与用户内容的前提下，让客户端与服务端同时支持中、英、日三语。

## Goals / Non-Goals

**Goals**

- 系统语言为中文或日文时使用对应语言，其他语言回退英文。
- 覆盖全部用户可见界面文案、通知、错误提示、法律文档、导出与分享预览的结构标签。
- 服务端错误消息与访客页文案按 `Accept-Language` 本地化，响应结构与错误码保持兼容。
- 本地提醒解析同时识别中、英、日时间表达。
- 三语资源键与格式化参数保持一致，可自动校验。

**Non-Goals**

- 不提供应用内手动语言切换，不接入 Android 13 按应用语言设置。
- 不翻译用户消息正文、对话标题、引用原文与 AI 生成正文。
- 不翻译日志、协议字段、存储键与诊断信息。
- 不改变快照、同步载荷、分享链接与记录目录结构。

## Decisions

### 1. 资源目录与默认语言

- `app/src/main/res/values/strings.xml` 改为英文，作为默认回退资源。
- 新增 `values-zh/strings.xml`（简体中文）与 `values-ja/strings.xml`（日文），键名与现有中文键保持一致。
- 清单 `android:label` 改为 `@string/app_name`；非用户可见资源（如 ICP 号）保留 `translatable="false"`。
- 语言选择完全交给 Android 资源匹配，不写入 SharedPreferences，不调用 `AppCompatDelegate.setApplicationLocales`。系统语言变化时 Activity 重建，Compose 通过 `stringResource` 自动刷新。

### 2. 客户端字符串访问方式

- Compose 界面统一使用 `stringResource(R.string.xxx)`，禁止在 `Text`、`contentDescription`、`label` 中直接写中文。
- ViewModel 面向用户的提示改为资源化：
  - 引入 `AppStrings` 接口（`fun get(@StringRes id: Int, vararg args: Any): String`），Android 实现基于 `applicationContext`，每次调用读取当前配置。
  - `ChatViewModel` 构造函数增加 `AppStrings` 参数，`factory()` 从 `Application` 构造；测试使用 `ApplicationProvider` 提供的中文资源环境。
  - `ChatUiState` 中瞬态提示（notice、resultError、shareNotice 等）仍保存已解析字符串，避免大范围改动 UI 状态模型。
- `MainActivity` 中残留字面量改用 `getString(R.string.xxx)`。
- 数据层面向用户的异常改为 `UserMessageException(@StringRes id, args)`；ViewModel 在展示时用 `AppStrings` 解析。内部异常（IO、TLS、解析失败等）不直接展示原始中文，统一映射为本地化兜底文案，详情写入日志。
- 已持久化的对话标题、消息正文、引用内容不做任何替换。

### 3. 通知与提醒

- 通知渠道名称、描述、通知标题与正文全部使用资源；`ReminderNotifications` 与 `ReminderReceiver` 通过 `Context` 读取当前语言资源。
- 通知文案在调度时解析，之后切换系统语言不会追溯修改已调度通知；下次调度或应用重启后生效，接受该行为。
- `LocalReminderParser` 扩展为中、英、日规则并行匹配：
  - 英文：`today/tomorrow/tonight/next Monday`、`at 3pm/15:00`、`in 2 hours`、`3 days later` 等。
  - 日文：`今日/明日/明後日/今夜/来週X曜日`、`午前/午後/時/分`、`N時間後` 等。
  - 规则与界面语言无关，三种语言同时生效；输出沿用 `LocalReminderSuggestion` 与现有时间默认值逻辑。

### 4. 日期与时间格式

- 新增 `LocalizedFormats`（或等价工具）按 `Locale.getDefault()` 提供：
  - 中文：`yyyy年M月d日`、`今天`、`昨天`。
  - 英文：`MMM d, yyyy`、`Today`、`Yesterday`。
  - 日文：`yyyy年M月d日`、`今日`、`昨日`。
- 时间统一 `HH:mm`。
- `LocalSessionDocumentComposer` 构造函数注入 `Locale` 与 `DocumentLabels`（标题兜底、条数说明、时间前缀等），由持有 `applicationContext` 的 `PersistentChatRepository` 提供；不再使用 `Locale.CHINA`。
- 应用分享预览与访客页使用同一套语言日期规则，保证同一语言下格式一致。

### 5. 法律文档

- 将 `assets/legal/*.txt` 迁移为 `res/raw`：`raw/` 英文、`raw-zh/` 中文、`raw-ja/` 日文，文件名保持一致。
- `LegalDocument` 枚举改为 `(@StringRes titleRes, @RawRes contentRes)`，`LegalDocumentScreen` 通过 `context.resources.openRawResource` 读取，缺失语言由资源系统回退到英文。
- 首次启动隐私同意页文案全部资源化。

### 6. 导出与分享预览

- `DocumentExport`、整理结果页、`SessionShareScreen` 的按钮、状态、文件名时间戳使用资源与 `LocalizedFormats`。
- 导出文件名保留对话标题原文，仅时间戳格式随语言变化。
- Markdown/PDF/PNG 文档内的日期分组与结构标签随语言变化；消息正文与 AI 正文保持原样。

### 7. 服务端本地化

- 新增 `server/src/i18n.ts`：
  - `type Language = 'zh' | 'en' | 'ja'`。
  - `parseLanguage(header?: string): Language`：解析 `Accept-Language`，缺省或无法识别时回退规则见下。
  - 三语气泡目录 `messages: Record<MessageKey, string>`，支持 `{param}` 占位。
- `ApiError` 扩展为 `new ApiError(status, code, messageKey, params?)`，保留 `message` 作为兜底；`setErrorHandler` 根据请求语言格式化 `message`。响应仍为 `{ code, message, ...extra }`，状态码与 `code` 不变。
- 兼容策略：请求头缺失时使用中文（旧客户端行为）；请求头存在但不支持时使用英文。
- `share.ts` 访客页：
  - 根据 `Accept-Language` 选择页面语言，输出对应 `<html lang>`。
  - 日期分组使用页面语言格式化（Node 侧生成或在页面脚本中通过 `Intl.DateTimeFormat(lang, ...)` 生成）。
  - 引用缺失提示、不可访问页、默认标题使用目录文案。
  - 消息正文与对话标题不翻译。
- 客户端 `ClientInfoInterceptor` 每次请求读取 `Locale.getDefault()`，映射为 `zh-CN` / `ja-JP` / `en-US` 写入 `Accept-Language`，不参与载荷与校验和。

### 8. 测试策略

- 新增 `app/src/test/resources/robolectric.properties`，统一 `qualifiers=zh-rCN`，让既有中文断言继续有效。
- 新增资源一致性测试：解析三份 `strings.xml`，断言键集合一致、格式化占位符一致；并对 `values/` 与 `values-en` 的默认回退关系做校验。
- 新增英文/日文界面用例：切换 Robolectric qualifiers，校验代表性页面无中文文案、应用名称与日期格式正确。
- 新增英语/日语提醒解析测试，覆盖绝对日期、相对时间、星期与时刻。
- 服务端测试：`Accept-Language` 协商、错误消息三语、缺省头回退中文、不支持语言回退英文、访客页 `lang` 与日期格式；契约样例 `contract-vectors.json` 不受影响。

### 9. 发布顺序

1. 先部署支持本地化的服务端（错误结构与错误码不变，旧客户端仍可用）。
2. 再发布多语言客户端；客户端携带 `Accept-Language`。
3. 同步更新 README 中的语言说明与服务端部署说明。

## Risks / Trade-offs

- **翻译质量**：约 500+ 条界面文案与两份法律文档需翻译；法律文本机器翻译存在合规与语义风险，发布前需要人工审校。缓解：集中在资源文件，便于审校修订。
- **布局溢出**：英文/日文文案长度变化可能导致按钮、设置项、对话框文字截断；缓解：使用可换行布局与 `maxLines` 审查，重点页面截图验证。
- **服务端错误键改造**：`ApiError` 调用点约 110 处，漏改会回退为中文；缓解：保留 `message` 兜底并增加覆盖测试与 lint 检查。
- **测试断言迁移**：约 4800 处测试中文文本，集中在固定中文 qualifiers 下继续运行；新增语言测试避免破坏既有断言。
- **通知文案缓存**：已调度通知不会随语言切换立即更新，属于可接受的产品行为。
- **AI 整理正文**：AI 输出语言仍由提示词决定，可能与非中文界面不一致；本次仅本地化结构标签，若需要 AI 多语言输出需单独变更。

## Migration Plan

- 资源层：现有 `values/strings.xml` 的中文内容移动到 `values-zh/`，`values/` 重写为英文；键名不变，无数据迁移。
- 法律文档：`assets/legal/*.txt` 内容迁移到 `res/raw*`，保留原文；删除旧 assets 文件时同步更新测试与加载逻辑。
- 服务端：新增 i18n 目录与错误键，响应结构不变；先部署服务端，再发布客户端。
- 回滚：服务端可回退到旧版本（客户端错误消息恢复中文）；客户端可回退到上一版本，不影响数据与同步。

## Open Questions

- 英文/日文法律文本的最终审校由谁负责？本次按通用可读译文实现，发布前建议人工复核。
- 是否需要后续为 AI 整理增加按界面语言生成正文的能力？本次不包含。