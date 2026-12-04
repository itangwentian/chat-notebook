# Spec Delta

## ADDED Requirements

### Requirement: 两级链接抓取与渲染兜底

链接卡片抓取 SHALL 先使用不执行脚本的轻量 HTTP 请求；当响应非成功、页面没有可用标题与简介，或明显是需要执行脚本的校验页时，MAY 使用 WebView 加载页面并执行脚本后再次提取。WebView 兜底 MUST 开启 JavaScript 与 DOM Storage，MUST 关闭图片加载，MUST 禁用文件与内容访问，MUST NOT 注入任何 JS 桥接。单次兜底等待 MUST NOT 超过 8 秒，结束后 MUST 销毁 WebView。

#### Scenario: 轻量请求成功
- **WHEN** 目标页面可直接返回标题或简介
- **THEN** 使用轻量 HTTP 结果生成卡片，不创建 WebView

#### Scenario: 轻量请求被脚本校验拦截
- **WHEN** 轻量请求返回 403 且页面只有校验脚本，WebView 执行脚本后得到真实标题或简介
- **THEN** 使用 WebView 提取的结果生成卡片

#### Scenario: 兜底超时或仍无内容
- **WHEN** WebView 在 8 秒内未得到标题与简介
- **THEN** 不生成卡片，消息保持链接原文

### Requirement: 发送即时与卡片异步回写

发送包含链接的消息时，客户端 SHALL 先保存并展示消息，MUST NOT 等待链接抓取完成。抓取成功后 SHALL 把卡片回写到同一条消息并持久化，界面以同一条气泡更新，MUST NOT 新增重复消息。抓取失败 MUST 保持消息原文且不打断发送。

#### Scenario: 发送不等待抓取
- **WHEN** 用户发送一条包含链接的消息
- **THEN** 消息立即出现在对话中
- **AND** 卡片在抓取完成后原地出现

#### Scenario: 抓取失败
- **WHEN** 链接在两轮抓取后仍无有效内容
- **THEN** 消息保持链接原文，不显示错误提示

#### Scenario: 回写前消息已删除
- **WHEN** 卡片抓取完成前用户删除了该消息
- **THEN** 不写入卡片，也不恢复已删除消息

### Requirement: 抓取时机与避免重复请求

链接卡片 SHALL 只在消息发送或编辑时触发抓取；MUST NOT 在对话展示、切换会话、滚动或应用重启时重新请求。编辑后链接未变化时 SHALL 复用已有卡片，链接变化时 SHALL 重新抓取并替换，正文不再包含链接时 SHALL 清除卡片。异步返回的卡片 MUST 只回写到正文仍包含该链接的未删除消息。

#### Scenario: 展示已有消息不请求
- **WHEN** 用户打开或切换到一个已经包含链接卡片的对话
- **THEN** 客户端不发起任何新的链接抓取请求

#### Scenario: 编辑后链接未变
- **WHEN** 用户编辑消息文字但保留同一个链接
- **THEN** 沿用已有卡片，不重复抓取

#### Scenario: 编辑为新链接
- **WHEN** 用户把消息中的链接改成另一个地址
- **THEN** 重新抓取并把卡片替换为新链接的标题与简介

#### Scenario: 编辑去掉链接
- **WHEN** 用户编辑消息并删除其中唯一的链接
- **THEN** 清除该消息的链接卡片，只显示正文

### Requirement: WebView 兜底的安全与隐私边界

WebView 兜底加载第三方页面并执行其脚本时，客户端 MUST 禁止页面访问应用私有文件与 Content Provider，MUST 使用最严格的混合内容策略，MUST 仅在抓取期间存在并在完成后销毁。README MUST 说明链接预览可能在本机执行第三方页面脚本。

#### Scenario: 页面尝试访问本地文件
- **WHEN** 被加载页面的脚本尝试读取本地文件或 Content 地址
- **THEN** WebView 拒绝该访问，抓取按失败处理

#### Scenario: 抓取结束
- **WHEN** WebView 抓取成功、失败或超时
- **THEN** 停止加载并销毁该 WebView 实例
