package com.chatnotebook.app.reminder

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ReminderLockScreenSettingsTest {
    private lateinit var context: Context

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test fun enabledByDefault() {
        assertTrue(ReminderLockScreenSettings(context).enabled())
    }

    @Test fun disabledStateIsPersisted() {
        ReminderLockScreenSettings(context).setEnabled(false)

        assertFalse(ReminderLockScreenSettings(context).enabled())
    }

    @Test fun storesAndClearsRotationPosition() {
        val settings = ReminderLockScreenSettings(context)
        assertNull(settings.lastShownReminderId())

        settings.setLastShownReminderId("r1")
        assertEquals("r1", ReminderLockScreenSettings(context).lastShownReminderId())

        settings.clearLastShownReminderId()
        assertNull(ReminderLockScreenSettings(context).lastShownReminderId())
    }
}
