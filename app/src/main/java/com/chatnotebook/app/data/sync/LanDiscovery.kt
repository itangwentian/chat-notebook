package com.chatnotebook.app.data.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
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
internal const val LAN_BEACON_PORT = 45321
internal const val LAN_SCAN_INTERVAL_MS = 20_000L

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

/** 发现帧内容：账户前缀用于本地过滤，真正的身份校验仍由 TLS 与 Hello 完成。 */
internal data class LanBeacon(
    val accountTag: String,
    val deviceId: String,
    val name: String,
    val port: Int,
)

private const val BEACON_PREFIX = "CNLAN1"
private const val PROBE_PREFIX = "CNLANQ"

internal fun encodeBeacon(beacon: LanBeacon): ByteArray = encodeLanFrame(BEACON_PREFIX, beacon)

internal fun decodeBeacon(bytes: ByteArray): LanBeacon? = decodeLanFrame(BEACON_PREFIX, bytes)

/** 子网扫描的探测帧，携带完整设备信息，收到后可直接建立候选设备。 */
internal fun encodeProbe(beacon: LanBeacon): ByteArray = encodeLanFrame(PROBE_PREFIX, beacon)

internal fun decodeProbe(bytes: ByteArray): LanBeacon? = decodeLanFrame(PROBE_PREFIX, bytes)

private fun encodeLanFrame(prefix: String, beacon: LanBeacon): ByteArray =
    (
        "$prefix|${beacon.accountTag}|${beacon.deviceId}|${beacon.port}|" +
            beacon.name.replace('|', ' ').take(60)
        ).toByteArray(Charsets.UTF_8)

private fun decodeLanFrame(prefix: String, bytes: ByteArray): LanBeacon? {
    val text = runCatching { bytes.decodeToString() }.getOrNull() ?: return null
    val parts = text.split('|', limit = 5)
    if (parts.size != 5 || parts[0] != prefix) return null
    val port = parts[3].toIntOrNull() ?: return null
    if (port !in 1..65535 || parts[1].isBlank() || parts[2].isBlank()) return null
    return LanBeacon(parts[1], parts[2], parts[4].take(60), port)
}

/**
 * 枚举同一子网内可扫描的主机地址。
 * 前缀小于 /24 时只扫描本机所在的 /24，避免在 /16 等大网段产生数万次探测。
 */
internal fun scanTargets(address: Inet4Address, prefixLength: Int): List<Inet4Address> {
    if (prefixLength !in 1..31) return emptyList()
    val bytes = address.address
    if (bytes.size != 4) return emptyList()
    val effectivePrefix = maxOf(prefixLength, 24)
    val local = toLongValue(bytes)
    val mask = (0xFFFFFFFFL shl (32 - effectivePrefix)) and 0xFFFFFFFFL
    val network = local and mask
    val hostCount = 1L shl (32 - effectivePrefix)
    val targets = ArrayList<Inet4Address>(hostCount.toInt().coerceAtMost(256))
    for (offset in 1 until hostCount - 1) {
        val value = network + offset
        if (value == local) continue
        targets.add(fromLongValue(value))
    }
    return targets
}

private fun toLongValue(bytes: ByteArray): Long =
    ((bytes[0].toLong() and 0xff) shl 24) or
        ((bytes[1].toLong() and 0xff) shl 16) or
        ((bytes[2].toLong() and 0xff) shl 8) or
        (bytes[3].toLong() and 0xff)

private fun fromLongValue(value: Long): Inet4Address {
    val bytes = byteArrayOf(
        ((value shr 24) and 0xff).toByte(),
        ((value shr 16) and 0xff).toByte(),
        ((value shr 8) and 0xff).toByte(),
        (value and 0xff).toByte(),
    )
    return InetAddress.getByAddress(bytes) as Inet4Address
}

/** mDNS 被屏蔽时的兜底发现：按子网逐一发送 UDP 探测，并回复对端探测。 */
internal class LanBeaconDiscovery(
    private val lan: LanInterface,
    private val accountTag: String,
    private val deviceId: String,
    private val deviceName: String,
    private val listenPort: Int,
    private val onPeer: (LanPeer) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: DatagramSocket? = null
    private val jobs = mutableListOf<Job>()
    private val beaconPayload = encodeBeacon(LanBeacon(accountTag, deviceId, deviceName, listenPort))
    private val probePayload = encodeProbe(LanBeacon(accountTag, deviceId, deviceName, listenPort))

    fun start() {
        val local = lan.address.address as? Inet4Address ?: return
        val target = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                runCatching { lan.network.bindSocket(this) }
                bind(InetSocketAddress(LAN_BEACON_PORT))
            }
        }.getOrElse { return }
        socket = target
        jobs += scope.launch { receiveLoop(target) }
        jobs += scope.launch { scanLoop(target, local) }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        runCatching { socket?.close() }
        socket = null
    }

    private fun receiveLoop(socket: DatagramSocket) {
        val buffer = ByteArray(1024)
        while (scope.isActive && !socket.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (error: Exception) {
                break
            }
            val data = buffer.copyOf(packet.length)
            val host = packet.address as? Inet4Address ?: continue
            if (!lan.canReach(host)) continue
            val probe = decodeProbe(data)
            if (probe != null) {
                accept(probe, host)
                // 回复自己的设备信息，让主动扫描的一方不必等待下一轮扫描。
                runCatching { socket.send(DatagramPacket(beaconPayload, beaconPayload.size, host, LAN_BEACON_PORT)) }
                continue
            }
            val beacon = decodeBeacon(data) ?: continue
            accept(beacon, host)
        }
    }

    private fun accept(beacon: LanBeacon, host: Inet4Address) {
        if (beacon.accountTag != accountTag || beacon.deviceId == deviceId) return
        onPeer(
            LanPeer(
                deviceId = beacon.deviceId,
                name = beacon.name.ifBlank { host.hostAddress ?: "Android" },
                address = host,
                port = beacon.port,
                lastSeen = now(),
            ),
        )
    }

    private suspend fun scanLoop(socket: DatagramSocket, local: Inet4Address) {
        val targets = scanTargets(local, lan.address.prefixLength)
        while (scope.isActive && !socket.isClosed) {
            targets.forEach { target ->
                runCatching { socket.send(DatagramPacket(probePayload, probePayload.size, target, LAN_BEACON_PORT)) }
            }
            delay(LAN_SCAN_INTERVAL_MS)
        }
    }
}

/**
 * 通过 NSD 广播本机同步端口，并自动发现同账号的其他设备。
 * 合法性只由云端账户决定：TXT 中的账户前缀不匹配直接忽略。
 * 部分路由器会屏蔽 mDNS，因此同时按子网扫描 UDP 探测做一层兜底发现。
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
    private var beacons: LanBeaconDiscovery? = null

    @Synchronized
    fun start(listenPort: Int, lan: LanInterface) {
        if (started) return
        started = true
        acquireMulticastLock()
        register(listenPort)
        discover()
        beacons = LanBeaconDiscovery(
            lan = lan,
            accountTag = accountTag,
            deviceId = deviceId,
            deviceName = deviceName,
            listenPort = listenPort,
            onPeer = { peer ->
                directory.upsert(peer, now())
                publish()
            },
            now = now,
        ).also { it.start() }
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
        beacons?.stop()
        beacons = null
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