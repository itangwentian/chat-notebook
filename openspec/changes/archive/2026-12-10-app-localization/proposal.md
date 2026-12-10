# Proposal

## Why

当前应用只有中文界面，界面文案、ViewModel 提示、通知、导出文档标签、法律文档以及服务端访客页与错误消息全部以中文硬编码。非中文系统用户无法正常使用，且中文字符串分散在 Compose、ViewModel、数据层、服务端与 assets 中，后续新增功能会继续放大维护成本。现在需要一次性建立中、英、日三语体系，并让应用每次启动时按系统语言自动选择界面语言。

## What Changes

- 建立以英文为默认语言的资源体系：`values/` 英文、`values-zh/` 中文、`values-ja/` 日文；系统语言为中文或日文时匹配对应资源，其余语言统一回退英文。
- 抽取客户端全部用户可见文案到字符串资源，覆盖 Compose 界面、对话框、Snackbar、无障碍描述、通知渠道与通知正文、应用名称、默认对话标题、日期分组与时间格式。
- 将 ViewModel 与数据层中直接面向用户的硬编码提示改为资源引用或可解析的本地化消息，避免中文错误泄漏到英文/日文界面；内部诊断日志保持原样。
- 法律文档（隐私政策、用户协议）按语言提供英文、中文、日文版本，默认英文，缺失语言回退英文。
- 整理结果页、本地整理文档的标题/日期分组/来源信息、导出 PDF/PNG/Markdown 的界面标签与文件名时间格式跟随界面语言；用户消息正文与 AI 生成正文不做机器翻译。
- 分享预览页与访客页的日期分组、界面文案跟随语言；服务端访客页按 `Accept-Language` 选择语言，默认英文。
- 服务端 API 错误响应保持 `{ code, message }` 结构，但 `message` 按请求语言本地化；客户端在云同步请求中携带当前界面语言，旧客户端未携带时维持中文以兼容。
- 本地提醒时间解析在现有中文规则基础上增加英文与日文时间表达识别，使英文/日文界面用户可以继续使用自然语言创建提醒。
- 界面语言仅跟随系统语言，不提供应用内手动切换；系统语言变化或应用重启后自动生效。

## Capabilities

### New Capabilities

- `app-localization`: 客户端多语言基础设施与界面文案覆盖，包括系统语言自动选择、英文默认回退、字符串资源完整性、ViewModel/数据层提示、通知、日期时间格式、法律文档与导出/分享预览标签。
- `server-localization`: 服务端按 `Accept-Language` 输出本地化的 API 错误消息与访客页界面文案，支持中、英、日并默认回退英文。

### Modified Capabilities

- `local-message-assistance`: 日程建议的本地时间解析从仅中文扩展到中文、英文、日文。
- `image-preview-actions`: 保存到相册失败的提示由“中文错误”改为当前界面语言。
- `message-attachments`: 录音权限、录音失败与时长不足的提示由“中文提示”改为当前界面语言。
- `message-forwarding`: 转发失败错误由“中文错误”改为当前界面语言。
- `shared-content-intake`: 分享文件打开失败的提示由“中文提示”改为当前界面语言。
- `session-document-export`: 导出失败错误由“中文错误”改为当前界面语言。
- `session-document-organization`: 整理错误、结果页状态文案与本地整理文档结构标签跟随界面语言，文档正文语言规则明确。
- `web-share-links`: 分享操作失败提示由“中文失败提示”改为当前界面语言；访客页语言选择由 `server-localization` 定义。

## Impact

- Android 资源：新增 `values-en`/`values-zh`/`values-ja` 体系（默认 `values/` 改为英文），新增 `raw`/`raw-zh`/`raw-ja` 法律文档，资源键与格式化参数需三语一致。
- 客户端代码：`MainActivity`、`ChatScreen`、`SettingsScreen`、`CloudSyncPanel`、`LanSyncPanel`、`ShareTargetSheet`、`ForwardMessagesSheet`、`SessionShareScreen`、整理结果与导出相关文件、通知与提醒相关文件、`ChatViewModel` 与数据层面向用户的异常消息。
- 数据层：新增本地化消息/字符串解析抽象；不改变快照格式与既有记录，已保存的对话标题、消息正文保持原文。
- 提醒解析：`LocalReminderParser` 增加英/日规则与测试。
- 服务端：`server/src/errors.ts`、`app.ts` 错误处理、`share.ts` 访客页与不可访问页、`auth.ts`/`sync.ts` 错误消息改为可本地化消息键；新增服务端 i18n 目录与 `Accept-Language` 解析；错误响应结构保持兼容。
- 客户端网络：`ClientInfoInterceptor` 增加 `Accept-Language` 头。
- 测试：Robolectric 测试需固定中文资源环境以保留既有断言，新增英文/日文回退、资源键一致性、提醒解析与服务端本地化测试。
- 部署：需先部署支持本地化的服务端，再发布支持多语言的客户端；旧客户端在缺少语言头时仍可正常工作。