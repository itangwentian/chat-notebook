package com.chatnotebook.app.reminder

import android.app.NotificationManager
import android.content.Context
import com.chatnotebook.app.R
import com.chatnotebook.app.data.DEFAULT_REMINDER_BODY
import com.chatnotebook.app.data.ReminderDelivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ReminderNotificationLocalizationTest {

    private val delivery = ReminderDelivery(
        reminderId = "r1",
        sessionId = "s1",
        sessionTitle = "Work",
        messageId = null,
        body = DEFAULT_REMINDER_BODY,
    )

    @Test fun chineseNotificationTextAndChannel() {
        assertLocalized(channelName = "定时提醒", body = "你设置的提醒时间到了", language = "zh")
    }

    @Test @Config(qualifiers = "en-rUS")
    fun englishNotificationTextAndChannel() {
        assertLocalized(channelName = "Reminders", body = "It is time for the reminder you set", language = "en")
        val body = ReminderNotifications.notificationBody(context(), delivery)
        assertFalse(body, body.any { it.code in 0x4E00..0x9FFF })
    }

    @Test @Config(qualifiers = "ja-rJP")
    fun japaneseNotificationTextAndChannel() {
        assertLocalized(channelName = "リマインダー", body = "設定したリマインダーの時刻です", language = "ja")
    }

    @Test @Config(qualifiers = "en-rUS")
    fun messageBodyIsNotTranslated() {
        val withMessage = delivery.copy(messageId = "m1", body = "Call mom at 3pm")
        assertEquals("Call mom at 3pm", ReminderNotifications.notificationBody(context(), withMessage))
    }

    private fun assertLocalized(channelName: String, body: String, language: String) {
        val context = context()
        ReminderNotifications.ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = requireNotNull(manager.getNotificationChannel(ReminderNotifications.CHANNEL_ID))
        assertEquals(channelName, channel.name.toString())
        assertEquals(context.getString(R.string.reminder_channel_description), channel.description)
        assertEquals(body, ReminderNotifications.notificationBody(context, delivery))
        assertTrue("language=$language", channel.description.isNotBlank())
    }

    private fun context(): Context = RuntimeEnvironment.getApplication()
}
