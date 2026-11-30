# Design

## Context

见 `proposal.md` 的 Why。当前实现层面的约束：

- 服务端目录 `server/`（与客户端同仓库）已有 Fastify + SQLite 骨架与邮箱认证实现，但本变更改用密钥身份，邮箱相关表、密码哈希、SMTP 与邮件令牌全部移除，测试数据清空重建。
- 客户端 `D:\CODES\chat_notebook` 已有完整的局域网同步实现：`SyncLibrary.snapshot()` 产出 `SyncManifest`（会话标识、摘要、版本向量、作者、可用附件）、`differences()` 判定差异、`resolveConflict()` 做并集合并与删除冲突副本、`SyncAttachments` 以 SHA-256 校验并去重写入、`RecordRepository.applySyncRevisions()` 原子落盘。
- 客户端已声明 `INTERNET` 权限、使用 OkHttp 与 Kotlin Serialization，`usesCleartextTraffic=false`；设置页目前只有局域网同步面板（`SettingsScreen.kt` 调用 `LanSyncPanel`）。
- 客户端现有规范 `local-only-privacy` 要求不接入外部服务，需要在本变更实施时改为“默认本地优先 + 云同步显式选择加入”。
- 部署目标是自备 VPS（2 GB 内存 / 95 GB 磁盘，root SSH），适合轻量常驻服务与 SQLite，而不是需要独立数据库集群的方案。

## Goals / Non-Goals

**Goals:**

- 服务端作为“始终在线的一台对端设备”，复用客户端已验证的同步语义，使多设备最终收敛。
- 身份只依赖本机密钥：P-256 密钥对在设备生成，服务端只保存公钥；登录、刷新与删除账户都需私钥签名，服务端不保存密码、邮箱或明文私钥。
- 无需 SMTP、验证邮件与密码找回；账户创建、登录与多设备迁移不依赖任何第三方服务。
- 账户、挑战、会话、令牌、配额的实现足够小，能在 2 GB 机器上稳定运行并被单人运维。
- 客户端改造集中在同步通道、密钥管理与设置界面，不重写本地存储与合并逻辑。
- 默认关闭、显式告知、可退出可删数据，不破坏离线优先定位。

**Non-Goals:**

- 不做端到端加密（E2EE），不做服务器侧“零知识”存储。
- 不做网页管理后台、计费、分享协作、公开社交、iOS 客户端。
- 不做第三方登录、手机号注册、邮箱注册、密码登录、魔法链接或 TOTP 双因素。
- 不做密钥轮换、单账户多把身份密钥、社交恢复或服务端密钥托管；更换密钥意味着创建新账户。
- 不做“必须由官方 App 调用”的客户端来源强制校验（如强制 Play Integrity）；客户端来源不作为安全边界，服务端以签名、限流与配额防护。
- 不把服务端做成通用对象存储或文件网盘；只接受应用定义的会话文字结构，不接受图片、语音或其他二进制附件。
- 不改变现有局域网同步的用户可见行为，也不合并局域网与云端的设置入口。

## Decisions

### 1. 服务端技术栈：Node.js 22 + TypeScript + Fastify + SQLite

- Fastify 常驻内存低、内置 schema 校验与请求体上限，适合小机器；SQLite 以 WAL 模式存储账户、挑战、令牌、会话与笔记文字。
- 签名校验使用 Node 内置 `crypto`：P-256 / SHA-256 / ECDSA，不引入第三方密码库；移除 Argon2 与 Nodemailer 依赖。
- 附件字节不进入服务端：没有对象目录、没有流式上传接口、没有附件回收任务；所有写入都是有限大小的 JSON。
- 备选：Postgres（运维成本高，当前规模不需要）、S3/对象存储（本变更不需要）、Express（需要自行拼装校验与限流）。

### 2. 身份模型：P-256 公钥/私钥，挑战签名登录

