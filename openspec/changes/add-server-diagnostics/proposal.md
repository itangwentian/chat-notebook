# Proposal

## Why

云端同步服务端上线后，运维只能看到进程状态与日志，无法直接回答「有多少用户在用、用的是哪个 App 版本、哪类设备、最近一次活跃是什么时候、来自哪个 IP」。缺少这些信息时，兼容性排查（例如新客户端请求头、分享页问题）只能依赖用户自行描述，定位成本高。

## What Changes

- 会话（`sessions`）新增 `last_ip`、`app_version`、`device_model` 三个可空字段，分别记录最近一次请求来源 IP、客户端上报的 App 版本与设备型号。
- 客户端每次请求统一附加 `X-App-Version`（`BuildConfig.VERSION_NAME`）与 `X-Device-Model`（`Build.MODEL`）请求头。
- 服务端在登录、刷新令牌与每次鉴权时采集上述信息，使用 `COALESCE` 更新，避免缺失字段把已有值覆盖为空。
- 新增只读管理员端点 `GET /v1/admin/diagnostics`：按账户聚合所有用户的最近活跃时间、IP、App 版本、设备型号与会话明细。端点由环境变量 `ADMIN_TOKEN` 保护；未配置时端点表现为不存在（404），令牌错误返回 401，响应禁止缓存。
- 采集字段只用于维测，不记录笔记正文、令牌或签名；请求头值截断到 64 字符。

## Capabilities

### New Capabilities

- `server-diagnostics`: 服务端用户活跃与设备信息采集，以及仅运维可访问的聚合诊断端点。

### Modified Capabilities

无。

## Impact

- 服务端 `server/`：`db.ts` 新增迁移 v5（`last_ip`、`app_version`）与 v6（`device_model`）；`auth.ts` 扩展登录/刷新/鉴权入参与 `diagnostics()` 聚合；`app.ts` 新增请求头解析、常量时间令牌比较与 `/v1/admin/diagnostics` 路由；`config.ts` 增加可选 `ADMIN_TOKEN`；新增诊断与迁移测试。
- Android `app/`：新增 `ClientInfoInterceptor` 统一附加两个请求头；不影响既有同步协议与本地存储。
- 部署：`/etc/chat-notebook/server.env` 增加 `ADMIN_TOKEN` 后重启服务即可启用；未配置时端点不可用，不影响既有功能。
- 无破坏性变更；旧客户端不发送请求头时对应字段保持为空。