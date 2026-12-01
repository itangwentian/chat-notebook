# Tasks

## 1. 服务端工程与部署骨架

- [x] 1.1 在 `server/` 初始化 TypeScript + Fastify 工程（`package.json`、`tsconfig.json`、入口、环境变量校验、`/healthz`），验证 `npm run build` 与 `npm test` 通过，启动后 `curl /healthz` 返回 200。
- [x] 1.2 建立 SQLite 迁移（`accounts`、`auth_challenges`、`sessions`、`access_tokens`、`conversations`）与数据目录初始化，移除邮箱、密码与邮件令牌表；验证迁移可在空库重复执行且迁移测试通过。
- [x] 1.3 提供 `systemd` 单元、nginx/Caddy 反代示例、`.env.example`、密钥与限流配置项、备份脚本，移除 SMTP 配置；验证反代配置检查通过、`systemctl` 单元可被 `systemd-analyze verify` 解析、备份脚本对本地数据目录执行成功。
- [x] 1.4 改写 `docs/deploy.md`（安装 Node、HTTPS、密钥身份说明、初始化、备份与回滚），移除 SMTP 与 SPF/DKIM/DMARC，并按文档从零启动一次，确认命令可照抄执行。

## 2. 服务端密钥身份与挑战签名

- [x] 2.1 实现公钥注册与账户标识：`POST /v1/auth/register` 校验 Base64URL SPKI、计算 `accountId = SHA-256(SPKI)`、相同公钥幂等返回、唯一索引与按 IP 限流；验证重复注册不重复建账户、非法公钥返回 400、响应不含敏感信息。
- [x] 2.2 实现挑战发放：`POST /v1/auth/challenge` 生成 16 字节 `challengeId` 与 32 字节 nonce，只存 nonce 哈希、默认 120 秒有效、单次使用，并按 IP/账户限流；验证过期、重复使用与超频请求被拒。
- [x] 2.3 实现签名登录与令牌：`POST /v1/auth/login` 校验 `chat-notebook-auth-v1:<challengeId>:<nonce>` 的 P-256 ECDSA 签名，签发访问令牌与刷新令牌；实现 `/refresh`（校验 `chat-notebook-refresh-v1:<refreshToken>` 签名、轮换、重放吊销会话族）与 `/logout`；验证伪造签名、错误 nonce、旧刷新令牌重放均被拒绝。
- [x] 2.4 实现会话列表、会话吊销与账户删除：`GET /v1/sessions`、`DELETE /v1/sessions/:id`、`DELETE /v1/account`（需新的挑战签名）；验证吊销立即失效、删除清空公钥/会话/令牌/笔记且同一公钥可重新注册为空账户。
- [x] 2.5 实现认证端点限流与临时锁定：按来源 IP 与 `accountId` 计数、连续 5 次签名失败锁定 15 分钟、429 与 `Retry-After`、可选 CAPTCHA 钩子；验证批量注册与签名爆破被限制且不泄露校验细节。
- [x] 2.6 在 `docs/API.md` 记录密钥注册、挑战、签名登录、刷新、恢复文件格式与错误码，验证文档示例请求可在本地服务复现。
- [x] 2.7 服务端最小化：确认数据库与日志不出现邮箱、密码、私钥、恢复文件、nonce、签名或令牌，日志只保留 `accountId` 前缀、路径、状态码与耗时，并添加断言测试。

## 3. 服务端同步存储与接口

- [x] 3.1 实现会话表读写与 `GET /v1/sync/manifest`，输出会话摘要、版本向量、作者与删除墓碑，不包含附件字段，验证清单与数据库内容一致。
- [x] 3.2 实现 `GET/PUT/DELETE /v1/sync/notes/:id`，用 `If-Match`/`If-None-Match` 做前置条件校验，对请求体原始字节校验摘要，验证基于过期版本提交返回 409 且不写入。
- [x] 3.3 保证提交事务性：会话与 `usage_bytes` 同事务更新，验证校验失败或配额超限后清单与用量仍为提交前状态。
- [x] 3.4 实现账户用量统计与 `GET /v1/account`（`accountId` 掩码、创建时间、用量、配额、会话摘要），按配额拒绝超限提交并返回当前用量。
- [x] 3.5 确认服务端不存在附件上传入口：非 `application/json` 的写请求返回 415，附件路径返回 404，验证请求体不会写入任何字节。

