package com.chatnotebook.app.reminder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.chatnotebook.app.MainActivity
import com.chatnotebook.app.R
import com.chatnotebook.app.data.ReminderPreview
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 锁屏常驻提醒的渠道与通知构建；低调展示，不发声、不震动、不点亮屏幕。 */
object ReminderLockScreenNotifications {
    const val CHANNEL_ID = "reminder_lockscreen_v2"

    /** 与到点通知的 `reminderId.hashCode()` 区分开，避免相互覆盖。 */
    const val NOTIFICATION_ID = 0x4C53

    private const val CONTENT_REQUEST_CODE = 0x4C53
    private const val ACTION_OPEN = "com.chatnotebook.app.action.LOCK_SCREEN_REMINDER"
    private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.reminder_lockscreen_channel_name),
                // 低重要性渠道的静默通知在 Android 15 锁屏上不渲染，因此用默认重要性
                // 但显式清空声音与震动，既能在锁屏可见又不打扰用户。
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.reminder_lockscreen_channel_description)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    /** 通知权限、应用通知总开关与渠道都被系统允许时才展示。 */
    fun available(context: Context): Boolean {
        if (!ReminderNotifications.allowed(context)) return false
        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(CHANNEL_ID)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** 发布或更新常驻通知；不可用时返回 false 且不留下内容。 */
    fun show(
        context: Context,
        reminder: ReminderPreview,
        now: Long,
        zone: ZoneId,
        position: Int,
        total: Int,
        islandAvailable: Boolean = XiaomiSuperIslandSupport.isAvailable(context),
    ): Boolean {
        ensureChannel(context)
        if (!available(context)) return false
        val notification = build(context, reminder, now, zone, position, total, islandAvailable)
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        return true
    }

    /**
     * [islandAvailable] 默认按当前设备探测超级岛能力，测试可显式传入以覆盖两条分支；
     * 每次更新都重新写入完整岛参数，轮换、亮屏刷新与跨天因此自动同步到岛上。
     */
    fun build(
        context: Context,
        reminder: ReminderPreview,
        now: Long,
        zone: ZoneId,
        position: Int,
        total: Int,
        islandAvailable: Boolean = XiaomiSuperIslandSupport.isAvailable(context),
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title(context, reminder, now, zone))
            .setContentText(reminder.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reminder.text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            // 渠道已经静音，这里再声明本条通知静默，避免个别定制系统按渠道默认重要性发声或震动。
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(contentIntent(context, reminder))
        if (total > 1) {
            builder.setSubText(
                context.getString(R.string.reminder_lockscreen_position, position, total),
            )
        }
        return XiaomiSuperIsland.attach(
            context,
            builder.build(),
            XiaomiIslandContent(
                frontTitle = displayTime(context, reminder, now, zone),
                title = reminder.sessionTitle,
                content = reminder.text,
            ),
            ongoing = true,
            islandAvailable = islandAvailable,
        )
    }

    /** 启动前台服务后、数据尚未就绪时的占位通知。 */
    fun placeholder(context: Context): Notification {
        ensureChannel(context)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(context.getString(R.string.reminder_lockscreen_channel_name))
            .setContentText(context.getString(R.string.reminder_lockscreen_placeholder))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .build()
    }

    /** 标题：`HH:mm · 会话标题`；触发时间不在当天时带“明日”前缀。 */
    internal fun title(
        context: Context,
        reminder: ReminderPreview,
        now: Long,
        zone: ZoneId,
    ): String = context.getString(
        R.string.reminder_lockscreen_title,
        displayTime(context, reminder, now, zone),
        reminder.sessionTitle,
    )

    /** 时间的展示文案：`HH:mm`，跨天时带「明日」前缀；通知标题与岛内容共用。 */
    private fun displayTime(
        context: Context,
        reminder: ReminderPreview,
        now: Long,
        zone: ZoneId,
    ): String {
        val timeText = Instant.ofEpochMilli(reminder.triggerAt).atZone(zone).format(TIME_FORMAT)
        return if (isNextDay(reminder.triggerAt, now, zone)) {
            context.getString(R.string.reminder_lockscreen_time_tomorrow, timeText)
        } else {
            timeText
        }
    }

    private fun contentIntent(context: Context, reminder: ReminderPreview): PendingIntent =
        PendingIntent.getActivity(
            context,
            CONTENT_REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(ReminderNotifications.EXTRA_SESSION_ID, reminder.sessionId)
                reminder.messageId?.let { putExtra(ReminderNotifications.EXTRA_MESSAGE_ID, it) }
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
