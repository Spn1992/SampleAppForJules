package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationActionSlotsAndDispatcherTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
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
    fun `normalize deduplicates active actions while preserving multiple NONE slots`() {
        val raw =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.MUTE,
                slot2 = NotificationActionSlotOption.MUTE,
                slot3 = NotificationActionSlotOption.ARCHIVE,
            )
        val normalized = raw.normalize()
        assertEquals(
            listOf(
                NotificationActionSlotOption.MUTE,
                NotificationActionSlotOption.NONE,
                NotificationActionSlotOption.ARCHIVE,
            ),
            normalized.orderedSlots,
        )

        val allNone =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.NONE,
                slot2 = NotificationActionSlotOption.NONE,
                slot3 = NotificationActionSlotOption.NONE,
            ).normalize()
        assertEquals(
            listOf(
                NotificationActionSlotOption.NONE,
                NotificationActionSlotOption.NONE,
                NotificationActionSlotOption.NONE,
            ),
            allNone.orderedSlots,
        )
    }

    @Test
    fun `assignSlot prevents duplicate active actions by swapping slots`() {
        val initial = NotificationActionSlotsConfig.DEFAULT
        // Selecting MARK_AS_READ (currently in slot 2) for slot 1 swaps slot 1 and slot 2.
        val swapped = initial.assignSlot(0, NotificationActionSlotOption.MARK_AS_READ).config
        assertEquals(
            listOf(
                NotificationActionSlotOption.MARK_AS_READ,
                NotificationActionSlotOption.REPLY,
                NotificationActionSlotOption.DELETE,
            ),
            swapped.orderedSlots,
        )

        // Assigning NONE to slot 3 leaves slots 1 and 2 intact.
        val twoButtons = initial.assignSlot(2, NotificationActionSlotOption.NONE).config
        assertEquals(
            listOf(
                NotificationActionSlotOption.REPLY,
                NotificationActionSlotOption.MARK_AS_READ,
                NotificationActionSlotOption.NONE,
            ),
            twoButtons.orderedSlots,
        )
    }

    @Test
    fun `assignSlot returns swap metadata on swap and clears metadata for non-swap updates`() {
        val initial = NotificationActionSlotsConfig.DEFAULT
        assertFalse(initial.hasMuteAction)

        // Swapping MARK_AS_READ from slot 2 into slot 1 reports slot 2 and displaced REPLY.
        val swapped = initial.assignSlot(0, NotificationActionSlotOption.MARK_AS_READ)
        assertEquals(NotificationActionSlotsConfig.SLOT_INDEX_2, swapped.swappedSlotIndex)
        assertEquals(NotificationActionSlotOption.REPLY, swapped.displacedAction)
        assertEquals(
            listOf(
                NotificationActionSlotOption.MARK_AS_READ,
                NotificationActionSlotOption.REPLY,
                NotificationActionSlotOption.DELETE,
            ),
            swapped.config.orderedSlots,
        )

        // Assigning an unassigned action (MUTE) to slot 3 does not report a swap and sets hasMuteAction.
        val assignedMute = initial.assignSlot(2, NotificationActionSlotOption.MUTE)
        assertEquals(null, assignedMute.swappedSlotIndex)
        assertEquals(null, assignedMute.displacedAction)
        assertTrue(assignedMute.config.hasMuteAction)

        // Assigning NONE does not swap even when another slot already has NONE.
        val withOneNone = initial.assignSlot(1, NotificationActionSlotOption.NONE).config
        val withTwoNones = withOneNone.assignSlot(2, NotificationActionSlotOption.NONE)
        assertEquals(null, withTwoNones.swappedSlotIndex)
        assertEquals(null, withTwoNones.displacedAction)

        // Re-selecting the same action or passing an out-of-range slot index is a non-swap no-op.
        val sameAction = initial.assignSlot(0, NotificationActionSlotOption.REPLY)
        assertEquals(null, sameAction.swappedSlotIndex)
        assertEquals(initial, sameAction.config)

        val invalidSlot = initial.assignSlot(99, NotificationActionSlotOption.ARCHIVE)
        assertEquals(null, invalidSlot.swappedSlotIndex)
        assertEquals(initial, invalidSlot.config)
    }

    @Test
    fun `shade mute duration parsing and contract resolution handle presets and invalid inputs`() {
        assertEquals(NotificationShadeMuteDuration.ONE_HOUR, NotificationShadeMuteDuration.fromStorageValue("1H"))
        assertEquals(NotificationShadeMuteDuration.TWO_HOURS, NotificationShadeMuteDuration.fromStorageValue("2h"))
        assertEquals(NotificationShadeMuteDuration.EIGHT_HOURS, NotificationShadeMuteDuration.fromStorageValue("8H"))
        assertEquals(
            NotificationShadeMuteDuration.TWENTY_FOUR_HOURS,
            NotificationShadeMuteDuration.fromStorageValue("24H"),
        )
        assertEquals(NotificationShadeMuteDuration.ONE_HOUR, NotificationShadeMuteDuration.fromStorageValue("invalid"))
        assertEquals(
            NotificationShadeMuteDuration.EIGHT_HOURS.durationMillis,
            NotificationActionContract.resolveShadeMuteDurationMillis(
                NotificationShadeMuteDuration.EIGHT_HOURS.durationMillis,
            ),
        )
        assertEquals(
            NotificationShadeMuteDuration.DEFAULT.durationMillis,
            NotificationActionContract.resolveShadeMuteDurationMillis(-1L),
        )
    }

    @Test
    fun `dispatcher renders configured Mute and Archive slots in order with immutable intents and mute duration`() =
        runTest {
            persistSlots(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.ARCHIVE,
                slot3 = NotificationActionSlotOption.MUTE,
                muteDuration = NotificationShadeMuteDuration.EIGHT_HOURS,
            )
            val dispatcher = createDispatcher()
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/501"),
                    sender = "+15550000501",
                    body = "Package delivered",
                    subId = 1,
                    threadId = 501L,
                    senderDisplayName = "Courier",
                    category = SmsCategory.TRANSACTIONS,
                )

                val notification = findNotificationByTitle("Courier")
                assertEquals(listOf("Reply", "Archive", "Mute 8h"), notification.actionTitles())

                val archiveAction = notification.actions[1]
                assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_ARCHIVE, archiveAction.semanticAction)
                val archiveShadow = shadowOf(archiveAction.actionIntent)
                assertTrue((archiveShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
                assertEquals(NotificationActionContract.ACTION_ARCHIVE_CONVERSATION, archiveShadow.savedIntent.action)
                assertEquals(501L, archiveShadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
                assertEquals("+15550000501", archiveShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))

                val muteAction = notification.actions[2]
                assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_MUTE, muteAction.semanticAction)
                val muteShadow = shadowOf(muteAction.actionIntent)
                assertTrue((muteShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
                assertEquals(NotificationActionContract.ACTION_MUTE_CONVERSATION, muteShadow.savedIntent.action)
                assertEquals(
                    NotificationShadeMuteDuration.EIGHT_HOURS.durationMillis,
                    muteShadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_MUTE_DURATION_MILLIS, -1L),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `dispatcher omits NONE slot and skips incompatible actions without crashing or duplicating buttons`() =
        runTest {
            persistSlots(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.DELETE,
                slot3 = NotificationActionSlotOption.NONE,
            )
            val dispatcher = createDispatcher()
            try {
                // Spam SMS without message URI: Reply is suppressed, Delete has no URI, Slot 3 is NONE -> 0 buttons, no crash.
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = null,
                    sender = "+15550000502",
                    body = "Suspicious spam",
                    subId = 1,
                    threadId = 502L,
                    senderDisplayName = "Spammer",
                    category = SmsCategory.SPAM,
                )
                val spamNotif = findNotificationByTitle("Spammer")
                assertTrue(spamNotif.actionTitles().isEmpty())

                // Normal personal SMS with URI: renders exact two-button layout [Reply, Delete], omitting NONE.
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/503"),
                    sender = "+15550000503",
                    body = "Lunch at 1?",
                    subId = 1,
                    threadId = 503L,
                    senderDisplayName = "Priya",
                    category = SmsCategory.PERSONAL,
                )
                val personalNotif = findNotificationByTitle("Priya")
                assertEquals(listOf("Reply", "Delete"), personalNotif.actionTitles())
                assertFalse(personalNotif.actionTitles().contains("Block sender"))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `OTP notifications keep Copy OTP, Copy and Delete, and Mark as read even when non-OTP slots are customized`() =
        runTest {
            persistSlots(
                slot1 = NotificationActionSlotOption.MUTE,
                slot2 = NotificationActionSlotOption.ARCHIVE,
                slot3 = NotificationActionSlotOption.BLOCK_SENDER,
            )
            val dispatcher = createDispatcher()
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/504"),
                    sender = "VM-BANK-S",
                    body = "Your verification OTP is 839201.",
                    subId = 1,
                    threadId = 504L,
                    senderDisplayName = "BankOTP",
                )

                val notification = findNotificationByTitle("BankOTP")
                assertEquals(listOf("Copy OTP", "Copy & Delete", "Mark as read"), notification.actionTitles())
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `dispatcher renders configured Snooze slot with 1h reminder extras`() =
        runTest {
            assertEquals(
                NotificationActionSlotOption.SNOOZE,
                NotificationActionSlotOption.fromStorageValueOrNull("snooze"),
            )
            assertEquals(
                listOf(
                    NotificationActionSlotOption.REPLY,
                    NotificationActionSlotOption.MARK_AS_READ,
                    NotificationActionSlotOption.DELETE,
                ),
                NotificationActionSlotsConfig.DEFAULT.orderedSlots,
            )
            persistSlots(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.SNOOZE,
                slot3 = NotificationActionSlotOption.MARK_AS_READ,
            )
            val dispatcher = createDispatcher()
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/505"),
                    sender = "+15550000505",
                    body = "Can we talk later?",
                    subId = 1,
                    threadId = 505L,
                    senderDisplayName = "Asha",
                    category = SmsCategory.PERSONAL,
                )
                val notification = findNotificationByTitle("Asha")
                assertEquals(listOf("Reply", "Snooze 1h", "Mark as read"), notification.actionTitles())
                val snoozeShadow = shadowOf(notification.actions[1].actionIntent)
                assertTrue((snoozeShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
                assertEquals(NotificationActionContract.ACTION_SNOOZE_CONVERSATION, snoozeShadow.savedIntent.action)
                assertEquals(505L, snoozeShadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
                assertEquals("+15550000505", snoozeShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))
                assertTrue(snoozeShadow.savedIntent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1) > 0)
                assertEquals(
                    NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
                    snoozeShadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `Snooze slot omits action for missing targets and keeps OTP actions unchanged`() =
        runTest {
            persistSlots(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.SNOOZE,
                slot3 = NotificationActionSlotOption.MARK_AS_READ,
            )
            val dispatcher = createDispatcher()
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/506"),
                    sender = "   ",
                    body = "No target",
                    subId = 1,
                    threadId = -1L,
                    senderDisplayName = "UnknownTarget",
                    category = SmsCategory.PERSONAL,
                )
                assertFalse(findNotificationByTitle("UnknownTarget").actionTitles().contains("Snooze"))

                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/507"),
                    sender = "VM-BANK-S",
                    body = "Your login OTP is 492817.",
                    subId = 1,
                    threadId = 507L,
                    senderDisplayName = "OtpBank",
                )
                assertEquals(
                    listOf("Copy OTP", "Copy & Delete", "Mark as read"),
                    findNotificationByTitle("OtpBank").actionTitles(),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    private suspend fun persistSlots(
        slot1: NotificationActionSlotOption,
        slot2: NotificationActionSlotOption,
        slot3: NotificationActionSlotOption,
        muteDuration: NotificationShadeMuteDuration = NotificationShadeMuteDuration.ONE_HOUR,
    ) {
        val dao = db.appMetadataDao()
        dao.upsertValue(NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1, slot1.storageValue, 1_000L)
        dao.upsertValue(NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2, slot2.storageValue, 1_000L)
        dao.upsertValue(NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3, slot3.storageValue, 1_000L)
        dao.upsertValue(
            NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION,
            muteDuration.storageValue,
            1_000L,
        )
    }

    private fun createDispatcher(): AndroidSmsNotificationDispatcher =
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

    private fun findNotificationByTitle(title: String): Notification {
        val match =
            shadowOf(notificationManager).allNotifications.lastOrNull {
                it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title
            }
        assertNotNull("Expected notification with title '$title'", match)
        return match!!
    }

    private fun Notification.actionTitles(): List<String> = actions?.map { it.title?.toString().orEmpty() }.orEmpty()
}
