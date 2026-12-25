package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduleNotificationHelperVaultIsolationTest {
    private lateinit var context: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var helper: ScheduleNotificationHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
        shadowOf(notificationManager).setNotificationsEnabled(true)
        helper = ScheduleNotificationHelper(context)
    }

    @Test
    fun postScheduledSmsOutcomeAlert_suppressesVaultedConversationEvenWhenAppUnlocked() =
        runTest {
            val scheduleUuid = "11111111-1111-4111-8111-111111111111"
            val posted =
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = scheduleUuid,
                    succeeded = false,
                    summaryText = "Failed to send to +15550100123",
                    isVaultedConversation = true,
                )

            assertFalse("Vaulted conversation must never post an outcome alert", posted)
            assertTrue(
                "No notification should be posted for vaulted conversation",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun postScheduledSmsOutcomeAlert_cancelsExistingNotificationWhenConversationBecomesVaulted() =
        runTest {
            val scheduleUuid = "22222222-2222-4222-8222-222222222222"
            val firstPosted =
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = scheduleUuid,
                    succeeded = false,
                    summaryText = "Needs attention",
                    isVaultedConversation = false,
                )
            assertTrue(firstPosted)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            val secondPosted =
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = scheduleUuid,
                    succeeded = false,
                    summaryText = "Needs attention",
                    isVaultedConversation = true,
                )
            assertFalse(secondPosted)
            assertTrue(
                "Existing notification should be cancelled when marked vaulted",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun postScheduledSmsOutcomeAlert_postsNormallyForPublicControlConversation() =
        runTest {
            val posted =
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = "33333333-3333-4333-8333-333333333333",
                    succeeded = true,
                    summaryText = "Scheduled message sent",
                    isVaultedConversation = false,
                )

            assertTrue("Public control conversation should still post outcome alert", posted)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        }
}
