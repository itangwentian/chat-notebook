# server-localization Specification

## Purpose

让服务端根据请求声明的语言输出本地化的 API 错误消息与公开访客页界面文案，在保持既有 HTTP 响应结构兼容的前提下支持中文、英文、日文并默认回退英文。

## Requirements

### Requirement: 请求语言协商与回退

服务端 SHALL 按 `Accept-Language` 请求头协商输出语言：中文（`zh`、`zh-CN`、`zh-Hans` 等）使用中文，日语使用日文，英语与其他受支持语言使用英文。请求头缺失时 SHALL 使用中文以兼容未声明语言的旧客户端；请求头存在但不属于中、英、日时 SHALL 回退英文。

#### Scenario: 英文请求
- **WHEN** 客户端请求携带 `Accept-Language: en-US`
- **THEN** 服务端返回英文消息

#### Scenario: 日文请求
- **WHEN** 客户端请求携带 `Accept-Language: ja-JP`
- **THEN** 服务端返回日文消息

#### Scenario: 不支持的语言
- **WHEN** 客户端请求携带 `Accept-Language: fr-FR`
- **THEN** 服务端返回英文消息

#### Scenario: 旧客户端未携带语言头
- **WHEN** 请求不包含 `Accept-Language`
- **THEN** 服务端保持原有中文消息，响应结构与状态码不变

### Requirement: API 错误消息本地化

API 错误响应 SHALL 保持 `{ code, message, ...extra }` 结构，HTTP 状态码与 `code` 取值 MUST NOT 因语言变化；`message` SHALL 按协商语言输出对应译文。服务端内部日志 SHALL 保留可诊断的详细信息，不受界面语言影响。

#### Scenario: 英文客户端触发参数错误
- **WHEN** 英文请求提交非法载荷
- **THEN** 响应仍为原状态码与 `code`，`message` 为英文说明

#### Scenario: 日文客户端触发分享冲突
- **WHEN** 日文请求对已有分享链接的对话再次创建分享
- **THEN** 响应为 `share_exists` 与日文提示

#### Scenario: 错误码不随语言变化
- **WHEN** 同一非法请求分别以中文和英文发送
- **THEN** 两次响应的 HTTP 状态码与 `code` 相同，仅 `message` 语言不同

### Requirement: 访客页界面文案按语言输出

公开访客页 SHALL 根据 `Accept-Language` 输出版面语言，包括 `<html lang>`、日期分组、引用缺失提示、默认标题与不可访问页提示。消息正文、用户标题与引用原文 MUST NOT 被机器翻译。日期分组 SHALL 使用与该语言下应用分享预览一致的日期格式。

#### Scenario: 英文访客打开分享页
- **WHEN** 浏览器以 `Accept-Language: en-US` 打开有效分享链接
- **THEN** 页面 `lang` 为英文，日期分组使用英文日期格式，引用缺失提示为英文

#### Scenario: 日文访客打开已停止的分享
- **WHEN** 浏览器以 `Accept-Language: ja-JP` 打开已停止分享的链接
- **THEN** 不可访问页显示日文提示

#### Scenario: 访客页内容不翻译
- **WHEN** 中文对话被英文访客打开
- **THEN** 消息正文与对话标题保持原始中文，仅界面文案与日期格式为英文

### Requirement: 客户端声明当前界面语言

客户端在与云同步服务端通信时 SHALL 通过 `Accept-Language` 声明当前界面语言（中文、英文或日文）。语言声明 SHALL 随系统语言变化更新，且 MUST NOT 影响同步载荷或被持久化到用户数据。

#### Scenario: 英文客户端请求服务端
- **WHEN** 英文系统下客户端发起同步请求
- **THEN** 请求携带英文 `Accept-Language`，服务端错误消息为英文

#### Scenario: 语言声明不进入同步数据
- **WHEN** 客户端在不同系统语言下同步同一对话
- **THEN** 同步载荷与内容校验和保持一致，语言头仅存在于 HTTP 请求头
