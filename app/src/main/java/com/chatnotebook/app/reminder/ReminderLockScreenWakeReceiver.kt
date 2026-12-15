package com.chatnotebook.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.chatnotebook.app.data.PersistentChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 窗口进入或零点唤醒：恢复记录目录后重新评估锁屏展示。 */
class ReminderLockScreenWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderLockScreenController.ACTION_WAKE_UP) return
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                PersistentChatRepository.shared(appContext).restoreSavedDirectory()
                ReminderLockScreenController.sync(appContext)
            } catch (_: Exception) {
                // 目录不可用或系统限制时保持现状，等下次应用打开或开机重排。
            } finally {
                pending.finish()
            }
        }
    }
}
