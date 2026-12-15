package com.chatnotebook.app.reminder

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.chatnotebook.app.data.PersistentChatRepository
import com.chatnotebook.app.data.ReminderPreview
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 持有锁屏常驻提醒的前台服务：收集待触发提醒，按窗口筛选，
 * 熄屏时推进轮换、亮屏与系统时间变化时按当前时间刷新。
 */
class ReminderLockScreenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository by lazy { PersistentChatRepository.shared(this) }
    private val settings by lazy { ReminderLockScreenSettings(this) }

    private var reminders: List<ReminderPreview> = emptyList()
    private var window: List<ReminderPreview> = emptyList()
    private var current: ReminderPreview? = null
    private var observeJob: Job? = null
    private var stopJob: Job? = null
    private var receiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        registerSystemReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 必须立即进入前台；已有内容时沿用当前提醒，避免占位文案闪现。
        startForeground(
            ReminderLockScreenNotifications.NOTIFICATION_ID,
            currentNotification() ?: ReminderLockScreenNotifications.placeholder(this),
        )
        if (!settings.enabled() || !ReminderLockScreenNotifications.available(this)) {
            stopNow()
            return START_NOT_STICKY
        }
        observeReminders()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        receiver?.let { runCatching { unregisterReceiver(it) } }
        receiver = null
        observeJob = null
        scope.cancel()
        super.onDestroy()
    }

    private fun observeReminders() {
        if (observeJob?.isActive == true) return
        observeJob = scope.launch {
            repository.scheduledReminders().collectLatest { list ->
                reminders = list
                refresh(advance = false)
            }
        }
    }

    /**
     * 所有刷新路径都按当前时间重算窗口：当前提醒仍在窗口内就保持，
     * 否则按替换规则切换；窗口为空时立即移除通知并停止服务。
     */
    private fun refresh(advance: Boolean) {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val pending = windowPendingReminders(reminders, now, zone)
        if (pending.isEmpty()) {
            scheduleStop()
            return
        }
        stopJob?.cancel()
        window = pending
        val currentId = current?.id ?: settings.lastShownReminderId()
        val next = if (advance) {
            val nextId = nextReminderId(pending, currentId)
            pending.firstOrNull { it.id == nextId }
        } else {
            pending.firstOrNull { it.id == currentId }
                ?: pending.firstOrNull { it.id == replacementReminderId(pending, current?.triggerAt) }
        } ?: pending.first()
        current = next
        settings.setLastShownReminderId(next.id)
        if (!ReminderLockScreenNotifications.show(this, next, now, zone, positionOf(next), pending.size)) {
            stopNow()
        }
    }

    private fun positionOf(reminder: ReminderPreview): Int =
        window.indexOfFirst { it.id == reminder.id } + 1

    private fun currentNotification(): Notification? {
        val reminder = current ?: return null
        if (window.isEmpty()) return null
        return ReminderLockScreenNotifications.build(
            this,
            reminder,
            System.currentTimeMillis(),
            ZoneId.systemDefault(),
            positionOf(reminder),
            window.size,
        )
    }

    /**
     * 恢复记录目录会短暂清空提醒表，空窗口先等一拍再确认，
     * 避免服务被瞬时空数据误停、丢掉熄屏轮换与唤醒监听。
     */
    private fun scheduleStop() {
        if (stopJob?.isActive == true) return
        stopJob = scope.launch {
            delay(EMPTY_STOP_GRACE_MS)
            stopJob = null
            if (windowPendingReminders(reminders, System.currentTimeMillis(), ZoneId.systemDefault()).isEmpty()) {
                stopNow()
            }
        }
    }

    private fun stopNow() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        // 用 notify() 更新过的通知可能已不带前台标记，stopForeground 清不掉，这里显式移除。
        getSystemService(NotificationManager::class.java)
            ?.cancel(ReminderLockScreenNotifications.NOTIFICATION_ID)
        stopSelf()
    }

    private fun registerSystemReceiver() {
        if (receiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        val created = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // 熄屏时提前推进，下一次点亮锁屏时已经是下一条内容。
                if (intent.action == Intent.ACTION_SCREEN_OFF) refresh(advance = true) else refresh(advance = false)
            }
        }
        receiver = created
        ContextCompat.registerReceiver(this, created, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private companion object {
        const val EMPTY_STOP_GRACE_MS = 2_000L
    }
}
