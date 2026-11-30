package com.chatnotebook.app.data.sync

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.UUID

private const val DEVICE_ID_PREFIX = "chat-notebook-device:"
private const val DEVICE_IDENTITY_PREFS = "device_identity"
private const val DEVICE_ID_FALLBACK_KEY = "device_id_fallback"

/**
 * 稳定的设备标识：优先由 ANDROID_ID 派生，缺失时退化为持久化随机值。
 * 它与云端身份无关，清除云端身份不会重置。
 */
internal fun deviceId(context: Context): String {
    val androidId = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
    }.getOrNull()
    if (!androidId.isNullOrBlank()) return stableDeviceCode(DEVICE_ID_PREFIX + androidId)
    // ANDROID_ID 缺失时退化为本机随机值；该回退值随应用卸载丢失，无法跨重装识别。
    val prefs = context.getSharedPreferences(DEVICE_IDENTITY_PREFS, Context.MODE_PRIVATE)
    prefs.getString(DEVICE_ID_FALLBACK_KEY, null)?.let { return it }
    val generated = UUID.randomUUID().toString().replace("-", "")
    prefs.edit().putString(DEVICE_ID_FALLBACK_KEY, generated).apply()
    return generated
}

internal fun devicePlatform(): String = "android"

/**
 * 由设备上跨卸载重装保持不变的标识派生设备码，只用于识别“同一台物理设备”。
 * 它 MUST NOT 单独作为认证凭据。
 */
internal fun stableDeviceCode(seed: String?): String = sha256(seed.orEmpty().toByteArray())

/** 优先使用用户可见的系统设备名，其次使用“厂商 型号”，避免只显示型号代号。 */
internal fun deviceNameOf(context: Context): String = readableDeviceName(
    systemName = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull(),
    manufacturer = Build.MANUFACTURER,
    model = Build.MODEL,
)

internal fun readableDeviceName(systemName: String?, manufacturer: String, model: String): String {
    systemName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(60) }
    val maker = manufacturer.meaningful()
    val device = model.meaningful()
    val combined = when {
        device.isEmpty() -> maker
        maker.isEmpty() || device.startsWith(maker, ignoreCase = true) -> device
        else -> "$maker $device"
    }
    val name = combined.ifBlank { "Android" }
        .replace('_', ' ')
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ") { it.replaceFirstChar { char -> char.uppercase() } }
    return name.take(60)
}

private fun String.meaningful(): String =
    trim().takeUnless { it.isEmpty() || it.equals("unknown", ignoreCase = true) }.orEmpty()