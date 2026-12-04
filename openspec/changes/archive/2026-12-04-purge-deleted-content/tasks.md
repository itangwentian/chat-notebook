# Tasks

## 1. 同步只传墓碑

- [x] 1.1 `SyncRecords.toSyncConversation` 对已删除消息输出空内容墓碑，不读取附件，剔除其编辑历史并清空引用预览
- [x] 1.2 `SyncConflicts.mergedMessage` 在删除优先且墓碑无正文时保留另一侧正文、格式、附件与链接卡片
- [x] 1.3 `RecordRepository.withDeviceState` 收到空墓碑时恢复本机正文、格式、附件、链接卡片与编辑历史
- [x] 1.4 单元测试：`SyncRecordsTest.deletedMessagesSyncOnlyTombstones`、`SyncConflictsTest.tombstoneWithoutContentKeepsBodyWhenDeletionWins`

## 2. 附件生命周期

- [x] 2.1 `referencedAttachmentPaths` 只统计未删除会话中的未删除消息；已删除消息不再计为引用
- [x] 2.2 `ChatSessionService.deleteMessages` 删除消息后即时清理不再被引用的附件，失败抛出带中文提示的 `SessionAttachmentCleanupException`
- [x] 2.3 `ChatRepository.restoreSavedDirectory` 恢复目录后回收无引用附件，跳过 `.nomedia`，单文件失败只记录日志
- [x] 2.4 `ChatViewModel.confirmDeleteMessages` 在附件清理失败时关闭确认对话框并显示错误提示
- [x] 2.5 单元测试：`SessionAttachmentsTest`、`ChatSessionServiceTest`、`MessageInteractionTest`、`RecordRepositoryTest` 覆盖即时清理、共享附件保留与幂等删除

## 3. 验证

- [x] 3.1 运行 `.\gradlew.bat :app:testDebugUnitTest` 全量通过
- [x] 3.2 运行 `.\gradlew.bat :app:lintDebug`
- [x] 3.3 运行 `npx --yes @fission-ai/openspec@2.0.0 validate --all --strict`
- [ ] 3.4 在模拟器或真机删除带附件的气泡，确认附件文件被清理且云端同步后用量下降

## Workflow follow-up

- 变更验收后按项目约定归档到 `openspec/changes/archive/`。