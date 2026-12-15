package com.chatnotebook.app.reminder

import android.content.Context

/** 锁屏提醒的本地开关与轮换位置；只保存在本机，不参与同步。 */
class ReminderLockScreenSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** 默认开启：同意隐私政策且窗口内有提醒时直接展示。 */
    fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** 上次展示的提醒 id；是否沿用由调用方按“是否仍在窗口内”判断。 */
    fun lastShownReminderId(): String? = prefs.getString(KEY_LAST_SHOWN_ID, null)

    fun setLastShownReminderId(reminderId: String) {
        prefs.edit().putString(KEY_LAST_SHOWN_ID, reminderId).apply()
    }

    fun clearLastShownReminderId() {
        prefs.edit().remove(KEY_LAST_SHOWN_ID).apply()
    }

    private companion object {
        const val PREFERENCES = "reminder_lock_screen"
        const val KEY_ENABLED = "enabled"
        const val KEY_LAST_SHOWN_ID = "last_shown_reminder_id"
    }
}
