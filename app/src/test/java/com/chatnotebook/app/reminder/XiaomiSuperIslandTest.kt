package com.chatnotebook.app.reminder

import android.app.Notification
import android.content.Context
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@Suppress("DEPRECATION")
class XiaomiSuperIslandTest {
    private lateinit var context: Context
    private val content = XiaomiIslandContent(frontTitle = "14:30", title = "旅行", content = "下午交周报")

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
    }

    private fun notification(): Notification =
        NotificationCompat.Builder(context, ReminderNotifications.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("旅行")
            .setContentText("下午交周报")
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .setVibrate(longArrayOf(0, 500))
            .build()

    @Test fun unavailableKeepsNotificationWithoutIslandExtras() {
        val original = notification()

        val attached = XiaomiSuperIsland.attach(
            context,
            original,
            content,
            ongoing = true,
            islandAvailable = false,
        )

        assertSame(original, attached)
        assertNull(attached.extras.getString(XiaomiSuperIslandParams.EXTRA_PARAM))
        assertFalse(attached.extras.containsKey(XiaomiSuperIslandParams.EXTRA_PICS))
    }

    @Test fun availableAddsIslandExtrasWithoutChangingOtherFields() {
        val original = notification()
        val channelBefore = original.channelId
        val soundBefore = original.sound
        val vibrateBefore = original.vibrate?.toList()
        val priorityBefore = original.priority
        val flagsBefore = original.flags

        val attached = XiaomiSuperIsland.attach(
            context,
            original,
            content,
            ongoing = true,
            islandAvailable = true,
        )

        assertNotNull(attached.extras.getString(XiaomiSuperIslandParams.EXTRA_PARAM))
        assertNotNull(attached.extras.getBundle(XiaomiSuperIslandParams.EXTRA_PICS))
        assertEquals(channelBefore, attached.channelId)
        assertEquals(soundBefore, attached.sound)
        assertEquals(vibrateBefore, attached.vibrate?.toList())
        assertEquals(priorityBefore, attached.priority)
        assertEquals(flagsBefore, attached.flags)
    }
}
