# Tasks

## 1. 数据模型与顺序工具

- [x] 1.1 在 `SessionRecord` 与 `SyncConversation` 增加可选的 `messageOrder`（默认空、默认不序列化），并补齐双向映射；用序列化单测验证空顺序不写出字段、非空顺序可往返（`gradlew.bat testDebugUnitTest --tests "*Snapshot*" --tests "*Sync*"`）
- [x] 1.2 为 Room `SessionEntity` 增加 `messageOrderJson`，新增 `MIGRATION_10_11` 并更新 `toEntity()` / `toRecord()` 与会话读取映射；用迁移测试或 `assembleDebug` 验证旧库可升级、读写往返一致
- [x] 1.3 新增统一展示顺序纯函数（顺序映射 → 未命中按 `createdAt`、`id` 追加），覆盖空顺序、跨日期、重复 ID、缺失 ID 的单测

## 2. 排序持久化与状态

- [x] 2.1 在 `ChatSessionService` 新增 `reorderMessages(sessionId, orderedIds)`，校验 ID 属于会话、去重、刷新会话 `updatedAt` 并走既有原子保存；单测验证非法 ID 被忽略、文件与 Room 顺序一致
- [x] 2.2 在 `ChatRepository` 暴露排序方法，`ChatViewModel` 新增 `onReorderMessages(messageId, targetMessageId)` 并用统一顺序函数生成状态；单测验证排序后 `messages` 立即变化、重启加载后保持
- [x] 2.3 让新消息追加末尾，并让转发与合并选择按展示顺序排列；单测验证已排序会话新增消息位置与多选顺序

## 3. 气泡左滑与拖拽界面

- [x] 3.1 为消息气泡增加左滑露出 56dp 排序按钮的容器，同一时刻只露出一个，右滑/点击/滚动/多选时收起；Compose 测试验证露出与收回
- [x] 3.2 实现按住按钮拖动：跟手位移、插入指示线、上下边缘自动滚动、松手提交排序并清理状态；Compose 测试用触摸手势验证落位与状态恢复
- [x] 3.3 改造消息列表为「按展示顺序遍历、日期变化处插入标题」，移除按日期 `groupBy` 的强制分桶；Compose 测试验证跨日期拖动后标题位置与重复标题
- [x] 3.4 多选模式下禁用左滑与拖动，并验证拖动期间列表滚动、长按菜单与选中状态不受影响（Compose 测试）

## 4. 导出与分享

- [x] 4.1 让 `LocalSessionDocumentComposer` 与 `SessionDocumentService` 使用统一展示顺序，并更新去重取「展示顺序靠后一条」的逻辑；导出相关单测通过
- [x] 4.2 让分享预览与 `ChatSessionService` 生成的分享/同步消息数组使用统一顺序；单测验证预览顺序、日期标题与同步载荷顺序

## 5. 同步与服务端

- [x] 5.1 客户端同步映射与 `mergeConversations` 携带并采用较新会话的 `messageOrder`，未列出的新消息按时间追加；同步合并单测通过
- [x] 5.2 服务端 `CONVERSATION_KEYS` 接受 `messageOrder` 并校验为字符串数组，未知字段仍拒绝；`npm test` 覆盖合法与非法载荷
- [x] 5.3 服务端访客页按 `messageOrder` 排序后再渲染，未命中消息按时间追加；分享测试覆盖重复日期标题与链接卡片共存
- [x] 5.4 更新 `server/test/fixtures/contract-vectors.json` 增加带 `messageOrder` 的样例，并让客户端 `ContractVectorsTest` 覆盖；两端测试通过

## 6. 集成验证

- [x] 6.1 运行 `gradlew.bat testDebugUnitTest lintDebug assembleRelease`，确认构建与静态检查通过
- [x] 6.2 运行 `cd server; npm test; npm run build`，确认服务端测试与类型构建通过
- [x] 6.3 运行 `npx --yes @fission-ai/openspec@2.0.0 validate --all --strict --no-interactive`，确认变更与规格校验通过
- [ ] 6.4 在模拟器或真机验证：左滑露出按钮、按住拖动落位、松手恢复界面、离开重进顺序保持、导出与访客页顺序一致
  - 本条为部分完成，保留未勾选：设备上已覆盖左滑与拖动，导出文件与访客页顺序未在设备上手动核对。
  - 已在模拟器验证：左滑露出 56dp「拖动排序」按钮、右滑收起；同一天内向下拖动后顺序变化、松手后按钮收起；拖到另一个日期区域不产生移动；强制停止并重进后顺序与按天分组保持。
  - 旧数据中的跨天顺序在升级后自动规整为「11月14日 / 今天」各一个标题，不再出现重复日期标题。
  - 未在设备上手动核对导出文件；导出顺序由 `SessionDocumentServiceTest` 覆盖，访客页顺序已在生产服务端验收（见 `server/docs/deploy.md` 第 20 节）。

## 7. 同日拖动限制

- [x] 7.1 统一展示顺序改为「本地日期分组 → 同一天内顺序映射 → 未命中按时间追加」，跨天旧顺序自动规整；纯函数测试覆盖
- [x] 7.2 拖拽落点只接受与拖动气泡同一天的消息，跨天松手不提交；ViewModel 与 Compose 测试覆盖
- [x] 7.3 对话、导出、分享预览与访客页均按天分组，日期标题每天只出现一次；相关测试通过
- [x] 7.4 重跑 Android 单测/lint/Release 构建、服务端测试与构建、OpenSpec 校验

## Workflow follow-up

- 本变更已随 1.5.10 发布。
- 服务端已于 2026-12-06 部署并通过公网验收（见 `server/docs/deploy.md` 第 20 节）。
- 补齐 6.4 的导出文件与访客页设备核对后运行 `openspec validate message-drag-reorder --strict` 并归档本变更。