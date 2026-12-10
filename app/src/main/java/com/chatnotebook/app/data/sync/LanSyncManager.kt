package com.chatnotebook.app.data.sync

import android.content.Context
import com.chatnotebook.app.R
import com.chatnotebook.app.data.AppStrings
import com.chatnotebook.app.data.AttachmentStore
import com.chatnotebook.app.data.PersistentChatRepository
import com.chatnotebook.app.data.RecordRepository
import java.io.File
import java.io.IOException
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val DIAL_RETRY_MIN_MS = 2_000L
private const val DIAL_RETRY_MAX_MS = 60_000L

/** 局域网内同账号设备的展示信息。 */
internal data class LanPeerView(val deviceId: String, val name: String)

internal data class LanSyncStatus(
    val identityReady: Boolean = false,
    val discoveryReady: Boolean = false,
    val peers: List<LanPeerView> = emptyList(),
    val paused: Boolean = false,
    val message: String = "",
    val lastSuccessAt: Long? = null,
)

/**
 * 同账号设备之间的局域网同步通道。
 * 身份来自云端密钥对（证书指纹即 accountId），设备区分与发起方判定使用稳定的 deviceId；
 * 附件字节只在这条通道内传输，绝不上传服务器。
 */
internal class LanSyncManager(
    private val context: Context,
    private val mutations: Mutex,
    private val identity: CloudIdentityStore,
    private val strings: AppStrings,
) {
    private data class Storage(val records: RecordRepository, val attachments: AttachmentStore)

    private data class Dial(val peer: LanPeer, val job: Job)

    private val prefs = context.getSharedPreferences("local_network_sync", Context.MODE_PRIVATE)
    private val foreground = MutableStateFlow(false)
    private val storage = MutableStateFlow<Storage?>(null)
    private val running = MutableStateFlow(0)
    private val paused = MutableStateFlow(prefs.getBoolean("paused", false))
    private val identityReady = MutableStateFlow(identity.hasIdentity)
    private val sessionLock = Mutex()

    /** 每台设备上次交换的两个代次；相同说明双方都没有新纪录，可跳过整轮交换。 */
    private val lastExchange = mutableMapOf<String, Pair<Long, Long>>()

    private val localDeviceId by lazy { deviceId(context) }
    private val localName by lazy { deviceNameOf(context) }

    private val _status = MutableStateFlow(
        LanSyncStatus(
            identityReady = identity.hasIdentity,
            paused = paused.value,
            message = idleMessage(),
            lastSuccessAt = prefs.getLong("last_success", 0).takeIf { it > 0 },
        ),
    )
    val status = _status.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            combine(foreground, storage, identityReady, paused) { visible, store, ready, stopped ->
                if (visible && store != null && ready && !stopped) store else null
            }.distinctUntilChanged().collectLatest { store ->
                if (store == null) {
                    _status.update { it.copy(discoveryReady = false, peers = emptyList()) }
                    return@collectLatest
                }
                running.update { it + 1 }
                try {
                    runAgent(store)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    failure(strings.get(R.string.lan_sync_title), error)
                } finally {
                    running.update { it - 1 }
                }
            }
        }
    }

    fun foreground(visible: Boolean) {
        foreground.value = visible
        if (visible) {
            refresh()
        } else if (paused.value) {
            message(strings.get(R.string.lan_paused))
        } else if (identity.hasIdentity) {
            message(strings.get(R.string.lan_waiting_both))
        }
    }

    /** 重新读取云端身份状态；创建/导入身份后调用即可开始局域网发现。 */
    fun refresh() {
        identityReady.value = identity.hasIdentity
        message(
            if (identity.hasIdentity) strings.get(R.string.lan_searching_self)
            else strings.get(R.string.lan_sync_identity_required),
        )
    }

    fun directory(records: RecordRepository?, attachments: AttachmentStore?) {
        if (records == null || attachments == null) {
            storage.value = null
            _status.update { it.copy(discoveryReady = false, peers = emptyList()) }
            if (!paused.value) {
                message(
                    if (identity.hasIdentity) strings.get(R.string.lan_directory_required)
                    else strings.get(R.string.lan_sync_identity_required),
                )
            }
        } else {
            storage.value = Storage(records, attachments)
            if (!paused.value) {
                message(
                    if (identity.hasIdentity) strings.get(R.string.lan_waiting_self)
                    else strings.get(R.string.lan_sync_identity_required),
                )
            }
        }
    }

    suspend fun detachDirectory() {
        directory(null, null)
        running.first { it == 0 }
    }

    suspend fun switchDirectory() {
        detachDirectory()
        prefs.edit().remove("last_success").apply()
        _status.update { it.copy(lastSuccessAt = null, message = strings.get(R.string.lan_directory_switched)) }
    }

    fun pause(stopped: Boolean) {
        paused.value = stopped
        prefs.edit().putBoolean("paused", stopped).apply()
        _status.update { it.copy(paused = stopped, message = idleMessage(stopped)) }
    }

    fun message(text: String) {
        _status.update { it.copy(message = text) }
    }

    private fun idleMessage(stopped: Boolean = paused.value): String = when {
        stopped -> strings.get(R.string.lan_paused)
        !identity.hasIdentity -> strings.get(R.string.lan_sync_identity_required)
        else -> strings.get(R.string.lan_waiting_self)
    }

    private suspend fun runAgent(store: Storage) {
        val accountId = identity.accountId
        if (accountId == null) {
            _status.update { it.copy(identityReady = false) }
            message(strings.get(R.string.lan_sync_identity_required))
            return
        }
        val lanIdentity = try {
            LanIdentity.fromCloud(identity.keyPair(), accountId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failure(strings.get(R.string.lan_identity_connection_failed), error)
            return
        }
        store.records.startSyncTracking(localDeviceId)
        val transport = LanTransport(context)
        foregroundLanSessions(
            MutableStateFlow(true), foreground, transport.interfaces(),
            onFailure = { failure(strings.get(R.string.lan_sync_title), it) },
        ) { lan ->
            serveLan(transport, lan, store, lanIdentity, accountId)
        }.collect {}
    }

    private suspend fun serveLan(
        transport: LanTransport,
        lan: LanInterface,
        store: Storage,
        lanIdentity: LanIdentity,
        accountId: String,
    ) {
        val server = transport.bind(lan)
        val discovery = LanDiscovery(context, accountId, localDeviceId, localName)
        try {
            discovery.start(server.localPort, lan)
            _status.update { it.copy(identityReady = true, discoveryReady = true) }
            coroutineScope {
                launch {
                    transport.listen(lan, server) { socket ->
                        accept(socket, store, lanIdentity, accountId)
                    }
                }
                drivePeers(transport, lan, store, lanIdentity, accountId, discovery)
            }
        } finally {
            discovery.stop()
            _status.update { it.copy(discoveryReady = false, peers = emptyList()) }
        }
    }

    private suspend fun drivePeers(
        transport: LanTransport,
        lan: LanInterface,
        store: Storage,
        lanIdentity: LanIdentity,
        accountId: String,
        discovery: LanDiscovery,
    ): Unit = coroutineScope {
        val dials = mutableMapOf<String, Dial>()
        discovery.peers.collect { peers ->
            _status.update { it.copy(peers = peers.map { LanPeerView(it.deviceId, it.name) }) }
            // 双方都主动连接会重复交换，约定 deviceId 较小的一方发起。
            val dialable = peers.filter { localDeviceId < it.deviceId }
            val present = dialable.map { it.deviceId }.toSet()
            dials.keys.toList().forEach { deviceId ->
                if (deviceId !in present) dials.remove(deviceId)?.job?.cancel()
            }
            dialable.forEach { peer ->
                val existing = dials[peer.deviceId]
                val moved = existing != null && (existing.peer.address != peer.address || existing.peer.port != peer.port)
                if (existing == null || moved) {
                    existing?.job?.cancel()
                    val job = launch {
                        dial(transport, lan, store, lanIdentity, accountId, peer)
                    }
                    dials[peer.deviceId] = Dial(peer, job)
                }
            }
        }
    }

    private suspend fun dial(
        transport: LanTransport,
        lan: LanInterface,
        store: Storage,
        lanIdentity: LanIdentity,
        accountId: String,
        peer: LanPeer,
    ) {
        var backoff = DIAL_RETRY_MIN_MS
        while (true) {
            currentCoroutineContext().ensureActive()
            val succeeded = try {
                transport.connect(lan, peer.address, peer.port) { socket ->
                    handshake(socket, store, lanIdentity, accountId, initiator = true, expectedDeviceId = peer.deviceId)
                }
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("LanSync", "peer sync failed", error)
                message(strings.get(R.string.lan_failure_with_hint,
                    strings.get(R.string.lan_sync_title),
                    strings.get(R.string.lan_retry_hint),
                ))
                false
            }
            backoff = if (succeeded) DIAL_RETRY_MIN_MS else minOf(backoff * 2, DIAL_RETRY_MAX_MS)
            delay(backoff)
        }
    }

    private suspend fun accept(
        socket: Socket,
        store: Storage,
        lanIdentity: LanIdentity,
        accountId: String,
    ) {
        try {
            handshake(socket, store, lanIdentity, accountId, initiator = false, expectedDeviceId = null)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 单次连接失败不影响监听与发现循环。
        }
    }

    private suspend fun handshake(
        socket: Socket,
        store: Storage,
        lanIdentity: LanIdentity,
        accountId: String,
        initiator: Boolean,
        expectedDeviceId: String?,
    ) {
        val secure = lanIdentity.secure(socket, initiator, accountId)
        secure.use {
            val frames = LanFrames(it)
            if (initiator) {
                frames.writeHello(Hello(localDeviceId, localName, accountId))
                val hello = frames.readHello()
                hello.rejectReason(localDeviceId, accountId, expectedDeviceId)?.let { throw IOException(it) }
                syncOnce(frames, store, hello.deviceId, initiator = true, peerName = hello.name)
            } else {
                val hello = frames.readHello()
                val reason = hello.rejectReason(localDeviceId, accountId, expectedDeviceId = null)
                if (reason != null) {
                    message(reason)
                    return
                }
                frames.writeHello(Hello(localDeviceId, localName, accountId))
                // 对端 deviceId 更小说明它才是发起方，这里等它开始交换。
                if (hello.deviceId >= localDeviceId) return
                syncOnce(frames, store, hello.deviceId, initiator = false, peerName = hello.name)
            }
        }
    }

    private suspend fun syncOnce(
        frames: LanFrames,
        store: Storage,
        peerDeviceId: String,
        initiator: Boolean,
        peerName: String,
    ) {
        val library = SyncLibrary(
            store.records,
            SyncAttachments(store.attachments, File(context.cacheDir, "lan-sync")),
            mutations,
        )
        val protocol = LanSyncProtocol(library)
        sessionLock.withLock {
            val local = library.generation()
            frames.write(SyncEpoch(local))
            val remote = frames.read<SyncEpoch>()
            remote.requireCompatible()
            val epochs = local to remote.generation
            if (initiator) {
                val changed = epochs != lastExchange[peerDeviceId]
                frames.write(changed)
                if (changed) {
                    message(strings.get(R.string.lan_syncing))
                    val transfer = protocol.exchange(frames, initiator = true)
                    lastExchange[peerDeviceId] = epochs
                    success(transfer, peerName)
                }
            } else if (frames.read<Boolean>()) {
                message(strings.get(R.string.lan_syncing))
                success(protocol.exchange(frames, initiator = false), peerName)
            }
        }
    }

    private fun success(transfer: SyncTransfer, peerName: String) {
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last_success", now).apply()
        val summary = if (transfer.notes == 0 && transfer.attachmentBytes == 0L) {
            strings.get(R.string.lan_synced_with, peerName)
        } else {
            strings.get(R.string.lan_received_from, peerName, transfer.notes, transfer.attachmentBytes)
        }
        _status.update { it.copy(lastSuccessAt = now, message = summary) }
        // 提醒可能来自另一台设备，同步完成后统一重排闹钟。
        scope.launch { PersistentChatRepository.shared(context).rescheduleReminders() }
    }

    private fun failure(fallback: String, error: Throwable) {
        // 原始异常只写日志，界面展示当前语言的稳定提示。
        android.util.Log.w("LanSync", fallback, error)
        message(strings.get(R.string.lan_failure_with_hint, fallback, strings.get(R.string.lan_check_hint)))
    }
}