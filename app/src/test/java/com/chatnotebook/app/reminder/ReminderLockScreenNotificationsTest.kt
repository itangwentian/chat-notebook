package com.chatnotebook.app.reminder

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.chatnotebook.app.MainActivity
import com.chatnotebook.app.data.ReminderPreview
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ReminderLockScreenNotificationsTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private lateinit var context: Context
    private lateinit var manager: NotificationManager

    private fun at(text: String): Long =
        LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private val reminder = ReminderPreview(
        id = "r1",
        sessionId = "s1",
        messageId = "m1",
        triggerAt = at("2026-12-15T14:30"),
        text = "下午交周报",
        sessionTitle = "旅行",
    )

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        manager = context.getSystemService(NotificationManager::class.java)
    }

    @Test fun postsSilentOngoingNotification() {
        val shown = ReminderLockScreenNotifications.show(
            context,
            reminder,
            now = at("2026-12-15T09:00"),
            zone = zone,
            position = 1,
            total = 1,
        )

        assertTrue(shown)
        val posted = shadowOf(manager).getNotification(ReminderLockScreenNotifications.NOTIFICATION_ID)
        assertEquals("14:30 · 旅行", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("下午交周报", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(Notification.VISIBILITY_PUBLIC, posted.visibility)
        assertNull(posted.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    @Test fun channelIsDefaultPriorityButSilent() {
        ReminderLockScreenNotifications.show(
            context,
            reminder,
            now = at("2026-12-15T09:00"),
            zone = zone,
            position = 1,
            total = 1,
        )

        val channel = manager.getNotificationChannel(ReminderLockScreenNotifications.CHANNEL_ID)
        // 低重要性渠道的静默通知在 Android 15 锁屏上不渲染，只能用默认重要性 + 无声无震动。
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertFalse(channel.canShowBadge())
        assertEquals(Notification.VISIBILITY_PUBLIC, channel.lockscreenVisibility)
    }

    @Test fun nextDayReminderIsMarkedAsTomorrow() {
        val nextDay = reminder.copy(triggerAt = at("2026-12-16T00:01"))

        ReminderLockScreenNotifications.show(
            context,
            nextDay,
            now = at("2026-12-15T23:55"),
            zone = zone,
            position = 1,
            total = 2,
        )

        val posted = shadowOf(manager).getNotification(ReminderLockScreenNotifications.NOTIFICATION_ID)
        assertEquals("明日 00:01 · 旅行", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("第 1 条 / 共 2 条", posted.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
    }

    @Test fun contentIntentRoutesToConversationAndMessage() {
        ReminderLockScreenNotifications.show(
            context,
            reminder,
            now = at("2026-12-15T09:00"),
            zone = zone,
            position = 1,
            total = 1,
        )

        val posted = shadowOf(manager).getNotification(ReminderLockScreenNotifications.NOTIFICATION_ID)
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(ReminderNotifications.Route("s1", "m1"), ReminderNotifications.consumeRoute(intent))
    }

    @Test fun disabledNotificationsSkipPosting() {
        shadowOf(manager).setNotificationsEnabled(false)

        val shown = ReminderLockScreenNotifications.show(
            context,
            reminder,
            now = at("2026-12-15T09:00"),
            zone = zone,
            position = 1,
            total = 1,
        )

        assertFalse(shown)
        assertNull(shadowOf(manager).getNotification(ReminderLockScreenNotifications.NOTIFICATION_ID))
    }
}
