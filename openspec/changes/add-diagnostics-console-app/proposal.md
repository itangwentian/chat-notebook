# Proposal

## Why

服务端已有 `GET /v1/admin/diagnostics` 聚合维测接口（账户、最近活跃时间、来源 IP、App 版本、设备型号与会话明细），但没有任何可视化入口。运维目前只能登录服务器用 curl 拉 JSON，手机上无法随时查看，排查版本兼容与活跃度问题仍然低效。需要一个打开即用的安卓维测工具，把这几项数据实时呈现出来。

## What Changes

- 在 `server/diagnostics-android/` 新增独立的 Android 工程（Kotlin + Compose + Material 3），产出可安装的 APK；该工程不加入仓库根目录 `settings.gradle.kts`，与现有客户端工程、服务端构建互不影响。
- 首次打开进入配置页，填写服务地址与管理员令牌；配置保存后再次打开直接进入实时看板，无需重复输入。
- 看板每 5 秒自动拉取一次 `/v1/admin/diagnostics`，仅在前台可见时轮询，页面显示最后更新时间与刷新状态。
- 看板分区展示三类数据：
  - 账户与活跃概况：账户总数、启用/停用数、在线设备/会话数、近 5 分钟活跃账户数、按最近活跃排序的账户列表。
  - 版本与设备分布：App 版本分布、设备型号分布、平台分布。
  - IP 与会话明细：每个账户的最近活跃时间、来源 IP、App 版本、设备型号及会话/设备明细。
- 管理员令牌使用 Android Keystore AES/GCM 加密后保存在应用私有存储，不写入明文；服务地址仅接受 `https`。
- 认证沿用服务端现有 `ADMIN_TOKEN` 请求头方案，不引入私钥签名或账户身份认证。
- 明确错误反馈：令牌无效（401）、端点未启用（404）、网络失败分别提示，并保留上一次成功数据。
- 服务端不改协议、不改代码；仅依赖已部署的诊断端点与 `ADMIN_TOKEN` 配置。

## Capabilities

### New Capabilities

- `diagnostics-console`: 独立安卓维测看板的配置、自动刷新、数据分区展示、错误反馈与凭据安全存储行为。

### Modified Capabilities

无。服务端 `server-diagnostics` 能力保持不变。

## Impact

- 新增代码：`server/diagnostics-android/`（独立 Gradle 工程、Compose 界面、OkHttp 拉取、Keystore 凭据存储、单元测试）。
- 构建：使用仓库根目录的 Gradle Wrapper 以 `-p server/diagnostics-android` 构建，不修改根工程与 `:app` 模块；根 Android 工程仍可独立构建。
- 运行前提：服务端已部署并配置 `ADMIN_TOKEN`，手机可访问该 HTTPS 地址。
- 无数据库、协议或客户端同步行为变更；不涉及既有客户端与服务端测试。