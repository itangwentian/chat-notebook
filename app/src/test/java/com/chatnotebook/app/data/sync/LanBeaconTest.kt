package com.chatnotebook.app.data.sync

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanBeaconTest {
    @Test
    fun beaconRoundTrips() {
        val beacon = LanBeacon("0123456789abcdef", "a".repeat(64), "Pixel 9", 45678)

        val decoded = decodeBeacon(encodeBeacon(beacon))

        assertEquals(beacon, decoded)
    }

    @Test
    fun beaconKeepsUtf8Name() {
        val beacon = LanBeacon("0123456789abcdef", "b".repeat(64), "南闻天的手机", 4567)

        assertEquals("南闻天的手机", decodeBeacon(encodeBeacon(beacon))?.name)
    }

    @Test
    fun beaconNameCannotInjectFields() {
        val beacon = LanBeacon("0123456789abcdef", "c".repeat(64), "客厅|电视", 4567)

        val decoded = decodeBeacon(encodeBeacon(beacon))

        assertEquals(5, encodeBeacon(beacon).decodeToString().split('|').size)
        assertEquals("客厅 电视", decoded?.name)
    }

    @Test
    fun beaconRejectsMalformedPayloads() {
        assertNull(decodeBeacon("hello".toByteArray()))
        assertNull(decodeBeacon("CNLAN1|a|b".toByteArray()))
        assertNull(decodeBeacon("CNLAN2|account|device|1234|name".toByteArray()))
        assertNull(decodeBeacon("CNLAN1|account|device|0|name".toByteArray()))
        assertNull(decodeBeacon("CNLAN1|account|device|70000|name".toByteArray()))
        assertNull(decodeBeacon("CNLAN1||device|1234|name".toByteArray()))
    }

    @Test
    fun probeRoundTrips() {
        val beacon = LanBeacon("0123456789abcdef", "d".repeat(64), "Pixel 9", 45678)

        assertEquals(beacon, decodeProbe(encodeProbe(beacon)))
    }

    @Test
    fun probeAndBeaconAreNotInterchangeable() {
        val beacon = LanBeacon("0123456789abcdef", "e".repeat(64), "Pixel 9", 45678)

        assertNull(decodeBeacon(encodeProbe(beacon)))
        assertNull(decodeProbe(encodeBeacon(beacon)))
    }

    @Test
    fun scanTargetsCoversSubnetWithoutSelf() {
        val targets = scanTargets(address("192.168.1.23"), 24)

        assertEquals(253, targets.size)
        assertEquals("192.168.1.1", targets.first().hostAddress)
        assertEquals("192.168.1.254", targets.last().hostAddress)
        assertFalse(targets.any { it.hostAddress == "192.168.1.23" })
        assertFalse(targets.any { it.hostAddress == "192.168.1.0" })
        assertFalse(targets.any { it.hostAddress == "192.168.1.255" })
    }

    @Test
    fun scanTargetsHonorsSmallerSubnet() {
        val targets = scanTargets(address("192.168.1.70"), 26)

        assertEquals(61, targets.size)
        assertEquals("192.168.1.65", targets.first().hostAddress)
        assertEquals("192.168.1.126", targets.last().hostAddress)
    }

    @Test
    fun scanTargetsCapsLargeSubnetToLocal24() {
        val targets = scanTargets(address("10.3.4.5"), 16)

        assertEquals(253, targets.size)
        assertTrue(targets.all { it.hostAddress?.startsWith("10.3.4.") == true })
        assertFalse(targets.any { it.hostAddress == "10.3.4.5" })
    }

    @Test
    fun scanTargetsRejectsPointToPointPrefix() {
        assertTrue(scanTargets(address("192.168.1.23"), 32).isEmpty())
        assertTrue(scanTargets(address("192.168.1.23"), 0).isEmpty())
    }

    private fun address(value: String) = InetAddress.getByName(value) as Inet4Address
}