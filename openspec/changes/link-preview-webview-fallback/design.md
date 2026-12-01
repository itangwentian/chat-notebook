# Design

## Context

见 proposal.md 与 specs/link-card-messages/spec.md。现状：`LinkPreview` 用 OkHttp 抓取并在发送前同步等待；知乎等站点返回 403 校验页；`add-manual-link-cards` 已把手动链接纳入卡片，但失败时保留原文。

## Goals / Non-Goals

**Goals：** 轻量请求优先；脚本校验页用 WebView 兜底；发送不被抓取阻塞；卡片异步原地回写并持久化。
**Non-Goals：** 不引入服务端 unfurl；不保证所有反爬站点都能解析；不改变卡片 UI；不把 WebView 结果写入日志。

## Decisions

1. **两级抓取编排**：新增 `LinkPreviewFetcher` 接口，`LinkPreview` 实现 HTTP 一级；新增 `LinkPreviewService(http, fallback)` 顺序调用，第一级返回非空即停止。WebView 只在兜底构造，避免普通站点承担初始化成本。
2. **WebView 实现**：在主线程用 applicationContext 创建，开启 `javaScriptEnabled` 与 `domStorageEnabled`，关闭 `loadsImagesAutomatically` 与 `blockNetworkImage` 网络图片，禁用 `allowFileAccess`/`allowContentAccess`，`mixedContentMode = NEVER_ALLOW`，不注入 `JavascriptInterface`。`onPageFinished` 后每 300ms 轮询 `evaluateJavascript` 提取 og/twitter/title 与描述，总超时 8 秒；结束在 `finally` 中 `stopLoading` + `about:blank` + `destroy`。
3. **异步回写**：`ChatViewModel` 发送成功后立即返回，另起协程抓取；成功后调用新增的 `repository.updateLinkCard(messageId, card)`。仓储只在消息仍存在、未删除、正文仍包含该链接且尚无卡片时写入，并更新消息与会话 `updatedAt`，让 Room 查询与云同步都感知变化。失败或消息已删除则什么都不做。
4. **编辑时刷新**：编辑完成后比较新旧链接：未变化则沿用已有卡片、不重复请求；变为新链接则异步抓取后 `replaceLinkCard` 替换；正文去掉链接则 `replaceLinkCard(null)` 清除。展示路径不调用抓取器，保证打开、切换、滚动与重启都不会重新请求。
5. **两处入口统一**：手动发送与分享导入共用 `attachLinkCard(messageId, url)`，移除发送前的阻塞抓取。
6. **可测试性**：编排与回写逻辑用注入的假抓取器/假仓储做单测；WebView 渲染无法在 Robolectric 中执行真实脚本，只做真机验证。

## Risks / Trade-offs

- [WebView 首次初始化较慢、内存占用高] → 仅在一级失败时创建，结束即销毁；8 秒硬上限。
- [第三方页面脚本在本机执行] → 禁用文件/内容访问、无 JS 桥、关闭图片；README 明示。
- [异步回写与删除/编辑竞争] → 仓储按消息 ID 且校验 `!isDeleted && linkCard == null`，不会覆盖用户修改。
- [部分站点仍解析失败] → 保持链接原文，符合现有回退语义。
- [回写触发云同步] → 消息 `updatedAt` 与会话 `updatedAt` 更新，内容随现有同步协议传播，无协议变更。

## Migration Plan

纯客户端升级，无数据迁移；已保存卡片不受影响。回滚只需回退版本。
