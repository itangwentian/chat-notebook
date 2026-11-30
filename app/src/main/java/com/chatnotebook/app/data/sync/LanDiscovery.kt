package com.chatnotebook.app.data.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.net.Inet4Address
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal const val LAN_SERVICE_TYPE = "_chatnotebook._tcp."
internal const val LAN_PEER_TTL_MS = 120_000L
internal const val LAN_PEER_SWEEP_MS = 30_000L

private const val SERVICE_NAME_PREFIX = "cn-"
private const val RESOLVE_TIMEOUT_MS = 5_000L

internal data class LanPeer(
    val deviceId: String,
    val name: String,
    val address: Inet4Address,
    val port: Int,
    val lastSeen: Long,
)

/** 已发现设备的去重表，按 deviceId 覆盖更新并淘汰超时条目。 */
internal class LanPeerDirectory(private val ttlMs: Long = LAN_PEER_TTL_MS) {
    private val peers = mutableMapOf<String, LanPeer>()

    @Synchronized
    fun upsert(peer: LanPeer, now: Long) {
        peers[peer.deviceId] = peer.copy(lastSeen = now)
    }

    @Synchronized
    fun remove(deviceId: String) {
        peers.remove(deviceId)
    }

    @Synchronized
    fun snapshot(now: Long): List<LanPeer> {
        peers.values.removeAll { now - it.lastSeen > ttlMs }
        return peers.values.sortedBy { it.deviceId }
    }
}

/**
 * 通过 NSD 广播本机同步端口，并自动发现同账号的其他设备。
 * 合法性只由云端账户决定：TXT 中的账户前缀不匹配直接忽略。
 */
internal class LanDiscovery(
    context: Context,
    accountId: String,
    private val deviceId: String,
    private val deviceName: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val directory = LanPeerDirectory()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val resolver = Mutex()
    private val names = mutableMapOf<String, String>()
    private val accountTag = accountId.take(16)

    private val _peers = MutableStateFlow<List<LanPeer>>(emptyList())
    val peers: StateFlow<List<LanPeer>> = _peers.asStateFlow()

    private var started = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var sweep: Job? = null

    @Synchronized
    fun start(listenPort: Int) {
        if (started) return
        started = true
        acquireMulticastLock()
        register(listenPort)
        discover()
        sweep = scope.launch {
            while (isActive) {
                delay(LAN_PEER_SWEEP_MS)
                publish()
            }
        }
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        sweep?.cancel()
        sweep = null
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
        runCatching { multicastLock?.release() }
        multicastLock = null
        scope.coroutineContext[Job]?.cancel()
        synchronized(names) { names.clear() }
        directory.snapshot(now()).forEach { directory.remove(it.deviceId) }
        _peers.value = emptyList()
    }

    private fun register(listenPort: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME_PREFIX + deviceId.take(16)
            serviceType = LAN_SERVICE_TYPE
            port = listenPort
            setAttribute("v", "1")
            setAttribute("a", accountTag)
            setAttribute("d", deviceId)
            setAttribute("n", deviceName.take(60))
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registration = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun discover() {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.startsWith(LAN_SERVICE_TYPE)) return
                resolve(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val peerId = synchronized(names) { names.remove(serviceInfo.serviceName) } ?: return
                directory.remove(peerId)
                publish()
            }
        }
        discovery = listener
        runCatching { nsd.discoverServices(LAN_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun resolve(serviceInfo: NsdServiceInfo) {
        scope.launch {
            resolver.withLock {
                repeat(2) {
                    val resolved = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolveOnce(serviceInfo) }
                    if (resolved != null) {
                        accept(resolved)
                        return@withLock
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveOnce(serviceInfo: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            val callback = object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (continuation.isActive) continuation.resume(info)
                }
            }
            try {
                nsd.resolveService(serviceInfo, callback)
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resume(null)
            }
        }

    private fun accept(info: NsdServiceInfo) {
        val attributes = info.attributes
        val version = attributes["v"]?.decodeToString()
        val account = attributes["a"]?.decodeToString()
        val peerId = attributes["d"]?.decodeToString()
        val peerName = attributes["n"]?.decodeToString()?.take(60)?.ifBlank { null }
        val host = info.host
        if (version != "1" || account != accountTag || peerId.isNullOrBlank()) return
        if (peerId == deviceId || host !is Inet4Address || info.port !in 1..65535) return
        synchronized(names) { names[info.serviceName] = peerId }
        directory.upsert(
            LanPeer(
                deviceId = peerId,
                name = peerName ?: info.serviceName,
                address = host,
                port = info.port,
                lastSeen = now(),
            ),
            now(),
        )
        publish()
    }

    private fun publish() {
        _peers.value = directory.snapshot(now())
    }

    private fun acquireMulticastLock() {
        val lock = runCatching { wifi.createMulticastLock("chat-notebook-lan") }.getOrNull() ?: return
        lock.setReferenceCounted(false)
        if (runCatching { lock.acquire() }.isSuccess) multicastLock = lock
    }
}