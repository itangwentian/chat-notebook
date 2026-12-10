# Tasks

## 1. 资源体系与基础设施

- [x] 1.1 将 `app/src/main/res/values/strings.xml` 中的中文内容迁移到新建的 `values-zh/strings.xml`，把 `values/strings.xml` 重写为英文，新增 `values-ja/strings.xml` 并保持键名一致；将 `AndroidManifest.xml` 的 `android:label` 改为 `@string/app_name`；验证 `gradlew.bat :app:assembleDebug` 通过且三份资源键数量一致
- [x] 1.2 新增 `app/src/test/resources/robolectric.properties` 设置 `qualifiers=zh-rCN`，运行 `gradlew.bat :app:testDebugUnitTest` 确认既有中文断言全部通过
- [x] 1.3 新增资源一致性单元测试，解析三份 `strings.xml` 并断言键集合与格式化占位符完全一致，缺失键回退英文的用例通过
- [x] 1.4 新增 `LocalizedFormats` 工具与 `today`、`yesterday`、日期格式等资源，编写单元测试验证中文、英文、日文与不支持语言（回退英文）的日期输出，时间保持 `HH:mm`

## 2. Compose 界面文案抽取

- [x] 2.1 抽取 `ChatScreen.kt` 及其内部对话框、侧栏、多选、排序、链接与输入区剩余中文硬编码到字符串资源，补充英日译文；运行 `ChatScreenTest` 并确认文件中无用户可见中文字面量
- [x] 2.2 抽取 `ShareTargetSheet.kt`、`ForwardMessagesSheet.kt`、`VoiceRecorder.kt` 的界面文案与提示，补充英日译文；运行相关 UI 测试并确认无中文残留
- [x] 2.3 抽取 `SettingsScreen.kt`、`UpdatePanel.kt`、`CloudSyncPanel.kt`、`LanSyncPanel.kt` 的标题、按钮、状态与错误文案，补充英日译文；运行设置与同步相关测试并确认英文/日文 qualifiers 下无中文
- [x] 2.4 抽取 `LegalScreens.kt` 与隐私同意页的全部文案，补充英日译文；运行法律文档与首次启动测试并确认英文 qualifiers 下无中文
- [x] 2.5 抽取 `SessionShareScreen.kt`、`GalleryImageWriter.kt`、`ImageSharing.kt`、`AttachmentOpening.kt` 的界面文案与失败提示，补充英日译文；运行分享与图片相关测试

## 3. ViewModel 与数据层本地化消息

- [x] 3.1 新增 `AppStrings` 接口与 Android 实现，改造 `ChatViewModel` 构造函数与 `factory()`，替换 ViewModel 内全部面向用户的中文提示；更新 `MainActivity` 中残留的 `showNotice` 字面量；运行 `ChatViewModelTest` 确认通过
- [x] 3.2 新增 `UserMessageException(@StringRes id, args)` 并在 ViewModel 展示处解析；把附件写入、读取、删除与导出相关的用户可见异常改为资源化，内部异常映射为本地化兜底文案；运行附件与导出相关单元测试
- [x] 3.3 把云同步、局域网同步、分享与身份相关的用户可见异常改为资源化消息，日志保留原始诊断信息；运行 `CloudSyncManager`、`LanSyncManager` 与分享相关测试
- [x] 3.4 新增测试验证 ViewModel 在中文 qualifiers 下输出原文案、在英文与日文 qualifiers 下输出对应语言且不包含中文异常信息

## 4. 法律文档多语言

- [x] 4.1 将 `app/src/main/assets/legal/*.txt` 迁移为 `res/raw` 英文、`res/raw-zh` 中文、`res/raw-ja` 日文，保留原中文全文并补充英日译文；改造 `LegalDocument` 枚举与 `LegalDocumentScreen` 使用 `@StringRes`/`@RawRes`；更新相关测试并删除旧 assets 文件
- [x] 4.2 新增测试验证中文、英文、日文与法语（回退英文）系统下隐私政策与用户协议的标题及正文语言正确

## 5. 整理、导出与日期格式