- 密钥：客户端生成 P-256（`secp256r1`）密钥对。公钥以 SPKI DER 的 Base64URL 编码传输与存储；账户标识 `accountId` 为 `SHA-256(SPKI DER)` 的小写十六进制（64 字符），界面显示为前 8…后 8。服务端只保存 `public_key_spki` 与 `account_id`，不保存私钥、邮箱或密码。
- 注册：`POST /v1/auth/register` 提交公钥与可选设备信息。服务端计算 `accountId`，不存在则创建账户，已存在且公钥一致则幂等返回 `{accountId, created:false}`；注册不签发任何令牌。注册按来源 IP 限流。
- 挑战：`POST /v1/auth/challenge` 提交 `accountId`，服务端生成 16 字节 `challengeId` 与 32 字节随机 `nonce`，只保存 `nonce` 的 SHA-256，默认 120 秒有效、单次使用（任何一次登录尝试后即标记已用）。响应返回 `challengeId`、`nonce` 与 `expiresAt`。
- 登录：`POST /v1/auth/login` 提交 `{challengeId, signature, deviceName?, platform?}`。签名原文为 `chat-notebook-auth-v1:<challengeId>:<nonce>`，客户端用 `SHA256withECDSA` 生成 DER 签名并 Base64URL 编码；服务端用账户公钥验证，成功后签发访问令牌与刷新令牌。挑战过期、已使用、签名不匹配或账户不存在时统一按认证失败处理并计数。
- 访问令牌：32 字节随机值，默认 15 分钟，服务端只保存 SHA-256 哈希，与会话绑定。刷新令牌：32 字节随机值，默认 30 天，每次刷新轮换；刷新请求 `POST /v1/auth/refresh` 必须同时提交刷新令牌与签名，签名原文为 `chat-notebook-refresh-v1:<refreshToken>`，服务端校验该会话所属公钥。旧刷新令牌被再次使用时吊销整个会话族。
- 删除账户：`DELETE /v1/account` 需要有效访问令牌，并额外提交新的挑战签名（请求头 `x-challenge-id` 与 `x-challenge-signature`，签名原文为 `chat-notebook-delete-account-v1:<challengeId>:<nonce>`），确保不是仅凭被盗访问令牌即可销毁数据。
- 恢复与多设备：客户端把私钥 PKCS#8 用用户口令加密为恢复文件（PBKDF2-SHA256 600,000 次 + AES-256-GCM，见第 5 节），二维码内容即该文件的 Base64URL。新设备导入恢复文件后即拥有同一身份，可分别登录形成独立会话。服务端不托管、不转发恢复文件。
- 私钥丢失不可找回；恢复文件泄露等同于账户被盗。两者都在客户端与隐私说明中明确警告。
- 多设备共享同一把私钥时，吊销会话只能让该设备的令牌失效，持有私钥的设备仍可重新登录；这是“身份即密钥”的固有语义，文档需写明。
- 防爆破：对注册、挑战、登录与刷新按来源 IP 与 `accountId` 计数；连续 5 次签名失败锁定 15 分钟，成功登录后清零；超限返回 429 与 `Retry-After`。可在阈值后接入 CAPTCHA（配置项，默认关闭）。
- 日志与最小化：日志只允许出现 `accountId` 前 8 位或不可逆摘要；禁止记录 nonce、签名、令牌、恢复文件内容与请求体。
- 备选：Ed25519（Android Keystore 兼容性不如 P-256，且需额外编码处理）；RSA（密钥与签名更大）；账号密码（引入邮箱、SMTP 与撞库风险，已否决）；服务端托管密钥（违背自持身份目标，已否决）。

### 3. 同步协议：服务端只做“带前置条件的内容寻址存储”，合并仍在客户端

- 复用客户端现有算法：客户端拉取服务端清单，用同一个 `differences()` 计算差异，用 `resolveConflict()` 合并，再提交结果。服务端不实现合并，只校验并做乐观并发控制（CAS）。
- 提交以 `(baseDigest, baseVersions)` 为前置条件：一致则接受，不一致返回 409 与当前条目/内容；客户端合并后有限次（默认 3 次）重试。
- 为保证摘要可在服务端校验而不重写 JSON 规范化逻辑，客户端提交的请求体 MUST 是它计算摘要时使用的规范 JSON 原始字节；服务端直接对请求体计算 SHA-256 与声明的摘要比对，并额外做结构与限额校验。
- 云端清单只包含会话标识、摘要、版本向量、作者与删除状态，不包含附件列表；客户端收到引用本机不存在附件的会话时显示“媒体未同步”占位，不向服务端请求附件。
- 备选：服务端实现并集合并（需要在 TS 中重写全部合并规则，且要解析完整笔记，CPU 与一致性风险高）。

