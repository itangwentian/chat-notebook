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
}

internal open class SyncPeerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class SyncAuthException(message: String = "登录状态已失效") : SyncPeerException(message)

/** 服务端摘要与预期不符；[entry] 为服务端当前条目（墓碑时 digest 为 null）。 */
internal class SyncConflictException(val entry: SyncManifestEntry?) : SyncPeerException("同步冲突")

internal class SyncRateLimitException(val retryAfterMillis: Long) : SyncPeerException("请求过于频繁")

internal class SyncRemoteException(val status: Int, val code: String, message: String) : SyncPeerException(message)