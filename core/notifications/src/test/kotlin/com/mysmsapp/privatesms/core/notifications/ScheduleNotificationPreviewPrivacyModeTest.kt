package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduleNotificationPreviewPrivacyModeTest {
    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
                exported = true
            }
        pm.addOrUpdateActivity(activityInfo)
        val launcherFilter =
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
    }

    private fun fakePreviewStore(mode: NotificationPreviewPrivacyMode): NotificationPreviewPreferencesStore =
        object : NotificationPreviewPreferencesStore {
            private val flow = MutableStateFlow(mode)

            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flow

            override suspend fun getMode(): NotificationPreviewPrivacyMode = flow.value
        }

    private fun unlockedVaultAuth(): VaultAuthSessionManager =
        VaultAuthSessionManager().apply {
            setAppLockEnabled(false)
        }

    private fun assertRedactedNotification(
        notification: Notification,
        expectedTitle: String,
        expectedText: String,
        forbiddenSnippets: List<String>,
        expectedDestination: String,
    ) {
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
        val title =
            notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val text =
            notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals(expectedTitle, title)
        assertEquals(expectedText, text)
        for (snippet in forbiddenSnippets) {
            assertFalse("Title leaked '$snippet'", title.contains(snippet))
            assertFalse("Text leaked '$snippet'", text.contains(snippet))
        }
        assertTrue(
            "Redacted schedule notification must attach 0 actions",
            notification.actions.isNullOrEmpty(),
        )
        val savedIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(
            expectedDestination,
            savedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )
    }

    @Test
    fun `HIDE_SENDER_AND_CONTENT redacts reminder and scheduled SMS alerts with zero actions when unlocked`() =
        runTest {
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = unlockedVaultAuth(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT),
                )

            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000001",
                    reminderType = ReminderType.BILL,
                    title = "Pay Sample Bank Card XX1234",
                    subtitle = "Sample Bank · Ref BILL0001",
                    reminderId = "rem-canary-1",
                    snoozeDurationMillis = 3_600_000L,
                ),
            )
            assertTrue(
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = "00000000-0000-4000-8000-000000000002",
                    succeeded = false,
                    summaryText = "Failed sending to Sample Contact (+15550100001)",
                    isVaultedConversation = false,
                ),
            )

            val notifications = notificationManager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val billNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_BILLS }
            val failedSmsNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_FAILED_MESSAGES }
            val canaries = listOf("Sample Bank", "XX1234", "BILL0001", "Sample Contact", "+15550100001")

            assertRedactedNotification(
                notification = billNotif,
                expectedTitle = "Bill reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = canaries,
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
            assertRedactedNotification(
                notification = failedSmsNotif,
                expectedTitle = "Scheduled message needs attention",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = canaries,
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
        }

    @Test
    fun `SHOW_SENDER_ONLY redacts hydrated bill and travel reminder alerts with zero actions`() =
        runTest {
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = unlockedVaultAuth(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY),
                )

            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000005",
                    reminderType = ReminderType.BILL,
                    title = "Pay Sample Bank Card XX1234",
                    subtitle = "₹12,500 due tomorrow · Ref BILL0001",
                    reminderId = "rem-sender-only-1",
                    snoozeDurationMillis = 3_600_000L,
                ),
            )
            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000006",
                    reminderType = ReminderType.TRAVEL,
                    title = "IndiGo 6E-204 DEL to BLR",
                    subtitle = "PNR ABC123 · Boarding 06:15",
                    reminderId = "rem-sender-only-2",
                ),
            )

            val notifications = notificationManager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val billNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_BILLS }
            val travelNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_REMINDERS }
            val canaries = listOf("Sample Bank", "XX1234", "12,500", "BILL0001", "IndiGo", "6E-204", "PNR", "ABC123")

            assertRedactedNotification(
                notification = billNotif,
                expectedTitle = "Bill reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = canaries,
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
            assertRedactedNotification(
                notification = travelNotif,
                expectedTitle = "Upcoming reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = canaries,
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
        }

    @Test
    fun `SHOW_SENDER_ONLY redacts scheduled SMS outcome alerts with zero actions`() =
        runTest {
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = unlockedVaultAuth(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY),
                )

            assertTrue(
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = "00000000-0000-4000-8000-000000000007",
                    succeeded = false,
                    summaryText = "Failed sending to Sample Contact (+15550100001)",
                    isVaultedConversation = false,
                ),
            )
            assertTrue(
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = "00000000-0000-4000-8000-000000000008",
                    succeeded = true,
                    summaryText = "Sent to Sample Contact (+15550100001)",
                    isVaultedConversation = false,
                ),
            )

            val notifications = notificationManager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val failedSmsNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_FAILED_MESSAGES }
            val sentSmsNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES }
            val canaries = listOf("Sample Contact", "+15550100001")

            assertRedactedNotification(
                notification = failedSmsNotif,
                expectedTitle = "Scheduled message needs attention",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = canaries,
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
            assertRedactedNotification(
                notification = sentSmsNotif,
                expectedTitle = "Scheduled message sent",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = canaries,
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
        }

    @Test
    fun `SHOW_FULL_PREVIEWS and HIDE_OTP_CODES keep unlocked schedule notifications unredacted with actions`() =
        runTest {
            for (mode in listOf(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS, NotificationPreviewPrivacyMode.HIDE_OTP_CODES)) {
                notificationManager.cancelAll()
                val helper =
                    ScheduleNotificationHelper(
                        context = context,
                        vaultAuthSessionManager = unlockedVaultAuth(),
                        previewPreferencesStore = fakePreviewStore(mode),
                    )

                assertTrue(
                    helper.postHydratedReminderAlert(
                        scheduleId = "00000000-0000-4000-8000-000000000011",
                        reminderType = ReminderType.BILL,
                        title = "Pay Sample Bank Card XX1234",
                        subtitle = "Sample Bank · Ref BILL0001",
                        reminderId = "rem-open-1",
                    ),
                )
                assertTrue(
                    helper.postScheduledSmsOutcomeAlert(
                        scheduleUuid = "00000000-0000-4000-8000-000000000012",
                        succeeded = false,
                        summaryText = "Failed sending to Sample Contact (+15550100001)",
                        isVaultedConversation = false,
                    ),
                )

                val notifications = notificationManager.activeNotifications.map { it.notification }
                assertEquals(2, notifications.size)
                val billNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_BILLS }
                val failedSmsNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_FAILED_MESSAGES }

                assertEquals("Pay Sample Bank Card XX1234", billNotif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
                assertEquals("Sample Bank · Ref BILL0001", billNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
                assertEquals("Expected 3 actions in $mode", 3, billNotif.actions?.size ?: 0)

                assertEquals(
                    "Failed sending to Sample Contact (+15550100001)",
                    failedSmsNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                )
                assertEquals("Expected Retry action in $mode", 1, failedSmsNotif.actions?.size ?: 0)
            }
        }

    @Test
    fun `throwing NotificationPreviewPreferencesStore getMode fails closed to redacted alerts with zero actions`() =
        runTest {
            val failingStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> =
                        MutableStateFlow(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)

                    override suspend fun getMode(): NotificationPreviewPrivacyMode = throw IOException("Encrypted DB unavailable")
                }
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = unlockedVaultAuth(),
                    previewPreferencesStore = failingStore,
                )

            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000021",
                    reminderType = ReminderType.TRAVEL,
                    title = "IndiGo 6E-204 DEL to BLR",
                    subtitle = "PNR ABC123 · Boarding 06:15",
                    reminderId = "rem-fail-1",
                ),
            )
            assertTrue(
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = "00000000-0000-4000-8000-000000000022",
                    succeeded = false,
                    summaryText = "Failed sending to Sample Contact (+15550100001)",
                    isVaultedConversation = false,
                ),
            )

            val notifications = notificationManager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val travelNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_REMINDERS }
            val failedSmsNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_FAILED_MESSAGES }

            assertRedactedNotification(
                notification = travelNotif,
                expectedTitle = "Upcoming reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = listOf("IndiGo", "6E-204", "PNR", "ABC123"),
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
            assertRedactedNotification(
                notification = failedSmsNotif,
                expectedTitle = "Scheduled message needs attention",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = listOf("Sample Contact", "+15550100001"),
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
        }

    @Test
    fun `throwing injected Lazy preview store provider fails closed to redacted alerts with zero actions`() =
        runTest {
            val unlockedAuth = unlockedVaultAuth()
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = Lazy { unlockedAuth },
                    previewPreferencesStore = Lazy { throw IllegalStateException("Store init failed") },
                )

            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000031",
                    reminderType = ReminderType.BILL,
                    title = "Pay Sample Bank Card XX1234",
                    subtitle = "Sample Bank · Ref BILL0001",
                    reminderId = "rem-lazy-1",
                ),
            )
            assertTrue(
                helper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = "00000000-0000-4000-8000-000000000032",
                    succeeded = true,
                    summaryText = "Sent to Sample Contact (+15550100001)",
                    isVaultedConversation = false,
                ),
            )

            val notifications = notificationManager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val billNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_BILLS }
            val sentSmsNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES }

            assertRedactedNotification(
                notification = billNotif,
                expectedTitle = "Bill reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = listOf("Sample Bank", "XX1234", "BILL0001"),
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
            assertRedactedNotification(
                notification = sentSmsNotif,
                expectedTitle = "Scheduled message sent",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = listOf("Sample Contact", "+15550100001"),
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
        }

    @Test
    fun `CancellationException from preview store getMode propagates instead of being swallowed`() =
        runTest {
            val cancellingStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> =
                        MutableStateFlow(NotificationPreviewPrivacyMode.DEFAULT)

                    override suspend fun getMode(): NotificationPreviewPrivacyMode = throw CancellationException("Cancelled")
                }
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = unlockedVaultAuth(),
                    previewPreferencesStore = cancellingStore,
                )

            var caughtCancellation = false
            try {
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000041",
                    reminderType = ReminderType.CUSTOM,
                    title = "Private reminder",
                    subtitle = "Secret detail",
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException to propagate", caughtCancellation)
            assertTrue(notificationManager.activeNotifications.isEmpty())
        }

    @Test
    fun `omitted previewPreferencesStore in test constructor preserves default unlocked behavior`() =
        runTest {
            val helper = ScheduleNotificationHelper(context, unlockedVaultAuth())
            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "00000000-0000-4000-8000-000000000051",
                    reminderType = ReminderType.CUSTOM,
                    title = "Dentist appointment",
                    subtitle = "3 PM tomorrow",
                    reminderId = "rem-default-1",
                ),
            )
            val notification = notificationManager.activeNotifications.single().notification
            assertEquals("Dentist appointment", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertEquals("3 PM tomorrow", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals(2, notification.actions?.size ?: 0)
        }
}
