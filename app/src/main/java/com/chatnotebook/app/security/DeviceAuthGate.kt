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
internal fun authErrorResult(errorCode: Int, message: String?): DeviceAuthResult = when (errorCode) {
    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
    BiometricPrompt.ERROR_USER_CANCELED,
    BiometricPrompt.ERROR_CANCELED,
    -> DeviceAuthResult.Cancelled

    BiometricPrompt.ERROR_LOCKOUT ->
        DeviceAuthResult.Failed("生物识别尝试次数过多，请稍后重试或使用锁屏密码")

    BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
        DeviceAuthResult.Failed("生物识别已被系统锁定，请先在系统设置中解锁或改用锁屏密码")

    BiometricPrompt.ERROR_NO_BIOMETRICS ->
        DeviceAuthResult.Unavailable("尚未录入指纹或人脸，请改用锁屏密码")

    BiometricPrompt.ERROR_HW_NOT_PRESENT ->
        DeviceAuthResult.Unavailable("设备不支持生物识别，请改用锁屏密码")

    BiometricPrompt.ERROR_HW_UNAVAILABLE ->
        DeviceAuthResult.Unavailable("生物识别暂时不可用，请稍后重试或使用锁屏密码")

    BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED ->
        DeviceAuthResult.Unavailable("需要更新系统安全组件后才能使用生物识别")

    BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL ->
        DeviceAuthResult.Unavailable("请先在系统设置中设置锁屏密码、图案或指纹")

    BiometricPrompt.ERROR_TIMEOUT ->
        DeviceAuthResult.Failed("系统身份验证超时，请重试")

    else -> DeviceAuthResult.Failed(message?.takeIf { it.isNotBlank() } ?: "系统身份验证失败，请重试")
}

/** 使用 AndroidX Biometric 与锁屏凭据完成系统身份验证。 */
internal class BiometricDeviceAuthGate(private val context: Context) : DeviceAuthGate {
    override suspend fun authenticate(activity: Activity?): DeviceAuthResult {
        val host = activity as? FragmentActivity
            ?: return DeviceAuthResult.Unavailable("当前界面不支持系统身份验证，请重试")
        val deviceSecure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        val biometricReady = BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        return when (selectAuthMethod(biometricReady, deviceSecure)) {
            DeviceAuthMethod.Unavailable ->
                DeviceAuthResult.Unavailable("请先在系统设置中设置锁屏密码、图案或指纹")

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
                            continuation.resume(authErrorResult(errorCode, errString.toString()))
                        }
                    }
                }
                val prompt = BiometricPrompt(host, ContextCompat.getMainExecutor(host), callback)
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("验证身份")
                    .setSubtitle("查看助记词前需要验证系统身份")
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
                            DeviceAuthResult.Unavailable("系统身份验证不可用：${error.message ?: "未知错误"}"),
                        )
                    }
                }
            }
        }

    @Suppress("DEPRECATION")
    private suspend fun awaitDeviceCredential(host: FragmentActivity): DeviceAuthResult {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
            ?: return DeviceAuthResult.Unavailable("系统不支持锁屏验证")
        val intent = keyguard.createConfirmDeviceCredentialIntent("验证身份", "查看助记词前需要验证系统身份")
            ?: return DeviceAuthResult.Unavailable("请先在系统设置中设置锁屏密码、图案或指纹")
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
                            DeviceAuthResult.Unavailable("无法打开系统验证：${error.message ?: "未知错误"}"),
                        )
                    }
                }
            }
        }
    }
}