### 4. 服务端存储模型

- SQLite 表：
  - `accounts`：内部 id、`account_id`（唯一索引）、`public_key_spki`（唯一索引）、`status`、`usage_bytes`、`created_at`、`updated_at`。
  - `auth_challenges`：`id`、`account_id`、`purpose`（login / delete_account）、`nonce_hash`、`expires_at`、`used_at`、`created_at`；`nonce_hash` 建索引。
  - `sessions`：`id`、`account_id`、`device_name`、`platform`、`refresh_token_hash`、`refresh_family_id`、`last_active_at`、`revoked_at`、`created_at`。
  - `access_tokens`：`token_hash`、`session_id`、`account_id`、`expires_at`、`created_at`。
  - `conversations`：`account_id`、`session_id`（会话记录标识）、`digest`、`versions_json`、`author`、`deleted`、`payload`、`bytes`。
- 不建立 `email_tokens`、`passwords`、`attachments`、`invites` 或设备键相关表；设备信息并入 `sessions`。
- 一次提交在单个 SQLite 事务内更新 `conversations` 与 `accounts.usage_bytes`；任何校验失败整笔回滚。
- 会话记录删除用 `deleted=1`、`digest=null` 的墓碑表示，保留版本向量；墓碑默认保留 30 天后回收并扣减用量。
- 挑战 nonce 与刷新令牌都只存哈希；过期挑战与令牌由定时任务清理。
- 索引：`accounts.account_id` 唯一、`accounts.public_key_spki` 唯一；`conversations(account_id, session_id)` 唯一；`sessions(account_id, revoked_at)`；`auth_challenges(nonce_hash)`。

### 5. 客户端改造：密钥管理、恢复文件与 `SyncPeer`

- 在 `app/src/main/java/com/chatnotebook/app/data/sync/` 增加 `SyncPeer` 接口：`manifest()`、`note(id)`、`commit(change)`，附件能力作为可选扩展；`LanSyncProtocol` 实现完整能力，行为不变并有回归测试。
- 新增 `HttpSyncPeer`（OkHttp + 现有 `syncJson` 序列化）与 `CloudSyncManager`：负责注册、挑战、登录、令牌轮换、前台与网络可用性触发、退避重试、用量与状态上报。HTTP 通道不实现附件上传。
- 密钥生成与存放：使用 `KeyPairGenerator`（EC / `secp256r1`）生成密钥对；私钥 PKCS#8 用 Android Keystore 中不可导出的 AES-256-GCM 密钥加密后写入应用私有偏好，公钥与 `accountId` 明文保存以便展示；不把私钥写入记录目录或普通偏好。
- 恢复文件格式（客户端定义，服务端不解析）：`{v:1, accountId, publicKey, kdf:"PBKDF2-SHA256", iterations:600000, salt, nonce, ciphertext}`，其中 `ciphertext` 为 AES-256-GCM 加密的私钥 PKCS#8，AAD 为 `accountId`；口令至少 12 个字符。二维码内容为恢复文件 JSON 的 Base64URL。导入时校验 `accountId == SHA-256(publicKey)`、公钥与解密私钥匹配，口令错误或校验失败必须拒绝。
- 令牌使用同一 Keystore 包裹密钥加密后存私有偏好，不写入普通文件；退出登录清除令牌但保留本机身份，删除本机身份或删除账户时才清除私钥。
- 本地状态继续使用 `SyncLibrary.snapshot()`、`SyncLibrary.receive()` 与 `SyncDirectoryState.revisions`；云端与局域网共用同一版本向量，`author` 使用本机同步设备标识。
- 云端同步忽略 `SyncManifest` 中的附件字段；含图片或语音的会话只同步文字，另一设备显示缺失媒体占位。
- 令牌失效、挑战过期、签名失败、账户被禁用、配额超限分别映射为稳定错误分类，供设置页展示与重试。

