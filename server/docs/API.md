# Chat Notebook 云同步服务端 API

所有接口只接受 `application/json`（UTF-8）。成功响应也是 JSON；写接口成功返回 2xx 与 JSON 或空体。

## 约定

- 基础路径：`https://<你的域名>`
- 身份：客户端自行生成 P-256（secp256r1）密钥对，服务端只保存公钥，不接收邮箱、密码或私钥。
- 认证：除注册、挑战、登录与刷新外，均需 `Authorization: Bearer <accessToken>`
- 错误响应统一为：

```json
{ "code": "invalid_signature", "message": "签名校验失败" }
```

- 限流响应为 `429`，并带 `Retry-After` 秒数
- 会话不存在或不属于当前账户统一返回 `404 not_found`
- 服务端不记录完整 accountId、nonce、签名、令牌或笔记正文；日志只保留路径、状态码与耗时

## 密钥与账户标识

- 客户端公钥导出为 **SPKI DER**，再做 **Base64URL** 编码。
- `accountId = SHA-256(SPKI DER)` 的小写十六进制，固定 64 个字符。
- 私钥只保存在客户端；服务端无法恢复或代签。

## 健康检查

### `GET /healthz`

```json
{ "status": "ok" }
```

## 认证

### `POST /v1/auth/register`

```json
{ "publicKey": "SPKI DER 的 Base64URL", "deviceName": "Pixel 8", "platform": "android" }
```

- 新账户：`200 { "accountId": "<64 位十六进制>", "created": true }`
- 相同公钥幂等：`200 { "accountId": "...", "created": false }`
- 不签发令牌，注册后需走挑战/登录
- 非法 Base64URL / DER / 非 P-256：`400 invalid_payload`
- 按来源 IP 限流：`429 rate_limited`

### `POST /v1/auth/challenge`

```json
{ "accountId": "<64 位十六进制>", "purpose": "login" }
```

`purpose` 可省略，默认 `login`；删除账户前需传 `delete_account`。

- `200`

```json
{ "challengeId": "16 字节随机 Base64URL", "nonce": "32 字节随机 Base64URL", "expiresAt": 1700000120000 }
```

- 默认 120 秒有效，单次使用；服务端只保存 nonce 的 SHA-256
- 账户不存在：`404 account_not_found`
- 格式错误：`400 invalid_payload`
- 限流：`429 rate_limited`（按 IP 与账户分别计数）

### `POST /v1/auth/login`

```json
{
  "challengeId": "...",
  "signature": "ECDSA SHA-256 DER 的 Base64URL",
  "deviceName": "Pixel 8",
  "platform": "android"
}
```

签名原文严格为：

```text
chat-notebook-auth-v1:<challengeId>:<nonce>
```

使用 P-256 私钥做 ECDSA（SHA-256，DER 编码）签名。服务端以 `crypto.verify('sha256', message, { key, dsaEncoding: 'der' }, signature)` 校验。

- `200`

```json
{
  "accessToken": "...",
  "refreshToken": "...",
  "expiresIn": 900,
  "accountId": "<64 位十六进制>",
  "sessionId": "..."
}
```

- 挑战过期/未知：`401 challenge_expired`
- 挑战已使用：`401 challenge_used`
- 签名错误：`401 invalid_signature`（不泄露校验细节）
- 账户不存在：`404 account_not_found`
- 连续签名失败默认 5 次锁定 15 分钟：`429 rate_limited` + `Retry-After`；成功登录清零
- 停用账户：`403 account_disabled`

### `POST /v1/auth/refresh`

```json
{ "refreshToken": "...", "signature": "ECDSA SHA-256 DER 的 Base64URL" }
```

签名原文严格为：

```text
chat-notebook-refresh-v1:<refreshToken>
```

- `200` 返回新的 `accessToken` / `refreshToken` / `expiresIn` / `accountId` / `sessionId`
- 每次刷新都轮换刷新令牌，旧令牌立即失效
- 提交已使用的刷新令牌视为重放：吊销该 `refresh_family_id` 的全部会话、访问令牌与刷新令牌，返回 `401 token_reused`
- 签名错误：`401 invalid_signature`
- 令牌未知/已吊销：`401 token_invalid`
- 已过期：`401 token_expired`

### `POST /v1/auth/logout`

需要访问令牌，`204`。当前会话及其访问/刷新令牌立即失效。

## 会话与账户

### `GET /v1/sessions`

返回会话数组：

```json
[
  {
    "id": "...",
    "deviceName": "Pixel 8",
    "platform": "android",
    "createdAt": 1700000000000,
    "lastActiveAt": 1700000000000,
    "current": true
  }
]
```

### `DELETE /v1/sessions/:id`

吊销指定会话，`204`。只能吊销本账户会话；吊销后该会话的访问与刷新令牌立即失效。

### `GET /v1/account`

```json
{
  "accountId": "1234abcd…90abcdef",
  "createdAt": 1700000000000,
  "usageBytes": 20480,
  "quotas": {
    "accountBytes": 52428800,
    "conversationBytes": 1048576,
    "conversations": 500,
    "manifestBytes": 2097152
  },
  "activeSessions": 2
}
```

`accountId` 只展示前 8 位与后 8 位；响应不包含邮箱。

### `DELETE /v1/account`

需要访问令牌，并额外提供新的挑战签名：

```text
x-challenge-id: <delete_account 挑战 ID>
x-challenge-signature: <Base64URL 签名>
```

签名原文严格为：

```text
chat-notebook-delete-account-v1:<challengeId>:<nonce>
```

获取挑战时使用 `POST /v1/auth/challenge`，body 传 `{ "accountId": "...", "purpose": "delete_account" }`。

