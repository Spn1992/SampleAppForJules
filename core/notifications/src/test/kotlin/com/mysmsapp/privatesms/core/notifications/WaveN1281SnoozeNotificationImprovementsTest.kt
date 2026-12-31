package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1281SnoozeNotificationImprovementsTest {
    private lateinit var context: Application
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        shadowOf(notificationManager).setNotificationsEnabled(true)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `NotificationShadeSnoozeDuration parsing and NotificationActionSlotsConfig flags work across all presets`() {
        assertEquals(NotificationShadeSnoozeDuration.FIFTEEN_MINUTES, NotificationShadeSnoozeDuration.fromStorageValue("15M"))
        assertEquals(NotificationShadeSnoozeDuration.THIRTY_MINUTES, NotificationShadeSnoozeDuration.fromStorageValue("30m"))
        assertEquals(NotificationShadeSnoozeDuration.ONE_HOUR, NotificationShadeSnoozeDuration.fromStorageValue("1H"))
        assertEquals(NotificationShadeSnoozeDuration.THREE_HOURS, NotificationShadeSnoozeDuration.fromStorageValue("3H"))
        assertEquals(NotificationShadeSnoozeDuration.EIGHT_HOURS, NotificationShadeSnoozeDuration.fromStorageValue("8H"))
        assertEquals(NotificationShadeSnoozeDuration.ONE_HOUR, NotificationShadeSnoozeDuration.fromStorageValue("unknown"))
        assertEquals(
            NotificationShadeSnoozeDuration.THREE_HOURS.durationMillis,
            NotificationActionContract.resolveShadeSnoozeDurationMillis(
                NotificationShadeSnoozeDuration.THREE_HOURS.durationMillis,
            ),
        )
        assertEquals(
            NotificationShadeSnoozeDuration.DEFAULT.durationMillis,
            NotificationActionContract.resolveShadeSnoozeDurationMillis(-1L),
        )

        assertFalse(NotificationActionSlotsConfig.DEFAULT.hasSnoozeAction)
        assertTrue(NotificationActionSlotsConfig.DEFAULT.isDefault)

        val snoozeConfig =
            NotificationActionSlotsConfig.fromRawSlots(
                slot1Raw = "REPLY",
                slot2Raw = "SNOOZE",
                slot3Raw = "MARK_AS_READ",
                muteDurationRaw = null,
                snoozeDurationRaw = "3H",
            )
        assertTrue(snoozeConfig.hasSnoozeAction)
        assertFalse(snoozeConfig.isDefault)
        assertEquals(NotificationShadeSnoozeDuration.THREE_HOURS, snoozeConfig.defaultSnoozeDuration)
    }

    @Test
    @Suppress("LongMethod")
    fun `dispatcher renders configured snooze duration label and attaches EXTRA_MESSAGE_URI and EXTRA_DISPLAY_TITLE`() =
        runTest {
            val now = 1_800_000_000_000L
            db.appMetadataDao().upsertValue(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1,
                NotificationActionSlotOption.REPLY.storageValue,
                now,
            )
            db.appMetadataDao().upsertValue(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2,
                NotificationActionSlotOption.SNOOZE.storageValue,
                now,
            )
            db.appMetadataDao().upsertValue(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3,
                NotificationActionSlotOption.MARK_AS_READ.storageValue,
                now,
            )
            db.appMetadataDao().upsertValue(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION,
                NotificationShadeSnoozeDuration.THIRTY_MINUTES.storageValue,
                now,
            )

            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = db.appMetadataDao(),
                            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/777"),
                    sender = "+15550000777",
                    body = "See you at noon",
                    subId = 1,
                    threadId = 777L,
                    senderDisplayName = "Priya",
                    category = SmsCategory.PERSONAL,
                )

                val notification = findNotificationByTitle("Priya")
                val titles = notification.actions.orEmpty().map { it.title.toString() }
                assertEquals(listOf("Reply", "Snooze 30m", "Mark as read"), titles)

                val snoozeShadow = shadowOf(notification.actions[1].actionIntent)
                assertTrue((snoozeShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
                val intent = snoozeShadow.savedIntent
                assertEquals(NotificationActionContract.ACTION_SNOOZE_CONVERSATION, intent.action)
                assertEquals(
                    NotificationShadeSnoozeDuration.THIRTY_MINUTES.durationMillis,
                    intent.getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
                )
                assertEquals(
                    "content://sms/inbox/777",
                    intent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI),
                )
                assertEquals(
                    "Priya",
                    intent.getStringExtra(NotificationActionContract.EXTRA_DISPLAY_TITLE),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `dispatcher preserves privacy redaction and hides snooze action under HIDE_SENDER_AND_CONTENT`() =
        runTest {
            val now = 1_800_000_000_000L
            db.appMetadataDao().upsertValue(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2,
                NotificationActionSlotOption.SNOOZE.storageValue,
                now,
            )
            db.appMetadataDao().upsertValue(
                "notification_preview_privacy_mode",
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                now,
            )

            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = db.appMetadataDao(),
                            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                    previewPreferencesStore = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao()),
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/778"),
                    sender = "+15550000778",
                    body = "Secret details",
                    subId = 1,
                    threadId = 778L,
                    senderDisplayName = "Priya",
                    category = SmsCategory.PERSONAL,
                )

                val notifications = shadowOf(notificationManager).allNotifications
                assertTrue(notifications.isNotEmpty())
                notifications.forEach { notification ->
                    assertTrue(
                        "Redacted notification must not expose Snooze action",
                        notification.actions.orEmpty().none { it.title.toString().contains("Snooze") },
                    )
                }
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `postHydratedReminderAlert deep-links to conversation when unlocked and falls back to reminders when redacted`() =
        runTest {
            val previewStore = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    previewPreferencesStore = previewStore,
                )

            // 1. Unlocked + unredacted conversation snooze -> conversation deep-link
            db.appMetadataDao().upsertValue(
                "notification_preview_privacy_mode",
                NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                1_800_000_000_000L,
            )
            val postedUnlocked =
                helper.postHydratedReminderAlert(
                    scheduleId = "11111111-1111-4111-8111-111111111111",
                    reminderType = ReminderType.CUSTOM,
                    title = "Follow up with Alice",
                    subtitle = "",
                    conversationThreadId = 42L,
                    conversationSender = "+15550000042",
                )
            assertTrue(postedUnlocked)
            val unlockedNotification = shadowOf(notificationManager).allNotifications.last()
            val unlockedIntent = shadowOf(unlockedNotification.contentIntent).savedIntent
            assertTrue(unlockedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
            assertEquals(
                42L,
                unlockedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L),
            )
            assertEquals(
                "+15550000042",
                unlockedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER),
            )

            // 2. Redacted (HIDE_SENDER_AND_CONTENT) -> falls back to DESTINATION_REMINDERS without conversation extras
            notificationManager.cancelAll()
            db.appMetadataDao().upsertValue(
                "notification_preview_privacy_mode",
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                1_800_000_000_001L,
            )
            val postedRedacted =
                helper.postHydratedReminderAlert(
                    scheduleId = "22222222-2222-4222-8222-222222222222",
                    reminderType = ReminderType.CUSTOM,
                    title = "Follow up with Alice",
                    subtitle = "",
                    conversationThreadId = 42L,
                    conversationSender = "+15550000042",
                )
            assertTrue(postedRedacted)
            val redactedNotification = shadowOf(notificationManager).allNotifications.single()
            val redactedIntent = shadowOf(redactedNotification.contentIntent).savedIntent
            assertFalse(redactedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
            assertNull(redactedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
            assertEquals(
                NotificationActionContract.DESTINATION_REMINDERS,
                redactedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )

            // 3. Non-conversation custom reminder -> routes to DESTINATION_REMINDERS
            notificationManager.cancelAll()
            db.appMetadataDao().upsertValue(
                "notification_preview_privacy_mode",
                NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                1_800_000_000_002L,
            )
            val postedCustom =
                helper.postHydratedReminderAlert(
                    scheduleId = "33333333-3333-4333-8333-333333333333",
                    reminderType = ReminderType.CUSTOM,
                    title = "Pay rent",
                    subtitle = "",
                )
            assertTrue(postedCustom)
            val customNotification = shadowOf(notificationManager).allNotifications.single()
            val customIntent = shadowOf(customNotification.contentIntent).savedIntent
            assertFalse(customIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
            assertEquals(
                NotificationActionContract.DESTINATION_REMINDERS,
                customIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        }

    private fun findNotificationByTitle(title: String): Notification =
        shadowOf(notificationManager)
            .allNotifications
            .last { notification ->
                notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title
            }
}
