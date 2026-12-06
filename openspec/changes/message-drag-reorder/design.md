# Design

## Context

- 消息目前没有顺序字段：`MessageRecord` 只带 `createdAt` / `updatedAt`，展示、导出、分享与同步都按 `(createdAt, id)` 升序。
- 对话消息列表在 [ChatScreen.kt](file:///d:/CODES/chat_notebook/app/src/main/java/com/chatnotebook/app/ui/ChatScreen.kt) 内目前先用 `groupBy` 按日期分组，再按时间渲染；手动顺序只能在同一天内调整，日期分组本身保持固定。
- 会话持久化分为会话文件与 Room 索引：`SessionRecord` 在 [Snapshot.kt](file:///d:/CODES/chat_notebook/app/src/main/java/com/chatnotebook/app/data/Snapshot.kt)，`SessionEntity` 在 [RecordDatabase.kt](file:///d:/CODES/chat_notebook/app/src/main/java/com/chatnotebook/app/data/RecordDatabase.kt) 且数据库版本为 10。
- 同步 JSON 使用 `encodeDefaults = true`，但 `@EncodeDefault(NEVER)` 的字段在取默认值时不会写出，现有摘要与契约样例因此保持稳定。服务端 [sync.ts](file:///d:/CODES/chat_notebook/server/src/sync.ts) 用 `CONVERSATION_KEYS` 白名单拒绝未知会话字段。
- 访客页 [share.ts](file:///d:/CODES/chat_notebook/server/src/share.ts) 目前按 `createdAt`、`id` 排序后交给浏览器渲染日期标题；浏览器端再按访问者本地日期稳定分组。

## Goals / Non-Goals

**Goals:**

- 在不改动消息时间戳、提醒、引用和内容版本的前提下，为每个会话维护一份可持久化的消息展示顺序。
- 让对话内展示、转发/合并选择、导出、分享预览、访客页与两端同步使用同一顺序。
- 拖动排序仅在消息所属的本地日期内生效；日期标题每天只出现一次，避免跨天拖动造成时间与日期标题错位。
- 拖动交互在变高气泡、日期标题和自动滚动下仍能准确落位，并在松手后恢复普通界面。
- 旧文件、旧 Room 数据与未设置顺序的会话行为完全不变。

**Non-Goals:**

- 不做撤销/重做、拖拽动画编排或排序历史。
- 不把手动顺序做成逐条消息字段，也不修改 `createdAt`。
- 不改变消息内容、提醒、引用、分享生命周期与同步协议版本号。
- 不为访客页新增排序交互。

## Decisions

### 1. 用会话级 `messageOrder` 保存顺序，而不是逐条 `sortOrder`

`SessionRecord` 新增 `messageOrder: List<String>`，保存会话内消息 ID 的展示顺序。展示时先按本地日期分组，日期之间保持时间先后；同一天内建立 `id → index` 映射，消息按映射位置排序；不在列表中的消息（新发送、其他设备新增）在同一天内按 `(createdAt, id)` 追加到末尾。

选择理由：一次拖动只修改会话的一个字段，写入与同步都是原子操作，不需要给每条消息物化排序键或刷新 `updatedAt`；未知 ID 天然按时间追加，删除消息留在列表中也不会出错；按天分组保证消息时间、日期标题与展示位置始终一致。

考虑过的替代方案：
- 逐条 `sortOrder`：需要在首次拖动时给全部消息物化，处理中间插入与并发合并，冲突规则复杂。
- 重写 `createdAt`：会改变消息时间、日期分组与导出时间，违背「保留原时间」的约束。

### 2. 字段可选且默认不序列化

`SessionRecord` 与 `SyncConversation` 都声明 `@EncodeDefault(EncodeDefault.Mode.NEVER) val messageOrder: List<String> = emptyList()`，Room 用 `messageOrderJson`（空串表示无顺序）。这样旧会话文件、旧客户端载荷和现有摘要都不变；只有真正拖动过排序的会话才写出该字段。

### 3. 数据层与写入路径

- `SessionRecord` 增加字段，`SessionEntity` 增加 `messageOrderJson`，新增 `MIGRATION_10_11`：`ALTER TABLE sessions ADD COLUMN messageOrderJson TEXT NOT NULL DEFAULT ''`，并同步更新 `toEntity()` / `toRecord()` 与会话读取映射。
- 在会话服务（`ChatSessionService`）新增 `reorderMessages(sessionId, orderedIds)`：在会话锁内校验 ID 属于该会话、去重并只保留当前存在的消息，把完整顺序写回 `messageOrder`，刷新会话 `updatedAt`，再走既有「写入新 generation 文件 → 更新 Room」的原子保存路径。拖动结束只提交一次，不逐帧写盘。
- `ChatRepository` 暴露对应方法，`ChatViewModel` 提供 `onReorderMessages(messageId, targetMessageId)`，用当前展示顺序计算移动后的完整 ID 列表。

### 4. 统一的展示顺序工具

新增一个纯函数工具（如 `SessionMessageOrder`），输入消息列表与会话 `messageOrder`，输出展示顺序列表，规则固定为「本地日期分组 → 组内顺序映射 → 未命中按 `(createdAt,id)` 追加」。以下位置统一调用：

- `ChatViewModel` 的 `messages` 状态与分享预览消息、转发/合并的选中消息排序。
- `ChatScreen` 的消息列表。
- `LocalSessionDocumentComposer`、`SessionDocumentService` 的导出与整理文档。
- 分享预览与 `ChatSessionService` 生成的分享/同步消息数组。
- `CloudSyncManager` 用于摘要规范化的排序保持 `(createdAt,id)` 不变，手动顺序只作为会话字段传输，避免摘要随 UI 排序抖动。

### 5. 左滑与拖拽交互

- 在消息气泡外层增加左右偏移状态：普通气泡可向左滑动最多一个按钮宽度（56dp），露出右侧「拖动排序」按钮；同一时刻只允许一个气泡露出，右滑、点击气泡其他区域、滚动列表或进入多选都会收起。
- 按钮的拖动手势用 `pointerInput` + `detectDragGestures` 捕获，按下并越过触摸阈值即进入拖动；多选模式、正在拖动的气泡禁用左滑。
- 拖动状态保存 `draggedMessageId`、累计 `dragOffsetY` 与候选插入位置。列表项以消息 ID 为 key，拖动时只把与拖动气泡同属一个本地日期的消息项作为候选落点，用项中心与气泡中心比较，忽略日期标题、其他日期消息等非候选项，得到目标消息；在目标位置绘制 2dp 插入指示线，被拖动气泡用 `graphicsLayer` 跟手并提升层级。拖动越过日期边界时没有落点，松手不会提交跨天移动。
- 指针接近列表上下边缘（约 72dp）时通过 `LaunchedEffect` 持续 `scrollBy`，实现自动滚动。
- 松手时若位置变化则调用 `ChatViewModel.onReorderMessages`；状态更新后清理拖动与左滑状态，并把新位置滚动到可见区域。若 ID 或位置无效则不提交，气泡回到原位。

### 6. 日期标题固定按天分组

`ChatScreen` 在渲染前按本地日期对消息做稳定排序，再遍历展示顺序，在当前消息日期与上一条不同时插入日期标题。由于手动顺序只允许在一天内调整，每个日期只会出现一次标题，消息时间与日期标题始终一致；即使旧数据中的 `messageOrder` 含跨天位置，也会被规整回按天分组。

### 7. 同步与服务端

- `SyncConversation` 增加 `messageOrder`，`toSession()` / `toSyncConversation()` 双向映射；`mergeConversations` 采用主会话（`preferredFirst` 选出的较新会话）的 `messageOrder`，新消息未出现在列表中时在其日期内按时间追加。
- 服务端 `CONVERSATION_KEYS` 加入 `messageOrder`，校验为字符串数组（元素非空、数量有上限）；`projectConversation` 原样保留该字段，因此访客页投影自动携带顺序。
- 访客页按 `messageOrder` 建立索引后排序消息，未命中的按 `createdAt`、`id` 追加；浏览器脚本随后按访问者本地日期稳定分组，使日期标题每天只出现一次，并在同一天内保留手动顺序。
- `server/test/fixtures/contract-vectors.json` 增加一条带 `messageOrder` 的会话样例；客户端 `ContractVectorsTest` 同步覆盖。

### 8. 测试策略

- 纯函数测试：同日顺序映射、未命中追加、重复/缺失 ID、跨日期顺序被按天规整、跨天移动被拒绝。
- 会话层测试：`reorderMessages` 只接受本会话 ID、刷新 `updatedAt`、文件与 Room 往返、旧文件无字段仍按时间。
- ViewModel 测试：排序后 `messages` 立即使用新顺序，新消息追加末尾，跨天拖动被忽略。
- Compose 测试：左滑露出按钮、右滑/点击收回、多选不触发、拖动松手后顺序变化并恢复状态、跨天拖动不提交（用 `performTouchInput` 模拟水平与垂直拖动）。
- 服务端测试：访客页按 `messageOrder` 渲染、同一天内顺序稳定、未知字段校验、契约样例；`npm test` 与 `npm run build`。

## Risks / Trade-offs

- **旧服务端拒绝新字段**：服务端对未知会话字段返回 400，若客户端先发布，已调整顺序的会话在旧服务端同步会失败。→ 发布顺序固定为「先部署服务端，再发布 App」；未调整顺序的会话不写出字段，不受影响；发布说明注明该依赖。
- **两端并发拖动**：顺序按会话 `updatedAt` 较新者整体胜出，另一端本次顺序被覆盖。→ 与现有「较新会话字段优先」一致，结果确定且不产生冲突副本，规格已明确。
- **跨天拖动不可用**：消息不能在日期之间移动，长对话跨天整理时只能调整当天内部顺序。→ 这是保证时间显示与日期标题不混乱的必要约束；需要跨天移动时应通过转发或合并实现，而不是拖拽。
- **拖动与滚动手势冲突**：按钮区域之外的垂直滚动不能被拖动拦截。→ 只有按钮自身接收拖动手势，气泡其余区域保持滚动与长按菜单。
- **变高气泡落位误差**：不同消息高度差异大，按中心点计算可能偏向一侧。→ 以目标项中心与气泡拖动中心比较，并在松手前显示插入指示线供用户确认。
- **同步摘要变化**：`messageOrder` 改变会改变会话摘要，触发一次正常同步。→ 与编辑标题等会话字段一致，不额外处理。

## Migration Plan

1. 先部署服务端（新增字段白名单校验与访客页排序），确认旧客户端同步不受影响。
2. 再发布 Android 版本；首次启动执行 Room 10 → 11 迁移，旧数据 `messageOrderJson` 为空串。
3. 回滚：服务端回滚会拒绝带 `messageOrder` 的会话同步，因此回滚服务端前需确认没有已排序会话在同步；客户端回滚不影响已写入的会话文件，旧版本会忽略该字段并按时间展示。

## Open Questions

无。