- [x] 5.1 为 `LocalSessionDocumentComposer` 注入 `Locale` 与 `DocumentLabels`，替换 `yyyy年M月d日`、`共 N 条消息`、`对话整理`、`至` 等中文硬编码；由 `PersistentChatRepository` 基于 `applicationContext` 提供；新增中英日文档输出测试
- [x] 5.2 改造 `DocumentExport.kt` 与整理结果页的导出按钮、状态、文件名时间戳与失败提示，使其使用当前语言资源与 `LocalizedFormats`；新增英文/日文导出命名与失败提示测试
- [x] 5.3 更新分享预览页日期分组与结构标签使用统一的语言格式，新增测试验证同一语言下预览页与访客页日期格式一致

## 6. 提醒解析中英日支持

- [x] 6.1 扩展 `LocalReminderParser` 支持英文时间表达（today/tomorrow/tonight/next weekday/at 3pm/in 2 hours 等），新增英文解析单元测试并验证建议时间正确
- [x] 6.2 扩展 `LocalReminderParser` 支持日文时间表达（今日/明日/明後日/今夜/来週X曜日/午前午後/時分/N時間後 等），新增日文解析单元测试
- [x] 6.3 增加中英日混合与冲突优先级测试，确认原有中文用例全部通过、无法识别时不产生建议、同一消息在三种界面语言下建议时间一致

## 7. 通知与提醒文案

- [x] 7.1 将通知渠道名称与描述、通知标题与正文、提醒相关提示全部改为字符串资源，补充英日译文；新增 Robolectric 测试验证三种语言下的通知文案

## 8. 服务端本地化

- [x] 8.1 新增 `server/src/i18n.ts`，实现 `Language` 类型、`Accept-Language` 解析、中文/英文/日文消息目录与占位符格式化；新增单元测试覆盖中文、英文、日文、不支持语言回退英文与缺失请求头回退中文
- [x] 8.2 扩展 `ApiError` 接收消息键与参数，改造 `setErrorHandler` 按请求语言输出 `message`，保持 `{ code, message, extra }` 结构与错误码不变；新增测试验证同一请求在不同语言下仅 `message` 不同
- [x] 8.3 将 `app.ts`、`sync.ts` 中的用户可见错误迁移到消息键并补充三语目录，运行 `npm run build` 与相关测试
- [x] 8.4 将 `share.ts`、`auth.ts`、设备与身份相关文件中的用户可见错误迁移到消息键并补充三语目录，运行 `npm test` 确认全部通过
- [x] 8.5 改造 `share.ts` 访客页：按 `Accept-Language` 输出 `<html lang>`、日期分组、引用缺失提示、默认标题与不可访问页文案，消息正文不翻译；新增访客页语言与日期格式测试，并验证 `contract-vectors.json` 未受影响

## 9. 客户端语言声明

- [x] 9.1 在 `ClientInfoInterceptor` 中按 `Locale.getDefault()` 写入 `Accept-Language`（zh-CN/ja-JP/en-US）；新增拦截器测试验证请求头随语言变化且不进入请求体；运行 `ContractVectorsTest` 确认同步载荷与校验和不变

## 10. 集成验证与文档

- [x] 10.1 新增代表性页面的跨语言 UI 测试：在中文、英文、日文与法语（回退英文）qualifiers 下校验应用名称、设置页、对话页、整理页与分享预览页的语言与日期格式
- [x] 10.2 全量运行 `gradlew.bat :app:testDebugUnitTest`、`gradlew.bat :app:lintDebug`、`gradlew.bat :app:assembleDebug`，以及 `server` 目录下 `npm run build` 与 `npm test`，记录全部通过
- [x] 10.3 更新 `README.md` 的多语言说明、默认语言与服务端部署顺序，并确认文档与实际行为一致
- [ ] 10.4 在模拟器或真机上分别以中文、英文、日文系统语言启动应用，检查主要页面无截断、法律文档语言正确、通知文案正确、整理导出标签正确，并打开英文访客页确认页面语言与日期格式
  - 已完成：模拟器 API 35 分别以 en-US、ja-JP、zh-CN 启动，主界面与设置页文案正确；日文隐私政策全文正确；英文首次启动同意页正确，无截断。
  - 待补充：通知、整理导出与英文访客页未在模拟器逐项手动触发；已由 `ReminderNotificationLocalizationTest`、`DocumentExportTest`、`server/test/share-localization.test.ts` 自动验证。

## Workflow follow-up

- 先部署包含本地化能力的服务端，再发布多语言客户端。
- 在项目评审要求满足后归档本变更，并执行 `openspec archive app-localization`。
- 验证归档后的主规范与实现一致。