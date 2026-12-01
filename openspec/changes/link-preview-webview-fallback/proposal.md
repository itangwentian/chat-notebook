# Proposal

## Why

部分国内站点（如知乎）对普通 HTTP 请求返回 403 并下发 JS 校验页，仅修改请求头无法通过；而卡片的抓取目前还阻塞在发送流程里，最多等待 5 秒，若直接换成 WebView 会明显拖慢发送。需要在保证发送即时性的前提下，为需要执行脚本的页面增加浏览器渲染兜底。

## What Changes

- 链接卡片抓取改为两级：先走现有 OkHttp 抓取；拿不到有效标题或简介时，再用 WebView 执行页面脚本重新提取。
- WebView 仅在兜底时创建：开启 JavaScript 与 DOM Storage，关闭图片加载，禁用文件与内容访问，不注入任何 JS 桥接，设置 8 秒上限并在结束后销毁。
- 发送与预览解耦：消息先落库并立即显示，卡片结果异步回写同一条消息；失败保持链接原文，不提示错误、不影响发送。
- 分享入口与手动输入统一走同一套异步抓取与回写逻辑。
- 新增“更新已有消息链接卡片”的仓储能力，更新会写入快照并参与云同步。
- 不修改服务端；不改变已保存卡片的展示样式。

**BREAKING**：无。

## Capabilities

### New Capabilities

无。

### Modified Capabilities

- `link-card-messages`: 增加 HTTP + WebView 两级抓取、异步回写卡片、WebView 安全与隐私约束。该能力同时受进行中的 `add-manual-link-cards` 变更影响，本变更在其基础上继续演进。

## Impact

- `share/LinkPreview.kt`：抽出一级抓取接口，HTTP 实现保持不变。
- 新增 `share/LinkPreviewService.kt`、`share/WebViewLinkPreview.kt`。
- `ui/ChatViewModel.kt`：发送后异步抓取并回写卡片。
- `data/ChatRepository.kt`、`data/ChatSessionService.kt`：新增 `updateLinkCard`。
- 测试：新增编排单测与 ViewModel 异步回写测试；WebView 渲染只能真机验证。
- README：补充 WebView 兜底与页面脚本执行的隐私说明。
