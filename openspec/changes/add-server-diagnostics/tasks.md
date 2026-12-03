# Tasks

## 1. 服务端存储与采集

- [x] 1.1 `server/src/db.ts` 新增迁移 v5（`sessions.last_ip`、`sessions.app_version`）与 v6（`sessions.device_model`）；更新迁移测试断言
- [x] 1.2 `server/src/auth.ts` 登录、刷新与 `authenticate` 接收请求元数据，使用 `COALESCE` 更新三项字段与最近活跃时间；`createSession` 写入初始值
- [x] 1.3 `server/src/app.ts` 解析 `X-App-Version`、`X-Device-Model`（trim + 截断 64）并在登录、刷新、鉴权时透传

## 2. 诊断端点

- [x] 2.1 `server/src/config.ts` 增加可选 `ADMIN_TOKEN`（16–256 字符）
- [x] 2.2 `server/src/auth.ts` 新增 `diagnostics()`：按账户聚合会话，优先取未吊销且最近活跃会话的代表值，按最近活跃降序输出
- [x] 2.3 `server/src/app.ts` 新增 `GET /v1/admin/diagnostics`：未配置令牌 404、令牌错误 401、成功 `cache-control: no-store`，使用常量时间比较
- [x] 2.4 新增 `server/test/diagnostics.test.ts` 覆盖未启用、缺失/错误令牌、正确令牌与登录后字段刷新；`npm run build && npm test` 全部通过

## 3. 客户端上报

- [x] 3.1 新增 `ClientInfoInterceptor`，为每个请求附加 `X-App-Version`（`BuildConfig.VERSION_NAME`）与 `X-Device-Model`（`Build.MODEL`），已存在时不覆盖
- [x] 3.2 在 `PersistentChatRepository` 的 OkHttpClient 注册该拦截器；`testDebugUnitTest` 与 `lintDebug` 通过

## 4. 部署与验收

- [x] 4.1 部署到 `182.255.89.21`，迁移 v5/v6 生效，服务 `active`；`/etc/chat-notebook/server.env` 配置 `ADMIN_TOKEN`
- [x] 4.2 线上验证：无令牌/错误令牌 401，正确令牌 200 且返回账户最近活跃时间、IP、App 版本与设备型号；旧客户端字段允许为空

## Workflow follow-up

- 发布包含请求头上报的客户端版本后，观察新会话是否正确记录版本与设备型号，再归档本变更并同步 `server-diagnostics` 到主 specs。