- `204`：删除账户、挑战、会话、全部令牌与全部笔记
- 同一公钥可重新注册为空的账户
- 缺少挑战签名：`428 precondition_required`，数据保持不变
- 签名错误：`401 invalid_signature`，数据保持不变

## 助记词恢复（仅客户端使用）

客户端在创建身份时生成 **12 个英文 BIP39 助记词**，由助记词确定性派生 P-256 密钥对；新设备输入同一组助记词即可得到相同 `accountId` 并重新挑战登录。服务端**不上传、不解析、不保存**助记词、私钥或由它们派生的任何备份材料。

- 助记词与本机私钥丢失后，服务端不提供任何绕过签名的找回途径
- 客户端应提示用户按顺序离线抄写，避免截图或发送给他人

## 云同步

同步数据只包含会话文字 JSON；服务端不提供任何附件上传或下载接口。

单条 PUT 和批量提交共用消息兼容规则：消息字段无效（未知字段、类型或取值不合法等）时，仅跳过该消息及其关联的新编辑、引用等记录，其他消息继续同步；某个会话出现消息级错误不影响其他会话。如果被跳过的消息在云端已有同 ID 版本，保留原版本及已有的关联数据。包含被跳过消息的提交不更新整理文档。未知会话字段、非法会话标识或时间戳、摘要错误和配额超限仍按原规则拒绝。

发生部分写入时，响应中的 `entry.digest` 对应实际保存的内容，不是客户端提交的完整 JSON 摘要。其他设备看到独立的服务端版本计数；发起上传的登录会话看到落后于本地完整版本的版本向量，从而不会把部分版本覆盖回本机。内容未改变的重试不会推进版本。

### `GET /v1/sync/manifest`

```json
{
  "protocol": 4,
  "conversations": [
    { "id": "conv-1", "digest": "64位十六进制", "versions": { "device-a": 2 }, "author": "device-a" }
  ]
}
```

- 删除墓碑的 `digest` 为 `null`
- 条目只包含 `id`、`digest`、`versions`、`author` 四个字段
- 清单超过上限：`413 manifest_too_large`

### `GET /v1/sync/notes/:id`

返回该会话的原始 JSON 字节，并带响应头：

- `ETag: "<digest>"`
- `X-Sync-Digest: <digest>`
- `X-Sync-Versions: {...}`
- `X-Sync-Author: <author>`

不存在：`404 not_found`。

### `PUT /v1/sync/notes/:id`

请求体必须是客户端计算摘要时的规范 JSON 原始字节。必需请求头：

| 头 | 说明 |
| --- | --- |
| `Content-Type: application/json` | 固定 |
| `X-Sync-Digest` | 请求体原始字节的 SHA-256（64 位小写十六进制） |
| `X-Sync-Versions` | 版本向量 JSON，例如 `{"device-a":2}`，非空且值 > 0 |
| `X-Sync-Author` | 本次提交作者，必须包含在版本向量中 |
| `If-None-Match: *` | 仅新建时使用，已有记录返回 409 |
| `If-Match: <digest>` | 更新时基于的云端摘要 |
| `If-Match: null` | 新建或从墓碑恢复 |

成功返回：

```json
{
  "entry": { "id": "conv-1", "digest": "...", "versions": { "device-a": 2 }, "author": "device-a" }
}
```

错误：

- `400 digest_mismatch`：摘要与请求体不一致
- `400 invalid_payload`：结构、字段、版本或标识不合法
- `409 conflict`：基线版本已变化，响应体带当前 `entry`，客户端应先合并后重试
- `413 quota_exceeded`：单会话或账户超限
- `415 unsupported_media_type`：非 JSON 请求
- `503 disk_full`：服务器磁盘水位过低，暂停写入
- `429 rate_limited`：写请求或字节速率超限

### `DELETE /v1/sync/notes/:id`

必需请求头：

- `If-Match: <当前 digest>`（必须提供基线摘要）
- `X-Sync-Versions`、`X-Sync-Author`

成功返回删除墓碑条目（`digest` 为 `null`）。墓碑保留 30 天后自动回收。

## 错误码速查

| 状态 | code | 含义 |
| --- | --- | --- |
| 400 | `invalid_payload` | 参数、公钥或结构不合法 |
| 400 | `digest_mismatch` | 摘要与请求体不一致 |
| 401 | `unauthorized` | 缺少或失效的访问令牌 |
| 401 | `challenge_expired` | 挑战不存在或已过期 |
| 401 | `challenge_used` | 挑战已被使用 |
| 401 | `invalid_signature` | 签名校验失败 |
| 401 | `token_invalid` | 刷新令牌未知或已吊销 |
| 401 | `token_expired` | 访问/刷新令牌过期 |
| 401 | `token_reused` | 刷新令牌重放，会话族已被吊销 |
| 403 | `account_disabled` | 账户被停用 |
| 403 | `https_required` | 未使用 HTTPS |
| 403 | `captcha_required` | 需要人机验证 |
| 403 | `quota_exceeded` | 超过配额 |
| 404 | `account_not_found` | 账户不存在 |
| 404 | `not_found` | 资源不存在或不属于当前账户 |
| 409 | `conflict` | 版本冲突，客户端合并后重试 |
| 413 | `payload_too_large` / `manifest_too_large` | 请求体或清单过大 |
| 415 | `unsupported_media_type` | 只接受 JSON |
| 428 | `precondition_required` | 缺少 `If-Match` 或删除账户挑战签名 |
| 429 | `rate_limited` | 触发限流或登录锁定 |
| 503 | `disk_full` | 磁盘水位过低 |
