package com.chatnotebook.app.security

import androidx.biometric.BiometricPrompt
import com.chatnotebook.app.data.AndroidAppStrings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class DeviceAuthGateTest {
    private val strings = AndroidAppStrings(RuntimeEnvironment.getApplication())
    @Test
    fun deviceWithoutLockScreenCannotAuthenticate() {
        assertEquals(
            DeviceAuthMethod.Unavailable,
            selectAuthMethod(biometricReady = true, deviceSecure = false),
        )
        assertEquals(
            DeviceAuthMethod.Unavailable,
            selectAuthMethod(biometricReady = false, deviceSecure = false),
        )
    }

    @Test
    fun enrolledBiometricsPreferSystemPrompt() {
        assertEquals(
            DeviceAuthMethod.Biometric,
            selectAuthMethod(biometricReady = true, deviceSecure = true),
        )
    }

    @Test
    fun deviceCredentialIsUsedWithoutBiometrics() {
        assertEquals(
            DeviceAuthMethod.DeviceCredential,
            selectAuthMethod(biometricReady = false, deviceSecure = true),
        )
    }

    @Test
    fun userCancellationIsNotAnError() {
        for (code in listOf(
            BiometricPrompt.ERROR_USER_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_CANCELED,
        )) {
            assertEquals(DeviceAuthResult.Cancelled, authErrorResult(code, "cancelled", strings))
        }
    }

    @Test
    fun missingHardwareOrEnrollmentIsUnavailable() {
        for (code in listOf(
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
            BiometricPrompt.ERROR_HW_UNAVAILABLE,
            BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
        )) {
            val result = authErrorResult(code, "unavailable", strings)
            assertTrue("code=$code should be Unavailable", result is DeviceAuthResult.Unavailable)
        }
    }

    @Test
    fun lockoutAndTimeoutAreRetryableFailures() {
        for (code in listOf(
            BiometricPrompt.ERROR_LOCKOUT,
            BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
            BiometricPrompt.ERROR_TIMEOUT,
        )) {
            val result = authErrorResult(code, "locked", strings)
            assertTrue("code=$code should be Failed", result is DeviceAuthResult.Failed)
        }
    }

    @Test
    fun unknownErrorKeepsSystemMessage() {
        val withMessage = authErrorResult(9999, "厂商自定义错误", strings) as DeviceAuthResult.Failed
        assertEquals("厂商自定义错误", withMessage.reason)

        val withoutMessage = authErrorResult(9999, "  ", strings) as DeviceAuthResult.Failed
        assertTrue(withoutMessage.reason.isNotBlank())
    }

    @Test
    fun legacyIdentityDoesNotTriggerAuthentication() = runTest {
        var gateCalls = 0
        var loads = 0
        val gate = DeviceAuthGate { gateCalls += 1; DeviceAuthResult.Success }

        val result = requestMnemonic(gate, null, hasMnemonic = false, strings) {
            loads += 1
            listOf("abandon")
        }

        assertEquals(0, gateCalls)
        assertEquals(0, loads)
        assertNull(result.words)
        assertNotNull(result.message)
    }

    @Test
    fun mnemonicIsNotLoadedUnlessAuthenticationSucceeds() = runTest {
        val denied = listOf(
            DeviceAuthResult.Cancelled,
            DeviceAuthResult.Unavailable("请先设置锁屏"),
            DeviceAuthResult.Failed("验证失败"),
        )
        for (result in denied) {
            var loads = 0
            var gateCalls = 0
            val gate = DeviceAuthGate { gateCalls += 1; result }

            val access = requestMnemonic(gate, null, hasMnemonic = true, strings) {
                loads += 1
                listOf("abandon")
            }

            assertEquals(1, gateCalls)
            assertEquals(0, loads)
            assertNull(access.words)
        }
    }

    @Test
    fun mnemonicIsReturnedOnlyAfterSuccessfulAuthentication() = runTest {
        val words = List(12) { "word${it + 1}" }
        var loads = 0
        val gate = DeviceAuthGate { DeviceAuthResult.Success }

        val access = requestMnemonic(gate, null, hasMnemonic = true, strings) {
            loads += 1
            words
        }

        assertEquals(1, loads)
        assertEquals(words, access.words)
        assertNull(access.message)
    }

    @Test
    fun unreadableMnemonicAfterAuthenticationShowsRetryMessage() = runTest {
        val gate = DeviceAuthGate { DeviceAuthResult.Success }

        val access = requestMnemonic(gate, null, hasMnemonic = true, strings) { null }

        assertNull(access.words)
        assertNotNull(access.message)
    }

    @Test
    fun sensitiveActionIsAllowedOnlyAfterSuccessfulAuthentication() = runTest {
        val cases = listOf(
            Triple(DeviceAuthResult.Success, true, false),
            Triple(DeviceAuthResult.Cancelled, false, false),
            Triple(DeviceAuthResult.Unavailable("请先设置锁屏"), false, true),
            Triple(DeviceAuthResult.Failed("验证失败"), false, true),
        )
        for ((result, allowed, hasMessage) in cases) {
            val gate = DeviceAuthGate { result }

            val decision = requestDeviceAuth(gate, null)

            assertEquals(allowed, decision.allowed)
            assertEquals(hasMessage, decision.message != null)
        }
    }
}