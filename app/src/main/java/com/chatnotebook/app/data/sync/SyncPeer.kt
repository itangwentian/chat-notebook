package com.chatnotebook.app.data.sync

import java.io.InputStream

/**
 * 同步对端的最小能力：读取清单、读取会话、按摘要提交，附件为可选能力。
 * 局域网通道通过帧协议交换（见 [LanSyncProtocol]），云端通道由 [HttpSyncPeer] 实现。
 */
internal interface SyncPeer {
    suspend fun manifest(): SyncManifest

    /** 读取会话；服务端返回墓碑时返回 null。 */
    suspend fun note(id: String): SyncConversation?

    /**
     * 提交会话或墓碑，并返回服务端权威条目。
     * [base] 为提交前服务端条目，null 表示服务端尚无该会话（新建）。
     */
    suspend fun commit(
        base: SyncManifestEntry?,
        entry: SyncManifestEntry,
        conversation: SyncConversation?,
    ): SyncManifestEntry

    val supportsAttachments: Boolean get() = false

    /** 仅在 [supportsAttachments] 为 true 时可用。 */
    suspend fun openAttachment(content: AttachmentContent): InputStream? = null

    /**
     * 批量读取会话：缺失或墓碑返回 null。
     * 默认逐条读取，具备批量能力的通道（HTTP）会覆盖为单次请求。
     */
    suspend fun fetchNotes(ids: List<String>): Map<String, SyncConversation?> =
        ids.associateWith { note(it) }

    /**
     * 批量提交：结果与输入顺序一一对应，单条冲突不中断其余条目。
     * 默认逐条提交，具备批量能力的通道（HTTP）会覆盖为单次请求。
     */
    suspend fun commitAll(items: List<SyncCommitItem>): List<SyncCommitOutcome> = items.map { item ->
        try {
            SyncCommitOutcome.Applied(commit(item.base, item.entry, item.conversation))
        } catch (error: SyncConflictException) {
            SyncCommitOutcome.Conflict(error.entry)
        }
    }
}

/** 批量提交的单条输入；[base] 为提交前的服务端条目，null 表示云端尚不存在。 */
internal data class SyncCommitItem(
    val base: SyncManifestEntry?,
    val entry: SyncManifestEntry,
    val conversation: SyncConversation?,
)

/** 批量提交的单条结果。 */
internal sealed class SyncCommitOutcome {
    data class Applied(val entry: SyncManifestEntry) : SyncCommitOutcome()

    data class Conflict(val entry: SyncManifestEntry?) : SyncCommitOutcome()

    data class Failed(val code: String, val message: String) : SyncCommitOutcome()
}

internal open class SyncPeerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class SyncAuthException(message: String = "登录状态已失效") : SyncPeerException(message)

/** 服务端摘要与预期不符；[entry] 为服务端当前条目（墓碑时 digest 为 null）。 */
internal class SyncConflictException(val entry: SyncManifestEntry?) : SyncPeerException("同步冲突")

internal class SyncRateLimitException(val retryAfterMillis: Long) : SyncPeerException("请求过于频繁")

internal class SyncRemoteException(val status: Int, val code: String, message: String) : SyncPeerException(message)