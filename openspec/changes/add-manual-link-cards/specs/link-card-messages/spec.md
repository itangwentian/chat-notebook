# Spec Delta

## Purpose

让用户手动输入或分享的网页链接优先解析为带标题与简介的链接卡片；解析不到有效内容时保留链接原文。

## ADDED Requirements

### Requirement: 链接原文可点击打开

无法生成卡片而以原文展示超链接时，气泡正文中的 `http`/`https` 链接 SHALL 带有可点击样式（主色 + 下划线），点击后 SHALL 调用系统打开该链接；多选模式下 SHALL NOT 响应链接点击，以整条气泡的选中操作优先。链接末尾的句读标点 SHALL 不计入链接地址。

#### Scenario: 原文链接跳转
- **WHEN** 消息以原文形式包含 `https://example.com/a`，用户点击该链接
- **THEN** 系统以浏览器等外部应用打开 `https://example.com/a`

#### Scenario: 链接后紧跟中文标点
- **WHEN** 消息正文为「参考 https://example.com/a。后续」
- **THEN** 点击链接只打开 `https://example.com/a`，不包含句号

#### Scenario: 多选模式
- **WHEN** 用户处于多选模式并点击气泡中的链接
- **THEN** 切换该消息的选中状态，不打开链接

## MODIFIED Requirements

### Requirement: 链接卡片的判定

分享内容或用户手动发送的文字中包含 `http` 或 `https` 链接时，SHALL 取第一个链接生成链接卡片消息，并保留链接之外的说明文字作为气泡正文；手动发送仅在消息只含文字（非编辑、无附件）时解析卡片。没有任何网页链接或其他协议（如 `ftp`、`file`）不生成卡片。

#### Scenario: 仅分享一个链接
- **WHEN** 用户从浏览器分享一个 `https://` 开头的页面地址，没有其他文字
- **THEN** 当前对话新增一条链接卡片消息，而不是纯文字气泡

#### Scenario: 手动发送链接
- **WHEN** 用户在输入框粘贴一个 `https://` 链接并发送
- **THEN** 当前对话新增一条链接卡片消息，而不是纯文字气泡

#### Scenario: 文字中带链接
- **WHEN** 用户手动发送或分享「这篇文章不错 https://example.com/a」这样包含说明文字的内容
- **THEN** 生成链接卡片，并在卡片上方保留「这篇文章不错」等说明文字

#### Scenario: 分享内容包含多个链接
- **WHEN** 分享文字中先后出现两个网页链接
- **THEN** 以第一个链接生成卡片，不会为第二个链接重复生成卡片

#### Scenario: 非网页协议
- **WHEN** 分享内容是一个 `ftp://` 或 `file://` 地址
- **THEN** 按普通文字消息发送，不生成链接卡片

### Requirement: 链接卡片的标题、简介抓取与回退

生成链接卡片时应用 SHALL 请求该网页并读取页面标题、简介与站点名作为卡片内容与来源；简介 SHALL 优先取 Open Graph / Twitter / 普通 meta description，缺失时 SHALL 退回首段正文。请求 SHALL 使用短超时，页面未在响应头声明字符集时 SHALL 按 HTML 中的 `<meta charset>` 解码，避免中文标题与简介乱码。当请求失败、超时、响应非成功状态，或页面既没有标题也没有可用简介时，应用 MUST NOT 生成链接卡片，SHALL 保留用户发送的链接原文作为普通文字气泡显示。卡片标题与简介 SHALL 截断到合理长度，避免撑破气泡。

#### Scenario: 成功获取标题与简介
- **WHEN** 发送的链接可以访问且页面包含标题与 description
- **THEN** 卡片显示页面标题、简介与站点名

#### Scenario: 页面没有 meta 简介
- **WHEN** 页面只有标题和正文段落、没有 description 元信息
- **THEN** 卡片简介取首段正文的有效文字

#### Scenario: 中文站点只在 HTML 中声明字符集
- **WHEN** 响应头没有 charset，而页面内声明 `<meta charset="gbk">`
- **THEN** 按声明字符集解码，卡片标题与简介显示正确的中文

#### Scenario: 抓取超时
- **WHEN** 链接在超时时间内没有响应
- **THEN** 不生成卡片，消息以用户发送的链接原文正常显示并完成发送

#### Scenario: 页面没有标题与简介
- **WHEN** 页面可以访问，但既没有标题也没有可用的简介
- **THEN** 不生成卡片，消息以用户发送的链接原文正常显示

#### Scenario: 标题或简介过长
- **WHEN** 页面标题或简介超过卡片可展示的长度
- **THEN** 按上限截断，气泡布局不被撑破