### 6. 客户端界面

- `SettingsScreen` 新增“云同步”面板（与局域网同步并列）：关闭态、首次开启告知页、未创建身份（创建身份 / 导入恢复文件）、已创建未登录（挑战签名登录 / 导出恢复文件）、已登录（掩码账户标识、服务器地址、最近同步、用量/配额、会话列表、手动同步、退出登录、删除账户）。
- 创建身份后立即提示备份：展示账户标识，并要求导出恢复文件或二维码；用户可跳过，但必须看到“私钥丢失无法找回”的明确警告。
- 导入恢复文件支持文件选择与二维码扫描，要求输入恢复口令；导入成功后可直接登录。
- 已登录面板提供吊销其他会话、导出恢复文件与删除账户入口；删除账户要求重新挑战签名并二次确认。
- 首次登录若服务端已有数据，默认合并；提供“仅上传本机”“仅下载服务器”入口，执行前二次确认。

### 7. 接口草案

- 认证：`POST /v1/auth/register`（幂等登记公钥）、`POST /v1/auth/challenge`（取 nonce）、`POST /v1/auth/login`（签名换令牌）、`POST /v1/auth/refresh`（刷新令牌 + 签名）、`POST /v1/auth/logout`。
- 会话：`GET /v1/sessions`、`DELETE /v1/sessions/:id`。
- 账户：`GET /v1/account`（`accountId`、创建时间、用量、配额、会话摘要）、`DELETE /v1/account`（携带新挑战签名）。
- 同步：`GET /v1/sync/manifest`、`GET /v1/sync/notes/:id`、`PUT /v1/sync/notes/:id`（`If-Match: <baseDigest>` 或 `If-None-Match: *`，携带版本向量与作者头）、`DELETE /v1/sync/notes/:id`。
- 错误统一为 `{ code, message, retryAfterSeconds?, usage? }`，稳定错误码包括 `invalid_signature`、`challenge_expired`、`challenge_used`、`account_not_found`、`token_invalid`、`token_expired`、`unauthorized`、`rate_limited`、`quota_exceeded`、`invalid_payload`、`digest_mismatch`、`conflict`、`disk_full`。

### 8. 防御与运维默认值

- 配额默认：账户文本总计 50 MB、单会话 JSON 1 MB、会话 500 个、清单 2 MB；均可通过环境变量调整。
- 认证限流默认：注册每 IP 每小时 5 次、每天 20 次；挑战每 IP 每分钟 30 次、每账户每分钟 10 次；登录连续失败 5 次锁定 15 分钟；刷新失败同样计数；超限返回 429 与 `Retry-After`。
- 写入限流默认：每账户每分钟 120 次写请求、每分钟 10 MB 写入字节；超限返回 429。
- 令牌与挑战：访问令牌 15 分钟、刷新令牌 30 天、挑战 120 秒；挑战与刷新令牌只存哈希，过期由定时任务清理。
- 其它：请求体上限、请求超时、仅 HTTPS、HSTS、信任代理配置、磁盘水位（默认剩余 <5 GB 停止新写入）、日志脱敏（只记 `accountId` 前 8 位、路径、状态码、耗时）、管理员命令 `admin usage|disable|delete <accountId>`。
- 部署：systemd 运行 Node（`--max-old-space-size=512`），nginx 或 Caddy 反向代理与 HTTPS；数据目录定期 `sqlite3 .backup`；部署文档写明证书、反向代理与备份恢复步骤，不再涉及 SMTP 与 SPF/DKIM/DMARC。

### 9. 并发与失败处理顺序

1. 确保访问令牌有效；过期则用刷新令牌 + 签名轮换。刷新失败（令牌失效、签名失败、会话被吊销）则重新走挑战登录。
2. 生成客户端清单，拉取服务端清单，计算差异。
3. 拉取需要的会话，经摘要校验后由 `SyncLibrary.receive()` 原子落盘。
4. 对并发冲突在本地合并，生成主版本与必要的删除冲突副本。
5. 逐条提交会话（CAS）。
6. 收到 409 时重新拉取当前条目、合并并重试；超过上限则保留本地状态并在设置页报告，下轮继续。
7. 更新同步状态与用量。