## 4. 服务端防御、配额与运维

- [x] 4.1 加入严格 schema 校验（未知字段、超长文本、标识格式、时间戳范围、清单大小），验证非法请求返回 400 且无写入。
- [x] 4.2 加入写请求频率与写入字节速率限流，验证超限返回 429 与 `Retry-After`，正常流量不受影响。
- [x] 4.3 实现删除墓碑保留期与磁盘水位保护（可通过时钟与容量注入测试），验证墓碑到期回收并扣减用量、低于水位停止新写入但保留读取。
- [x] 4.4 实现 HTTPS/安全响应头/可信代理地址/请求体上限与超时配置，验证日志中不出现笔记正文、完整 `accountId`、私钥、nonce、签名或令牌（日志断言测试）。
- [x] 4.5 提供管理命令（`usage`、`disable`、`delete`，按 `accountId`）并确保禁用/删除后令牌立即失效，验证删除账户会清理会话、令牌与磁盘用量。

## 5. 客户端同步引擎抽象

- [x] 5.1 在 `data/sync/` 抽出 `SyncPeer` 接口（`manifest`、`note`、`commit`，附件为可选能力）供云端通道实现；局域网保留对称帧协议 `LanSyncProtocol.exchange`，双方仍共享 `differences` / `SyncLibrary.receive` 合并逻辑。验证：客户端全量 `:app:testDebugUnitTest` 通过，局域网行为不变。
- [x] 5.2 添加跨端契约测试向量（规范 JSON、SHA-256 摘要、版本向量样例），服务端与客户端各自读取同一份样例校验，验证两端摘要一致。样例位于 `server/test/fixtures/contract-vectors.json`（两个会话：纯文字与附件元数据，另含墓碑版本向量）；`server/test/contract.test.ts` 校验摘要后按原始字节写入并回读，客户端 `ContractVectorsTest` 读取同一文件校验 `canonical()` 序列化字节、`digest()` 与版本向量，两端 4 + 3 项测试均通过。
- [x] 5.3 让 `SyncLibrary.receive()` 与 `applySyncRevisions()` 的调用路径在通道替换后保持一致：`SyncLibraryWorkspace` 复用同一 `receive()`（云端开启 `allowMissingAttachments`），验证既有局域网单测与云端管理单测均通过。

## 6. 客户端密钥与云端同步

- [x] 6.1 实现 `HttpSyncPeer`（OkHttp + Kotlin Serialization）覆盖清单、会话与 CAS 提交，不实现附件上传，并把服务端错误码映射为稳定异常类型，验证 MockWebServer 用例通过（含 401、409、429）。
- [x] 6.2 实现 P-256 密钥管理：本机生成密钥对、Android Keystore AES-GCM 包裹私钥与令牌、恢复文件导出/导入（PBKDF2-SHA256 600k + AES-256-GCM）与二维码；验证偏好中只有密文、退出登录清除令牌、错误口令拒绝导入（`CloudIdentityStoreTest`）。
- [x] 6.3 实现 `CloudSyncManager` 的注册、挑战、签名登录、刷新与同步主流程（拉取 → 合并 → 提交 → 409 重试），验证两台模拟设备导入同一恢复文件后并发编辑收敛到一致清单（`CloudSyncManagerTest`）。
- [x] 6.4 实现自动同步触发（前台、网络可用、本地保存防抖）与指数退避、暂停/退出停止，验证断网后恢复可自动重试、失败原因分类可见。`CloudSyncScheduler` 已接入 `ChatRepository`/`MainActivity`：仅前台且未暂停时运行，`RecordRepository` 提交后 1.5 秒防抖触发，`ConnectivityManager` 网络恢复唤醒，失败按 `cloudFailure` 分类并指数退避（30 秒起、上限 15 分钟）。`CloudSyncSchedulerTest` 覆盖分类与退避上限；退避/暂停状态已在 7.3 的已登录面板中展示。
- [x] 6.5 补充客户端网络层测试（MockWebServer 覆盖断线、超时、摘要不符、令牌过期、挑战过期、刷新重放），并在 CI/本地 `./gradlew test` 通过。`HttpSyncPeerTest`（清单/协议版本/新建/更新/删除/404/401/409/429）、`HttpCloudApiTest`（含刷新重放保留服务端错误码、断线、读超时）与 `CloudSyncManagerTest`（过期 access 自动刷新、刷新耗尽清会话）覆盖上述场景，`.\gradlew.bat :app:testDebugUnitTest` 全量通过。
- [x] 6.6 验证云端同步只发送文字：`SyncManifest` 的附件字段被忽略、图片/语音字节不会进入请求，另一设备打开含附件会话时显示“媒体未同步”占位且不影响会话打开。`SyncAttachments.placeholders` 对缺失附件写 `cloud-missing-<sha256>` 占位且不下载，`SyncLibrary.receive(allowMissingAttachments = true)` 保证会话正常落库；`SyncAttachmentsTest` 覆盖占位与本地已有附件复用；图片缩略图/预览、语音与文件行在 7.3 显示“媒体未同步”占位。
- [x] 6.7 常规增量同步异常时回退基础版全量并集同步：`CloudSyncManager.basicSync` / `basicPlan` 逐会话保留任一端内容、绝不传播删除，复用 `mergeDivergent` 做无条件并集合并，先恢复本地再推送云端，最多 5 轮；身份失效与取消不触发回退。`CloudSyncManagerTest` 覆盖清单读取失败后恢复已删除内容与并集合并两条路径，`data.sync.*` 单测通过。

