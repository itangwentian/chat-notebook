package com.chatnotebook.app.data.sync

import android.content.Context
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DeviceIdentityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun stableDeviceCodeIsDeterministicAndDistinct() {
        val first = stableDeviceCode("android-id-1")
        val again = stableDeviceCode("android-id-1")
        val other = stableDeviceCode("android-id-2")

        assertEquals(first, again)
        assertNotEquals(first, other)
        assertTrue(Regex("[a-f0-9]{64}").matches(first))
    }

    @Test
    fun readableDeviceNamePrefersSystemName() {
        assertEquals("书房的手机", readableDeviceName("书房的手机", "Google", "Pixel 6"))
        assertEquals("书房的手机", readableDeviceName("  书房的手机  ", "unknown", "unknown"))
    }

    @Test
    fun readableDeviceNameFallsBackToManufacturerAndModel() {
        assertEquals("Google Pixel 6", readableDeviceName(null, "Google", "Pixel 6"))
        assertEquals("Xiaomi 13", readableDeviceName(null, "Xiaomi", "Xiaomi 13"))
        assertEquals("Pixel 6", readableDeviceName(null, "unknown", "Pixel 6"))
        assertEquals("Android", readableDeviceName(null, "unknown", "unknown"))
    }

    @Test
    fun readableDeviceNameCleansUpModelCodes() {
        assertEquals(
            "Google Sdk Gphone64 X86 64",
            readableDeviceName(null, "Google", "sdk_gphone64_x86_64"),
        )
    }

    private fun setAndroidId(value: String?) {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, value)
    }

    @Test
    fun androidIdDerivesStableDistinctDeviceId() {
        setAndroidId("android-id-1")
        val first = deviceId(context)
        assertEquals(first, deviceId(context))
        assertTrue(Regex("[a-f0-9]{64}").matches(first))

        setAndroidId("android-id-2")
        assertNotEquals(first, deviceId(context))
    }

    @Test
    fun missingAndroidIdFallsBackToPersistedRandomId() {
        setAndroidId(null)
        context.getSharedPreferences("device_identity", Context.MODE_PRIVATE).edit().clear().commit()

        val first = deviceId(context)
        assertEquals(first, deviceId(context))
        assertTrue(first.isNotBlank())
        assertEquals("android", devicePlatform())
    }
}