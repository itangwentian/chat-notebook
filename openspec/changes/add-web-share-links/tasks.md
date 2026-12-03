# Tasks

## 1. 服务端存储与分享服务

- [x] 1.1 在 `server/src/db.ts` 增加迁移 v4：`share_links` 表与 `idx_share_links_session` 索引；用 `npx vitest run test/migration.test.ts` 验证新旧库迁移通过
- [x] 1.2 新建 `server/src/share.ts`：token 生成、现行链接查询/创建/开关/换链、`deleteNote` 同事务撤销钩子与公开页面渲染（HTML 转义 + 格式映射 + 日期分组 + HH:mm）；用 `npx vitest run test/share.test.ts` 验证核心逻辑
- [x] 1.3 在 `server/src/sync.ts` 的 `deleteNote` 事务内撤销该会话全部分享链接，并用分享测试验证删除会话后链接永久 404

## 2. 服务端路由与配置

- [x] 2.1 在 `server/src/app.ts` 增加鉴权端点 `GET/POST /v1/share/:sessionId`、`POST /v1/share/:sessionId/enable`、`POST /v1/share/:sessionId/regenerate`（复用 requireAuth 与写入限流）；用 `npx vitest run test/share.test.ts` 验证各状态迁移与鉴权
- [x] 2.2 增加公开端点 `GET /share/:token`（校验 enabled/revoked/账户 active/会话未删除，按 IP 限流），URL 优先用 `PUBLIC_BASE_URL` 否则用请求 origin；用 `npx vitest run test/share.test.ts` 验证 404 与页面内容
- [x] 2.3 在 `server/src/config.ts` 增加 `RATE_SHARE_READ_IP_MINUTE`（默认 120）并接入公开端点限流；用 `npm run build && npm test` 验证构建与全量测试通过
- [x] 2.4 增加鉴权端点 `GET /v1/shares` 返回当前账户未撤销的分享列表（`sessionId` + `enabled`）；用 `npx vitest run test/share.test.ts` 验证列表只包含现行链接
- [x] 2.5 取消同步版本门槛：远端暂无内容时也允许开启、重新开启与重新生成链接，访客页按请求读取服务器最新同步版本；用 `npx vitest run test/share.test.ts` 验证未同步可开启、首次同步后自动可访问、更新同步后访客看到最新内容

## 3. 客户端数据层

- [x] 3.1 在 `CloudApi` 增加分享接口与响应类型（status/create/enable/regenerate），`HttpCloudApi` 实现、测试用内存实现；用 `:app:testDebugUnitTest --tests "com.chatnotebook.app.data.sync.CloudSyncManagerTest"` 验证编译与既有测试通过
- [x] 3.2 在 `CloudSyncScheduler` 暴露分享方法与 `fetchSyncedMessages(sessionId)`（经 `CloudApi.peer(token).note(id)` 解码为 `MessageRecord` 列表）；新增单元测试验证已删除消息被过滤
- [x] 3.3 在 `ChatRepository` 接口与 `PersistentChatRepository` 增加分享转发方法；用 `:app:testDebugUnitTest` 验证既有仓库测试通过

## 4. 客户端界面

- [x] 4.1 会话长按菜单在「删除」与「导出」之间插入「分享」（testTag `share_session_<id>`），`ChatActions` 增加 `onOpenSharePreview`；更新 `ChatScreenTest` 验证菜单顺序与入口始终存在
- [x] 4.2 新建 `SessionShareScreen`：标题 + 返回、状态说明区（尚未发布/分享中/已停止）、日期分组消息列表（复用并提升 `buildSegmentsText` 为 internal 共享函数）、底部按状态显示操作按钮；新增 Compose 测试验证渲染规则（格式、换行、不去重、无导出按钮、无附件）
- [x] 4.3 `ChatViewModel` 增加分享状态机与操作（openSharePreview/startShare/stopShare/reopenShare/regenerateShare/copyShareLink），打开预览不发起开启操作、已开启时拉取已同步版本、失败保留原状态；新增 `ChatViewModelTest` 覆盖状态迁移与失败路径
- [x] 4.4 `MainActivity` 增加分享预览页路由与确认对话框（停止提示语、换链提示语），复制链接写入系统剪贴板；用 `:app:testDebugUnitTest` 与 `:app:lintDebug` 验证全部通过
- [x] 4.5 对话列表在已开启分享的对话右侧显示超链接图标（testTag `shared_session_<id>`），抽屉打开与分享操作后按服务端状态刷新；用 `:app:testDebugUnitTest` 验证
- [x] 4.6 分享预览页不以同步状态禁用「开启分享」；未同步时提示「首次同步成功后访客可访问」；用 `:app:testDebugUnitTest` 验证

## 5. 集成校验

- [x] 5.1 运行 `:app:testDebugUnitTest`、`:app:lintDebug`、server 侧 `npm test`，确认无回归；按验收清单在模拟器/真机与浏览器复核：链接 A 开启→停止→重新开启仍为 A；分享中 A→B 后 B 可读、A 永久失效；停止后 B→C 则 C 仍不可读直到重新开启
- [x] 5.2 验证删除保护：删除对话后旧链接 404 且重新同步不复活；删除云端账户后链接不可访问

## Workflow follow-up

- 实现完成并通过验收后，归档本变更（`openspec archive`），并同步 `web-share-links` 与 `local-only-privacy` 到主 specs。
- 部署服务端新版本后再发布 Android 分享功能。