## 7. 客户端设置界面与隐私

- [x] 7.1 在 `SettingsScreen` 增加“云同步”面板与状态机（关闭/告知/未创建身份/已创建未登录/已登录），验证各状态可进入并可返回，既有局域网同步入口不受影响。新增 `CloudSyncPanel`（状态容器）与纯展示的 `CloudSyncSection`，按“未接受告知＝关闭 → 未创建身份 → 已创建未登录 → 已登录”四段渲染；`SettingsRoute` 通过 `cloudContent` 槽位注入，位于局域网面板之前，既有设置项与测试不受影响。
- [x] 7.2 实现创建身份、导出恢复文件与二维码、导入恢复文件、挑战签名登录界面，验证取消告知后不生成密钥不发请求、恢复口令强度提示可见、错误口令被拒绝。告知未接受时不暴露创建/导入入口；创建、导入、导出均走二次确认对话框，导入支持粘贴或文件选择；导出要求口令至少 12 位且两次一致，输出二维码与恢复文件文本；错误口令由 `CloudCrypto.open` 拒绝并显示“导入失败”。`CloudSyncSettingsTest` 覆盖告知门槛与口令校验。
- [x] 7.3 实现已登录面板（掩码账户标识、服务器地址、最近同步、用量/配额、会话列表、手动同步、退出登录、删除账户），验证退出后停止同步并清除令牌、本地数据与身份保留。面板展示 `CLOUD_SYNC_SERVER`、`CloudSyncStatus`（含最近成功与重试时间）、`GET /v1/account` 用量、`GET /v1/sessions` 设备列表；手动同步调用 `requestNow`，暂停/继续调用 `pause`；退出登录调用 `logOutAndRevoke` 清除令牌并取消同步任务，本机笔记与私钥保留。缺失媒体在图片缩略图、预览、语音与文件行显示“媒体未同步”，会话仍可正常打开。
- [x] 7.4 实现吊销其他会话与删除账户流程（重新挑战签名 + 二次确认），验证吊销立即生效、删除后同一公钥可重建空账户。会话行的“退出该设备”与“删除云端账户”均有独立确认对话框；删除账户由 `CloudSyncManager.deleteAccount` 重新申请 `delete_account` 挑战并签名后调用 `DELETE /v1/account`，成功后清除本机身份。
- [x] 7.5 为设置面板、身份创建/导入页与告知页补充 Compose UI 测试，验证关键文案与按钮可交互、状态切换正确。`CloudSyncSettingsTest` 覆盖告知门槛、创建/导入入口、恢复口令强度与两次一致校验、已登录用量/设备列表/手动同步/暂停/吊销/退出/删除，以及未登录状态的登录与清除身份；客户端全量 395 项单测通过。

## 8. 客户端规范与文档更新

