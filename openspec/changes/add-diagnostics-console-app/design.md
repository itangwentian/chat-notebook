# Design

## Context

服务端已提供 `GET /v1/admin/diagnostics`（见 `server/src/app.ts` 与 `server/src/auth.ts` 的 `diagnostics()`），响应为 `{ generatedAt, accounts[] }`，账户内含 `accountId`、`status`、`createdAt`、`lastActiveAt`、`lastIp`、`appVersion`、`deviceModel` 与 `sessions[]`；会话内含 `sessionId`、`deviceName`、`platform`、`deviceModel`、`lastIp`、`appVersion`、`lastActiveAt`、`createdAt`、`revoked`。端点依赖 `ADMIN_TOKEN`，未配置时 404、令牌错误时 401，响应 `cache-control: no-store`。

仓库根目录是现有客户端 Android 工程（`settings.gradle.kts` 仅包含 `:app`），`server/` 是独立的 Node.js 工程。本次不修改两端既有构建与协议，只新增一个独立安卓工程。

## Goals / Non-Goals

**Goals:**

- 在 `server/diagnostics-android/` 提供可独立构建、可安装的维测 APK。
- 打开即有实时数据：已配置时进入看板立刻刷新，前台每 5 秒轮询。
- 覆盖三类展示：账户活跃概况、版本/设备/平台分布、IP 与会话明细。
- 令牌安全落盘、仅 HTTPS、错误可读且不清空已有数据。

**Non-Goals:**

- 不新增或修改服务端接口、数据库与鉴权逻辑。
- 不实现写操作（停用账户、删除数据、吊销会话），看板只读。
- 不引入私钥签名或账户身份认证，认证沿用服务端 `ADMIN_TOKEN`；私钥仅保留给 APK 发布签名，与本工具访问服务端无关。
- 不提供应用商店发布签名、CI 流水线与多语言。
- 不做 TLS 证书固定、越狱/root 防护与离线缓存历史。

## Decisions

### 1. 工程形态：`server/` 下的独立单模块 Gradle 工程

- 位置 `server/diagnostics-android/`，自带 `settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`，根项目直接应用 `com.android.application`，不再嵌套 `:app` 子模块，减少文件数量。
- 不修改仓库根目录 `settings.gradle.kts`，因此根 Android 工程与 `server/` 的 npm 构建均不受影响。
- 构建复用根目录 Wrapper：`.\gradlew.bat -p server/diagnostics-android assembleDebug`。这样不必复制 `gradle-wrapper.jar`，版本与主工程一致（Gradle 8.10.2、AGP 8.8.2、Kotlin 2.1.21）。
- 备选方案：在根工程新增 `:diagnostics` 模块（会污染现有客户端工程、增加漏打包风险），或复制一份 Wrapper（重复 60KB 二进制），均不采用。

### 2. 技术栈与架构：Compose + ViewModel + Repository + Flow

- 单 Activity，Compose + Material 3；`DiagnosticsViewModel` 持有 `StateFlow<UiState>`，`DiagnosticsRepository` 负责 HTTP，`DiagnosticsMetrics` 以纯函数从 DTO 计算汇总。
- 依赖与主工程版本对齐：Compose BOM 2025.10.00、activity-compose 1.10.1、lifecycle-viewmodel-compose 2.9.2、coroutines 1.10.2、OkHttp 4.12.0、kotlinx-serialization-json 1.9.0。
- 不引入 Room、Hilt、Retrofit：数据不落库，单端点用 OkHttp 足够。

### 3. 轮询生命周期

- Activity 使用 `repeatOnLifecycle(Lifecycle.State.RESUMED)` 调用 `viewModel.startPolling()`，退出时 `stopPolling()`。
- ViewModel 内 `while (isActive) { refresh(); delay(5_000) }`，进入即刷新一次；异常不终止循环，下一轮继续。避免仅靠 `LaunchedEffect` 在配置变更时重复启动。

### 4. 网络与错误映射

- OkHttp 客户端超时：连接 10 秒、读取 15 秒；请求头 `X-Admin-Token`、`Accept: application/json`。
- JSON 解析使用 `Json { ignoreUnknownKeys = true }`，服务端加字段不会导致崩溃。
- 错误分类：HTTP 401 → 令牌无效；404 → 端点未启用（服务端未配置 `ADMIN_TOKEN`）；非 2xx → 服务异常（带状态码）；`IOException` → 网络异常。
- 失败时保留 `lastSuccess` 数据，仅更新错误提示；首次失败展示错误说明与重试按钮。

### 5. 聚合口径

- 在线会话：`revoked == false` 且 `now - lastActiveAt <= 120_000`，与 `server/src/auth.ts` 的 `ONLINE_TTL_MS` 保持一致。
- 近 5 分钟活跃账户：账户 `lastActiveAt` 在 300 秒内。
- 版本/型号/平台分布：只统计未吊销会话，空值归入「未知」。选择按会话而非按账户，是为了反映真实设备构成，同时避免已注销会话干扰。
- 账户标识展示前 8 位加省略标记，与 CLI 的掩码思路一致。

### 6. 配置与凭据存储

- `baseUrl` 不是秘密，明文存于应用私有 `SharedPreferences`；令牌使用 Android Keystore AES/GCM 加密后以 Base64(IV + ciphertext) 保存，实现方式与主工程 `KeystoreCredentialStore` 相同。
- 地址校验：去空白、必须以 `https://` 开头、可解析为 URI；保存时去掉末尾 `/`。清单设置 `usesCleartextTraffic="false"`。
- 配置页读取已保存状态：令牌输入框留空表示沿用旧值，显示「已保存」提示；输入新值则覆盖。提供「清除配置」返回首次配置状态。
- 不在任何日志、异常信息或界面中输出令牌明文与完整账户标识。

### 7. 测试策略

- JVM 单元测试：聚合口径（在线/近 5 分钟/分布未知归并/排序）、URL 校验、JSON 解析与错误映射。
- MockWebServer 测试仓储：200 正常、401、404、超时/IO 异常。
- Keystore 加解密依赖真机或仪器测试，规划阶段标记为人工验证项，不纳入 JVM 单测。

## Risks / Trade-offs

- [5 秒全量拉取在账户量大时增加服务端与流量开销] → 仅前台轮询、响应本身禁止缓存；后续如账户量增长，可加 `ETag`/增量参数，但需服务端配合，不在本次范围。
- [诊断端点无分页，账户极多时手机端渲染压力大] → 账户列表使用 `LazyColumn` 惰性渲染，会话明细仅展开时组合。
- [管理员令牌保存在手机，root 设备可解密] → 使用 Keystore 加密、禁止明文与日志；配置页以说明文字明确该保护仅为界面级，不承诺抗 root。
- [独立工程与主工程依赖版本可能漂移] → 版本显式写死在 `build.gradle.kts`，并在任务中要求 `lintDebug` 与 `assembleDebug` 验证。
- [诊断接口当前未归档进主 specs] → 本变更只消费既有行为，不改服务端；接口若调整需同步本工具，`ignoreUnknownKeys` 降低新增字段的影响。

## Migration Plan

1. 新增工程与源码，不改动根工程与服务端；先在本地用 `-p` 构建 debug APK。
2. 安装 APK，填写线上地址 `https://sync.cazdjbbx.cn:10443` 与服务器 `ADMIN_TOKEN`，验证 200、401、404 三种路径。
3. 回滚：卸载 APK 即可；仓库侧删除 `server/diagnostics-android/` 不影响任何既有构建。