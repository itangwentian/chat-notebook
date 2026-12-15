package com.chatnotebook.app.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.chatnotebook.app.compliance.PrivacyConsent
import com.chatnotebook.app.data.PersistentChatRepository
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * 锁屏常驻展示的统一入口：按开关、隐私同意、通知可用性、记录目录与窗口内容
 * 决定启动或停止前台服务，并注册进入窗口/下次零点的唤醒闹钟。
 */
object ReminderLockScreenController {

    suspend fun sync(context: Context) {
        val app = context.applicationContext
        val settings = ReminderLockScreenSettings(app)
        val blocked = !settings.enabled() ||
            !PrivacyConsent.isAccepted(app) ||
            !ReminderLockScreenNotifications.available(app)
        val repository = PersistentChatRepository.shared(app)
        val reminders = if (blocked || !repository.directoryReady.value) {
            null
        } else {
            try {
                repository.scheduledReminders().first()
            } catch (cancelled: CancellationException) {
                // 协程被取消只代表这次不必再算，不能当成“没有提醒”去停掉正在展示的服务。
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        val plan = lockScreenPlan(
            reminders = reminders,
            blocked = blocked,
            now = System.currentTimeMillis(),
            zone = ZoneId.systemDefault(),
        )
        if (plan.show) start(app) else stop(app)
        val next = plan.nextSyncAt
        if (next != null) scheduleWakeUp(app, next) else cancelWakeUp(app)
    }

    private fun start(context: Context) {
        val intent = Intent(context, ReminderLockScreenService::class.java)
        // 后台启动前台服务可能被系统拦截；拦截后由下一次亮屏、广播或打开应用兜底。
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    private fun stop(context: Context) {
        runCatching { context.stopService(Intent(context, ReminderLockScreenService::class.java)) }
        runCatching {
            context.getSystemService(android.app.NotificationManager::class.java)
                .cancel(ReminderLockScreenNotifications.NOTIFICATION_ID)
        }
    }

    /** 固定 requestCode 的同一个闹钟，重复调用先取消再设置，避免堆积。 */
    fun scheduleWakeUp(context: Context, triggerAt: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = wakeUpIntent(context)
        alarms.cancel(pending)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        runCatching {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        }
    }

    fun cancelWakeUp(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        alarms.cancel(wakeUpIntent(context))
    }

    private fun wakeUpIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            WAKE_UP_REQUEST_CODE,
            Intent(context, ReminderLockScreenWakeReceiver::class.java).setAction(ACTION_WAKE_UP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    const val ACTION_WAKE_UP = "com.chatnotebook.app.action.REMINDER_LOCK_SCREEN_SYNC"
    private const val WAKE_UP_REQUEST_CODE = 0x4C54
}
