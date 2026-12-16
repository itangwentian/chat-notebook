package com.chatnotebook.app.reminder

import android.app.Notification
import android.content.Context

/** 超级岛适配的统一入口：能力可用时把岛参数写进通知 extras，其余字段保持不变。 */
internal object XiaomiSuperIsland {
    /**
     * 返回同一个通知对象：可用时附加 [XiaomiSuperIslandParams] 的 extras，不可用时原样返回。
     * [islandAvailable] 默认按当前设备探测，测试可显式传入以覆盖两条分支。
     */
    fun attach(
        context: Context,
        notification: Notification,
        content: XiaomiIslandContent,
        ongoing: Boolean,
        islandAvailable: Boolean = XiaomiSuperIslandSupport.isAvailable(context),
    ): Notification {
        if (!islandAvailable) return notification
        notification.extras.putAll(XiaomiSuperIslandParams.extras(context, content, ongoing))
        return notification
    }
}
