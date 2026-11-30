package com.chatnotebook.app.data.sync

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanPeerDirectoryTest {
    private fun peer(deviceId: String, host: String, port: Int = 9000, lastSeen: Long = 0): LanPeer =
        LanPeer(
            deviceId = deviceId,
            name = "设备 $deviceId",
            address = InetAddress.getByName(host) as Inet4Address,
            port = port,
            lastSeen = lastSeen,
        )

    @Test
    fun repeatedDiscoveriesOfSameDeviceKeepOneEntry() {
        val directory = LanPeerDirectory()
        directory.upsert(peer(deviceId = "device-a", host = "192.168.1.10"), now = 1_000)
        directory.upsert(peer(deviceId = "device-a", host = "192.168.1.11", port = 9100), now = 2_000)

        val peers = directory.snapshot(now = 2_000)

        assertEquals(1, peers.size)
        assertEquals("192.168.1.11", peers.single().address.hostAddress)
        assertEquals(9100, peers.single().port)
        assertEquals(2_000L, peers.single().lastSeen)
    }

    @Test
    fun distinctDevicesSortedByDeviceId() {
        val directory = LanPeerDirectory()
        directory.upsert(peer(deviceId = "device-b", host = "192.168.1.12"), now = 1_000)
        directory.upsert(peer(deviceId = "device-a", host = "192.168.1.10"), now = 1_000)

        assertEquals(listOf("device-a", "device-b"), directory.snapshot(1_000).map { it.deviceId })
    }

    @Test
    fun entriesExpireAfterTtl() {
        val directory = LanPeerDirectory(ttlMs = 120_000)
        directory.upsert(peer(deviceId = "device-a", host = "192.168.1.10"), now = 1_000)

        assertEquals(1, directory.snapshot(now = 121_000).size)
        assertTrue(directory.snapshot(now = 121_001).isEmpty())
    }

    @Test
    fun removedDeviceDisappearsImmediately() {
        val directory = LanPeerDirectory()
        directory.upsert(peer(deviceId = "device-a", host = "192.168.1.10"), now = 1_000)
        directory.remove("device-a")

        assertTrue(directory.snapshot(now = 1_000).isEmpty())
    }
}