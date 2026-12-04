# Proposal

## Why

用户反馈云端用量只增不减：删除气泡后本地只把消息标记为已删除，正文仍完整保留，云同步又把这份完整记录上传到服务端。服务端按覆盖式写入更新会话内容，但因为删除消息的正文、格式、附件元数据、链接卡片与编辑历史仍随同步上传，云端体积不会随删除而下降，反而随着编辑历史累积持续增长。

同时，本地附件目录中的文件只在删除整段对话时清理，删除单条气泡不会释放其独占附件；历史版本遗留的孤儿附件也没有统一回收。

## What Changes

- 本地删除语义保持不变：删除消息仍为软删除，本机继续保留完整正文、格式、附件、链接卡片与编辑历史，用户本机数据不丢失。
- 同步语义改为“只传墓碑”：已删除消息在云端与局域网同步中只上传标识、删除状态与版本信息，MUST NOT 再上传正文、格式化片段、附件元数据、链接卡片、编辑历史与引用预览。服务端覆盖式写入后，云端用量随删除回落。
- 接收端合并墓碑时保留本机已有正文与附件，仅接受删除状态，避免墓碑把对端内容清空。
- 删除消息后立即清理只被已删除消息引用、且不再被任何未删除气泡引用的附件文件；已删除消息不再计为附件引用。
- 恢复记录目录后执行一次孤儿附件回收：删除附件目录中未被任何未删除气泡引用的文件，跳过 `.nomedia`。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `attachment-lifecycle`：软删除消息不再计为附件引用；删除消息即时清理无人引用的附件；恢复目录时回收历史孤儿附件；清理失败的报告范围扩展到消息删除。
- `cloud-note-sync`：已删除消息仅上传墓碑，不上传正文、附件元数据与编辑历史；接收墓碑时保留本机内容。
- `lan-note-sync`：同步数据边界排除已删除消息的内容与附件；删除传播只传状态，不传删除正文。

## Impact

- `app/src/main/java/com/chatnotebook/app/data/SessionAttachments.kt`：引用集合只统计未删除会话中的未删除消息。
- `app/src/main/java/com/chatnotebook/app/data/ChatSessionService.kt`、`ChatRepository.kt`：删除消息后即时清理附件；恢复目录后回收孤儿附件。
- `app/src/main/java/com/chatnotebook/app/data/AttachmentStore.kt`：新增列举附件文件名能力。
- `app/src/main/java/com/chatnotebook/app/data/sync/SyncRecords.kt`：已删除消息生成空内容墓碑，剔除其编辑历史并清空引用预览。
- `app/src/main/java/com/chatnotebook/app/data/sync/SyncConflicts.kt`、`RecordRepository.kt`：墓碑合并时恢复本机正文、格式、附件、链接卡片与编辑历史。
- `app/src/main/java/com/chatnotebook/app/ui/ChatViewModel.kt`：删除消息/会话的附件清理失败提示与对话框状态复位。
- 服务端无需修改：现有覆盖式写入会因 payload 缩小而自动降低用量。
- 范围限制：已保存的整理文档（`SessionDocumentRecord`）仍按原规则同步，其文本可能包含删除消息的历史内容；本次不处理文档内容重写。

## Out of Scope

- 物理删除本机已删除气泡的内容：用户明确要求本地只标记不删除。
- 云端账号历史版本的额外压缩或服务端数据迁移。
- 重写已保存整理文档中来自已删除消息的文本。