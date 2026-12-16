package com.chatnotebook.app.reminder

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * 超级岛能力探测：焦点通知协议版本不低于 3 且应用焦点通知权限可用时才算支持。
 * 探测结果在进程内缓存，避免每次更新通知都跨进程查询；进程内权限或系统版本变化不再考虑，
 * 服务重建后会重新探测。任何异常一律视为不支持。
 */
internal object XiaomiSuperIslandSupport {
    private const val PROTOCOL_KEY = "notification_focus_protocol"
    private const val MIN_PROTOCOL = 3
    private const val FOCUS_URI = "content://miui.statusbar.notification.public"
    private const val METHOD_CAN_SHOW_FOCUS = "canShowFocus"
    private const val ARG_PACKAGE = "package"
    private const val KEY_CAN_SHOW_FOCUS = "canShowFocus"

    @Volatile
    private var cached: Boolean? = null

    fun isAvailable(context: Context): Boolean = cached ?: probe(context).also { cached = it }

    /** 判定规则：版本可读且不低于 3，且权限查询明确返回可用。 */
    internal fun isAvailable(protocolVersion: Int?, canShowFocus: Boolean?): Boolean =
        protocolVersion != null && protocolVersion >= MIN_PROTOCOL && canShowFocus == true

    private fun probe(context: Context): Boolean =
        isAvailable(readProtocol(context), queryCanShowFocus(context))

    private fun readProtocol(context: Context): Int? = runCatching {
        Settings.System.getInt(context.contentResolver, PROTOCOL_KEY, 0)
    }.getOrNull()

    private fun queryCanShowFocus(context: Context): Boolean? = runCatching {
        context.contentResolver.call(
            Uri.parse(FOCUS_URI),
            METHOD_CAN_SHOW_FOCUS,
            null,
            Bundle().apply { putString(ARG_PACKAGE, context.packageName) },
        )?.getBoolean(KEY_CAN_SHOW_FOCUS)
    }.getOrNull()
}
