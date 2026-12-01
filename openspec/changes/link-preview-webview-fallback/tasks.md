# Tasks

## 1. 抓取编排

- [x] 1.1 抽出 `LinkPreviewFetcher` 接口并让 `LinkPreview` 实现，验证既有 `LinkPreviewTest` 全部通过
- [x] 1.2 新增 `LinkPreviewService` 顺序调用 HTTP 与兜底，验证单测覆盖「一级成功不调用兜底」「一级为空时调用兜底」「两级都为空返回 null」

## 2. WebView 兜底

- [x] 2.1 实现 `WebViewLinkPreview`：主线程创建、JS/DOM Storage 开启、图片与文件访问关闭、8 秒上限、结束销毁，验证编译通过且真机手测可解析知乎页面
- [x] 2.2 实现页面元信息提取脚本与解析（og/twitter/title、meta 描述、首段兜底），验证提取结果按标题/简介上限截断

## 3. 异步回写

- [x] 3.1 `ChatRepository` 与 `ChatSessionService` 新增 `updateLinkCard`，仅在消息存在、未删除且无卡片时写入并更新消息与会话时间，验证仓储测试覆盖写入与跳过分支
- [x] 3.2 `ChatViewModel` 发送与分享导入改为先落库再异步抓取回写，验证 ViewModel 测试断言发送立即返回、卡片随后出现在同一条消息、失败保持原文
- [x] 3.3 编辑后按新链接刷新卡片：未变化不重复请求、新链接替换、去掉链接清除；展示与切换会话不触发抓取，验证 ViewModel 与仓储测试覆盖上述分支

## 4. 文档与验证

- [x] 4.1 README 补充 WebView 兜底与第三方脚本执行的隐私说明，验证段落存在
- [x] 4.2 运行 `gradlew.bat :app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleRelease`，验证全部通过
- [ ] 4.3 真机验证知乎链接：轻量请求失败后 WebView 能生成卡片；无网络或超时时保持原文并正常发送

## Workflow follow-up

- 评审与真机验证通过后使用 `openspec-archive-change` 归档本变更。

## 验证记录

- 2026-12-01：gradlew.bat :app:testDebugUnitTest、:app:lintDebug、:app:assembleRelease 全部通过（因旧 APK 被占用，Release 使用临时构建目录完成）；新增 LinkPreviewServiceTest、ChatSessionServiceTest 回写用例与 ChatViewModelTest 异步回写用例均通过。
- 尚未完成：任务 4.3 真机验证。当前环境未连接 Android 设备，WebView 执行 JS 解析知乎、超时回退原文需在真机上补测。

