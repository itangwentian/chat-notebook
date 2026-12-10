package com.chatnotebook.app.security

import android.app.Activity
import com.chatnotebook.app.R
import com.chatnotebook.app.data.AppStrings

/** 查看助记词请求的结果：要么得到明文，要么得到需要展示的提示。 */
internal data class MnemonicAccessResult(
    val words: List<String>? = null,
    val message: String? = null,
)

/**
 * 先完成系统身份验证，成功后才调用 [load] 读取助记词。
 * 取消、不可用、失败以及旧身份都不会解密或读取助记词。
 */
internal suspend fun requestMnemonic(
    gate: DeviceAuthGate,
    activity: Activity?,
    hasMnemonic: Boolean,
    strings: AppStrings,
    load: () -> List<String>?,
): MnemonicAccessResult {
    if (!hasMnemonic) {
        return MnemonicAccessResult(message = strings.get(R.string.mnemonic_legacy_identity))
    }
    return when (val result = gate.authenticate(activity)) {
        DeviceAuthResult.Success -> {
            val words = load()
            if (words.isNullOrEmpty()) {
                MnemonicAccessResult(message = strings.get(R.string.mnemonic_read_failed))
            } else {
                MnemonicAccessResult(words = words)
            }
        }

        DeviceAuthResult.Cancelled -> MnemonicAccessResult()
        is DeviceAuthResult.Unavailable -> MnemonicAccessResult(message = result.reason)
        is DeviceAuthResult.Failed -> MnemonicAccessResult(message = result.reason)
    }
}