本地始终先落盘再推送；推送失败不会丢数据，下一轮会重试。

## Risks / Trade-offs

- [私钥或恢复文件丢失后账户永久不可用] → 创建身份后强制展示备份提示，提供恢复文件与二维码，并在隐私说明中反复警告；不提供服务端托管。
- [恢复文件泄露等同账户被盗] → 恢复文件必须口令加密（PBKDF2-SHA256 600k + AES-256-GCM），默认不上传、不进入日志；提示用户离线保管。
- [没有邮箱，无法发送安全通知] → 设置页提供会话/设备列表与手动吊销；文档说明本模型不发送邮件通知。
- [开放注册可能被批量创建空账户] → 按 IP 限流、账户配额、磁盘水位保护；后续可加 CAPTCHA 或工作量证明。
- [多设备共享私钥，吊销会话不能阻止重新登录] → 文档明确“身份即密钥”；需要彻底阻止时只能删除账户或更换身份。
- [挑战 nonce 被重放] → 32 字节随机、120 秒有效、单次使用、只存哈希，并按 IP/账户限流。
- [签名格式或编码两端不一致] → 固定使用 P-256 / SHA-256 / DER ECDSA / Base64URL，并增加跨端固定测试向量。
- [客户端来源无法可靠证明] → 不把“官方 App 限定”当作安全边界；以签名、限流、配额与服务端风控为主。
- [云端不备份图片/语音，跨设备会话缺少媒体] → 明确告知只同步文字；客户端显示缺失媒体占位，不阻塞会话打开。
- [服务器明文存储，运营者可读笔记] → 显式告知与首次确认；自建部署；文档写明不做 E2EE；后续可单独提案增加端到端加密。
- [服务端与客户端对“规范 JSON 摘要”理解不一致] → 用请求体原始字节校验摘要，服务端不重写序列化；协议版本号随客户端 `LAN_SYNC_VERSION` 升级；增加跨端固定测试向量。
- [并发提交导致反复冲突] → 单账户写请求串行化，CAS 只拒绝真正基于过期版本的提交，客户端依赖有限次重试。
- [SQLite 写锁竞争] → WAL、按账户串行写、事务短小；长期规模增长再评估迁移 Postgres。
- [客户端规范冲突（本地优先）] → 该变更实施时同步修改客户端 `local-only-privacy` 与隐私文档，默认关闭以保持既有行为。

## Migration Plan

1. 服务端改造：删除邮箱、密码、邮件令牌与 SMTP 相关代码与依赖；新增密钥身份表与接口；用新迁移重建数据库。当前线上只有测试数据，直接清空 `/var/lib/chat-notebook` 并重新初始化。
2. 部署并用脚本生成的 P-256 密钥完成注册、挑战、登录、同步闭环冒烟，确认日志不含私钥、nonce、签名或令牌。
3. 客户端以小版本发布云同步功能，默认关闭；未开启用户不产生任何云端请求。
4. 在两台真实设备上验证创建身份、导出恢复文件、导入登录、首次合并、并发编辑、断网重试、刷新轮换、配额与会话吊销。
5. 发布说明中写明服务器地址、公钥指纹账户、明文存储事实、“图片/语音不上传”以及“私钥/恢复文件丢失不可找回”的边界。
6. 回滚：停用服务或关闭注册即可；客户端可删除本机身份或删除账户，本地记录不受影响。服务端回滚需同时恢复旧数据库备份，旧版本不兼容新表结构。

## Open Questions

- 是否启用 CAPTCHA（如 Cloudflare Turnstile）或轻量工作量证明，以及触发阈值，在实施时按实际滥用情况决定。
- 恢复文件二维码的压缩方式与最大长度，需要在真实设备上验证扫码成功率。
- 是否在后续版本支持单账户多把设备密钥与密钥轮换，需要另行提案评估授权链与吊销语义。
- 恢复口令的最小长度与强度提示是否提高到 16 个字符，在客户端实施时按可用性测试确定。
- 是否在后续版本引入端到端加密，需要单独评估多设备密钥分发与恢复体验。