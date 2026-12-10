package com.chatnotebook.app.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.chatnotebook.app.R
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.AppStrings
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** 系统身份验证的结果。 */
internal sealed interface DeviceAuthResult {
    data object Success : DeviceAuthResult
    data object Cancelled : DeviceAuthResult
    data class Unavailable(val reason: String) : DeviceAuthResult
    data class Failed(val reason: String) : DeviceAuthResult
}

/** 查看敏感身份材料前的系统级身份验证入口。 */
internal fun interface DeviceAuthGate {
    suspend fun authenticate(activity: Activity?): DeviceAuthResult
}

/** 敏感操作的验证决定：仅验证成功才允许继续；取消静默忽略，失败与不可用返回提示。 */
internal data class DeviceAuthDecision(
    val allowed: Boolean,
    val message: String? = null,
)

internal suspend fun requestDeviceAuth(
    gate: DeviceAuthGate,
    activity: Activity?,
): DeviceAuthDecision = when (val result = gate.authenticate(activity)) {
    DeviceAuthResult.Success -> DeviceAuthDecision(allowed = true)
    DeviceAuthResult.Cancelled -> DeviceAuthDecision(allowed = false)
    is DeviceAuthResult.Unavailable -> DeviceAuthDecision(allowed = false, message = result.reason)
    is DeviceAuthResult.Failed -> DeviceAuthDecision(allowed = false, message = result.reason)
}

internal enum class DeviceAuthMethod { Biometric, DeviceCredential, Unavailable }

/** 按设备能力选择验证方式：无锁屏不可验证；有生物识别优先系统生物识别提示，否则使用锁屏凭据。 */
internal fun selectAuthMethod(biometricReady: Boolean, deviceSecure: Boolean): DeviceAuthMethod = when {
    !deviceSecure -> DeviceAuthMethod.Unavailable
    biometricReady -> DeviceAuthMethod.Biometric
    else -> DeviceAuthMethod.DeviceCredential
}

/** 把系统生物识别错误码映射为可操作的界面结果。 */
internal fun authErrorResult(errorCode: Int, message: String?, strings: AppStrings): DeviceAuthResult = when (errorCode) {
    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
    BiometricPrompt.ERROR_USER_CANCELED,
    BiometricPrompt.ERROR_CANCELED,
    -> DeviceAuthResult.Cancelled

    BiometricPrompt.ERROR_LOCKOUT ->
        DeviceAuthResult.Failed(strings.get(R.string.auth_locked_out))

    BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
        DeviceAuthResult.Failed(strings.get(R.string.auth_locked_permanently))

    BiometricPrompt.ERROR_NO_BIOMETRICS ->
        DeviceAuthResult.Unavailable(strings.get(R.string.auth_no_biometrics))

    BiometricPrompt.ERROR_HW_NOT_PRESENT ->
        DeviceAuthResult.Unavailable(strings.get(R.string.auth_hw_missing))

    BiometricPrompt.ERROR_HW_UNAVAILABLE ->
        DeviceAuthResult.Unavailable(strings.get(R.string.auth_hw_unavailable))

    BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED ->
        DeviceAuthResult.Unavailable(strings.get(R.string.auth_security_update))

    BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL ->
        DeviceAuthResult.Unavailable(strings.get(R.string.auth_no_credential))

    BiometricPrompt.ERROR_TIMEOUT ->
        DeviceAuthResult.Failed(strings.get(R.string.auth_timeout))

    else -> DeviceAuthResult.Failed(
        message?.takeIf { it.isNotBlank() } ?: strings.get(R.string.auth_failed),
    )
}

/** 使用 AndroidX Biometric 与锁屏凭据完成系统身份验证。 */
internal class BiometricDeviceAuthGate(context: Context) : DeviceAuthGate {
    private val context = context.applicationContext
    private val strings: AppStrings = AndroidAppStrings(context.applicationContext)

    override suspend fun authenticate(activity: Activity?): DeviceAuthResult {
        val host = activity as? FragmentActivity
            ?: return DeviceAuthResult.Unavailable(strings.get(R.string.auth_ui_unsupported))
        val deviceSecure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        val biometricReady = BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        return when (selectAuthMethod(biometricReady, deviceSecure)) {
            DeviceAuthMethod.Unavailable ->
                DeviceAuthResult.Unavailable(strings.get(R.string.auth_no_credential))

            DeviceAuthMethod.DeviceCredential -> awaitDeviceCredential(host)
            DeviceAuthMethod.Biometric -> awaitBiometric(host)
        }
    }

    private suspend fun awaitBiometric(host: FragmentActivity): DeviceAuthResult =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (continuation.isActive) continuation.resume(DeviceAuthResult.Success)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (continuation.isActive) {
                            continuation.resume(authErrorResult(errorCode, errString.toString(), strings))
                        }
                    }
                }
                val prompt = BiometricPrompt(host, ContextCompat.getMainExecutor(host), callback)
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(strings.get(R.string.auth_title))
                    .setSubtitle(strings.get(R.string.auth_subtitle))
                    .apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            setAllowedAuthenticators(
                                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            setDeviceCredentialAllowed(true)
                        }
                    }
                    .build()
                try {
                    prompt.authenticate(info)
                } catch (error: Exception) {
                    if (continuation.isActive) {
                        continuation.resume(
                            DeviceAuthResult.Unavailable(
                                strings.get(
                                    R.string.auth_unavailable_detail,
                                    error.message ?: strings.get(R.string.cloud_unknown_error),
                                ),
                            ),
                        )
                    }
                }
            }
        }

    @Suppress("DEPRECATION")
    private suspend fun awaitDeviceCredential(host: FragmentActivity): DeviceAuthResult {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
            ?: return DeviceAuthResult.Unavailable(strings.get(R.string.auth_no_keyguard))
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            strings.get(R.string.auth_title),
            strings.get(R.string.auth_subtitle),
        ) ?: return DeviceAuthResult.Unavailable(strings.get(R.string.auth_no_credential))
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                var launcher: ActivityResultLauncher<Intent>? = null
                val key = "chat-notebook-device-credential-${System.nanoTime()}"
                val registered = host.activityResultRegistry.register(
                    key,
                    object : ActivityResultContract<Intent, Boolean>() {
                        override fun createIntent(context: Context, input: Intent): Intent = input

                        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
                            resultCode == Activity.RESULT_OK
                    },
                ) { confirmed ->
                    launcher?.unregister()
                    if (continuation.isActive) {
                        continuation.resume(
                            if (confirmed) DeviceAuthResult.Success else DeviceAuthResult.Cancelled,
                        )
                    }
                }
                launcher = registered
                continuation.invokeOnCancellation { registered.unregister() }
                try {
                    registered.launch(intent)
                } catch (error: Exception) {
                    registered.unregister()
                    if (continuation.isActive) {
                        continuation.resume(
                            DeviceAuthResult.Unavailable(
                                strings.get(
                                    R.string.auth_open_failed,
                                    error.message ?: strings.get(R.string.cloud_unknown_error),
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }
}