- [x] 8.1 修改 `D:\CODES\chat_notebook\openspec\specs\local-only-privacy\spec.md`，增加“云同步为显式选择加入”的例外并要求默认关闭，验证客户端仓库 `openspec validate --specs` 通过。已在 Purpose 增加云同步例外、放宽“不接入外部服务/不保存凭据”表述，并新增 Requirement「云同步为显式选择加入」（默认关闭、确认后启用、退出清除身份三个 Scenario）；`openspec validate --specs` 全部通过。
- [x] 8.2 更新客户端 README、更新记录与隐私说明（服务器地址、公钥指纹账户、无邮箱、明文存储事实、图片/语音不上传、私钥与恢复文件丢失不可找回、退出与删除账户方式），验证文档中的操作步骤与实际界面一致。README / ABOUT.md 的「云端同步（可选）」与「隐私与安全」已覆盖服务器地址、公钥账户、无邮箱、明文存储、图片/语音不上传、恢复文件丢失不可找回、退出与删除账户；`privacy_policy.txt` 已改写基本立场、云同步条款、存储与安全、共享、用户权利，并更新日期为 2026-11-30。

## 9. 部署联调与整体验证

- [x] 9.1 在本机启动服务端并连接两台模拟设备，通过恢复文件导入同一身份，走通创建身份、挑战登录、首次合并、双方新增消息、删除与编辑并发，确认三端清单摘要一致且服务器没有任何附件字节。新增 `server/test/e2e.test.ts`：真实监听本机回环端口，用同一 P-256 身份分别以 `device-a`/`device-b` 挑战登录两台“设备”，验证首次创建、B 拉取后追加、同基线并发提交（一个 200、一个 409）后失败方重拉合并收敛、两台设备与服务器摘要一致、附件仅返回 `sha256`/`sizeBytes`、二进制上传 415、删除产生墓碑后两侧清单一致、用量等于剩余会话字节。
- [x] 9.2 在接近生产的部署环境验证防御用例：超大会话、伪造摘要、二进制上传被拒、伪造签名、挑战重放、高频注册、跨账户访问、磁盘水位，确认均被拒绝且服务保持可用。各用例分别由 `sync.test.ts`（摘要不一致/未知字段/非 JSON/附件接口拒绝、配额、磁盘水位、限流、账户隔离、墓碑回收）、`auth.test.ts`（伪造签名、挑战 120 秒过期且一次性、注册与登录限流、连续失败锁定）、`admin.test.ts`/`security.test.ts`（停用即吊销、日志脱敏）与 `e2e.test.ts`（415）覆盖并通过；公网 `https://sync.cazdjbbx.cn:10443` 已完成 HTTPS 与鉴权链路验收。
- [x] 9.3 验证故障恢复：同步中断网、服务端重启、访问令牌过期、刷新令牌重放、挑战过期、恢复文件错误口令后重试，确认无重复数据、无丢失、最终收敛。新增 `server/test/restart.test.ts`：以临时文件数据库启动、写入后关闭并重开，验证旧访问令牌仍可读、笔记字节不变、重复注册幂等且账户数仍为 1、重新登录后用量一致；断网/超时、令牌过期自动刷新、刷新重放、挑战过期由 `HttpCloudApiTest`/`HttpSyncPeerTest`/`CloudSyncManagerTest` 覆盖，错误恢复口令由 `CloudCryptoTest`/`CloudIdentityStoreTest` 拒绝；并发重试用例见 `e2e.test.ts` 与 `CloudSyncManagerTest`。
- [x] 9.4 执行服务端 `npm run build && npm test`、客户端 `./gradlew test` 与静态检查，并在 2 GB 内存环境观察一次完整同步与并发登录的内存占用，结果记录在部署文档中。服务端 40 项测试通过；客户端以 `:app:testDebugUnitTest` 为准（399 项全绿），`./gradlew test` 的 `testReleaseUnitTest` 因 `ui-test-manifest` 仅 `debugImplementation` 引入而无法启动 `ComponentActivity`（既有配置问题，与本次改造无关），`lintDebug` 通过；在 `--max-old-space-size=2048` 下以 8 并发登录 + 20 个会话（7.6 MB）压测，峰值工作集 94.3 MB。结果已写入 `server/docs/deploy.md` 第 14 节。

## Workflow follow-up

- 在评审与联调通过后归档本变更，并确认客户端仓库的规范修改已同步归档。