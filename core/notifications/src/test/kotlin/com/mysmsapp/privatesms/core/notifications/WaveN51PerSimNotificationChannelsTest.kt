package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class WaveN51PerSimNotificationChannelsTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleDao = db.blockRuleDao(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `ensureSimSlotChannelsRegistered creates bounded PII-free channels and updates carrier labels`() {
        val registered =
            NotificationChannelSupport.ensureSimSlotChannelsRegistered(
                context = context,
                slots =
                    listOf(
                        SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Jio"),
                        SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "+15551234567"),
                        SimSlotChannelDescriptor(slotNumber = 99, carrierLabel = "Invalid"),
                    ),
            )

        assertEquals(listOf("messages_sim_slot_1", "messages_sim_slot_2"), registered)

        val sim1 = notificationManager.getNotificationChannel("messages_sim_slot_1")
        assertNotNull(sim1)
        assertEquals("SIM 1 · Jio", sim1.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, sim1.importance)
        assertEquals(Notification.VISIBILITY_PRIVATE, sim1.lockscreenVisibility)

        val sim2 = notificationManager.getNotificationChannel("messages_sim_slot_2")
        assertNotNull(sim2)
        // Phone-like carrier strings must never be embedded in channel display names.
        assertEquals("SIM 2", sim2.name.toString())
        assertFalse(sim2.name.toString().contains("555"))

        // Updating carrier label updates channel display name without creating extra channels.
        NotificationChannelSupport.ensureSimSlotChannelsRegistered(
            context = context,
            slots = listOf(SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Airtel")),
        )
        assertEquals("SIM 1 · Airtel", notificationManager.getNotificationChannel("messages_sim_slot_1").name.toString())
    }

    @Test
    fun `incoming personal and transactional SMS and MMS route to active SIM slot channel when enabled`() =
        runBlocking {
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                value = "true",
                nowMillis = 1_000L,
            )
            val dispatcher =
                createDispatcher { subId ->
                    when (subId) {
                        10 -> SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Jio")
                        20 -> SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Airtel")
                        else -> null
                    }
                }
            dispatcher.ensureChannelsRegistered()

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/101"),
                sender = "+15550001111",
                body = "Dinner at 7?",
                subId = 20,
                threadId = 101L,
                senderDisplayName = "Alex",
                category = SmsCategory.PERSONAL,
            )
            val personalNotif = latestPostedNotificationForThread(dispatcher, threadId = 101L, sender = "+15550001111")
            assertEquals("messages_sim_slot_2", personalNotif.channelId)
            assertEquals(Notification.VISIBILITY_PRIVATE, personalNotif.visibility)

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/102"),
                sender = "AD-HDFCBK-T",
                body = "Your package is out for delivery today.",
                subId = 10,
                threadId = 102L,
                senderDisplayName = null,
                category = SmsCategory.TRANSACTIONS,
            )
            val txnNotif = latestPostedNotificationForThread(dispatcher, threadId = 102L, sender = "AD-HDFCBK-T")
            assertEquals("messages_sim_slot_1", txnNotif.channelId)

            dispatcher.notifyIncomingMms(
                mmsUri = Uri.parse("content://mms/201"),
                sender = "+15550002222",
                subject = "Weekend photos",
                retryableDownloadPending = false,
                subId = 20,
                threadId = 201L,
                senderDisplayName = "Sam",
                category = SmsCategory.PERSONAL,
            )
            val mmsNotif = latestPostedNotificationForThread(dispatcher, threadId = 201L, sender = "+15550002222")
            assertEquals("messages_sim_slot_2", mmsNotif.channelId)
        }

    @Test
    fun `per-SIM channels respect muted threads and per-thread custom channel overrides`() =
        runBlocking {
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                value = "true",
                nowMillis = 1_000L,
            )
            val customThreadKey =
                requireNotNull(PerThreadNotificationChannelManager.canonicalThreadKey(threadId = 301L, sender = "+15550003333"))
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = customThreadKey,
                    alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                    bypassDnd = true,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            val mutedThreadKey =
                requireNotNull(PerThreadNotificationChannelManager.canonicalThreadKey(threadId = 302L, sender = "+15550004444"))
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = mutedThreadKey,
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            val dispatcher =
                createDispatcher { subId ->
                    if (subId == 20) SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Work") else null
                }
            dispatcher.ensureChannelsRegistered()

            // Per-thread custom channel overrides SIM slot channel.
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/301"),
                sender = "+15550003333",
                body = "Urgent update",
                subId = 20,
                threadId = 301L,
                senderDisplayName = "VIP",
                category = SmsCategory.PERSONAL,
            )
            val customNotif = latestPostedNotificationForThread(dispatcher, threadId = 301L, sender = "+15550003333")
            assertTrue(PerThreadNotificationChannelManager.isPerThreadChannelId(customNotif.channelId))

            // Muted thread stays suppressed.
            val beforeMutedCount = shadowOf(notificationManager).allNotifications.size
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/302"),
                sender = "+15550004444",
                body = "Should stay muted",
                subId = 20,
                threadId = 302L,
                senderDisplayName = "Muted",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(beforeMutedCount, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `per-SIM channels preserve OTP, Promotions, and muted sender routing`() =
        runBlocking {
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                value = "true",
                nowMillis = 1_000L,
            )
            val dispatcher =
                createDispatcher { subId ->
                    if (subId == 20) SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Work") else null
                }
            dispatcher.ensureChannelsRegistered()

            // OTP keeps dedicated OTP category channel.
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/303"),
                sender = "VM-BANK-T",
                body = "Your verification code is 482910",
                subId = 20,
                threadId = 303L,
                senderDisplayName = null,
                category = SmsCategory.TRANSACTIONS,
            )
            val otpNotif = latestPostedNotificationForThread(dispatcher, threadId = 303L, sender = "VM-BANK-T")
            assertEquals(NotificationChannelRouter.CHANNEL_OTP, otpNotif.channelId)

            // Promotions keep silent Promotions channel.
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/304"),
                sender = "VM-SHOP-P",
                body = "Big weekend sale 50% off",
                subId = 20,
                threadId = 304L,
                senderDisplayName = null,
                category = SmsCategory.PROMOTIONS,
            )
            val promoNotif = latestPostedNotificationForThread(dispatcher, threadId = 304L, sender = "VM-SHOP-P")
            assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, promoNotif.channelId)

            // Muted sender suppresses notification and maps to silent Promotions in router.
            assertEquals(
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                NotificationChannelRouter.selectIncomingChannelId(
                    sender = "+15550005555",
                    body = "Ping from muted sender",
                    category = SmsCategory.PERSONAL,
                    isMutedSender = true,
                ),
            )
            assertFalse(NotificationChannelRouter.isEligibleForPerSimChannelRouting(NotificationChannelRouter.CHANNEL_PROMOTIONS))
            val beforeMutedSenderCount = shadowOf(notificationManager).allNotifications.size
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/305"),
                sender = "+15550005555",
                body = "Ping from muted sender",
                subId = 20,
                threadId = 305L,
                senderDisplayName = "MutedSender",
                category = SmsCategory.PERSONAL,
                otpMetadata = OtpNotificationMetadata(),
                smartRepliesEnabled = false,
                isScamFlagged = false,
                routingOptions = IncomingNotificationRoutingOptions(isMutedSender = true),
            )
            assertEquals(beforeMutedSenderCount, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `dispatcher falls back to standard category channels when disabled, permission denied, or subId invalid`() =
        runBlocking {
            // Disabled by default -> falls back to messages_personal even with valid subId.
            val disabledDispatcher =
                createDispatcher { SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Work") }
            disabledDispatcher.ensureChannelsRegistered()
            disabledDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/401"),
                sender = "+15550006666",
                body = "Hello when disabled",
                subId = 20,
                threadId = 401L,
                senderDisplayName = "Alex",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                latestPostedNotificationForThread(disabledDispatcher, threadId = 401L, sender = "+15550006666").channelId,
            )

            // Enabled, but READ_PHONE_STATE is denied (default resolver without permission) -> falls back cleanly.
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                value = "true",
                nowMillis = 1_000L,
            )
            shadowOf(context as Application).denyPermissions(Manifest.permission.READ_PHONE_STATE)
            val permissionDeniedDispatcher = createDispatcher(simSlotResolver = null)
            permissionDeniedDispatcher.ensureChannelsRegistered()
            permissionDeniedDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/402"),
                sender = "+15550007777",
                body = "Hello without READ_PHONE_STATE",
                subId = 20,
                threadId = 402L,
                senderDisplayName = "Alex",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                latestPostedNotificationForThread(permissionDeniedDispatcher, threadId = 402L, sender = "+15550007777").channelId,
            )

            // Enabled, but invalid subId -> falls back cleanly.
            val invalidSubDispatcher =
                createDispatcher { subId ->
                    if (subId == 20) SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Work") else null
                }
            invalidSubDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/403"),
                sender = "+15550008888",
                body = "Hello with invalid subId",
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                threadId = 403L,
                senderDisplayName = "Alex",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                latestPostedNotificationForThread(invalidSubDispatcher, threadId = 403L, sender = "+15550008888").channelId,
            )
        }

    @Test
    fun `dual-SIM incoming notifications set sanitized SIM subText and omit invalid subId`() =
        runBlocking {
            val dispatcher =
                createDispatcher { subId ->
                    when (subId) {
                        10 -> SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Jio")
                        20 -> SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "+15551234567")
                        else -> null
                    }
                }
            dispatcher.ensureChannelsRegistered()

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/501"),
                sender = "+15550009001",
                body = "Arriving on SIM 1",
                subId = 10,
                threadId = 501L,
                senderDisplayName = "Alex",
                category = SmsCategory.PERSONAL,
            )
            val sim1Notif = latestPostedNotificationForThread(dispatcher, threadId = 501L, sender = "+15550009001")
            assertEquals("SIM 1 · Jio", sim1Notif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
            assertNull(sim1Notif.publicVersion?.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT))

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/502"),
                sender = "+15550009002",
                body = "Arriving on SIM 2 with phone-like carrier",
                subId = 20,
                threadId = 502L,
                senderDisplayName = "Sam",
                category = SmsCategory.PERSONAL,
            )
            val sim2Notif = latestPostedNotificationForThread(dispatcher, threadId = 502L, sender = "+15550009002")
            assertEquals("SIM 2", sim2Notif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/503"),
                sender = "+15550009003",
                body = "Invalid subId",
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                threadId = 503L,
                senderDisplayName = "Pat",
                category = SmsCategory.PERSONAL,
            )
            val invalidSubNotif = latestPostedNotificationForThread(dispatcher, threadId = 503L, sender = "+15550009003")
            assertNull(invalidSubNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        }

    @Test
    fun `locked incoming notifications never expose SIM subText`() =
        runBlocking {
            val lockManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val lockedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    vaultAuthSessionManager = lockManager,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = db.appMetadataDao(),
                            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                    simSlotResolver = { SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Jio") },
                )
            lockedDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/504"),
                sender = "+15550009004",
                body = "Locked message",
                subId = 10,
                threadId = 504L,
                senderDisplayName = "Secret",
                category = SmsCategory.PERSONAL,
            )
            val lockedNotif = latestPostedNotificationForThread(lockedDispatcher, threadId = 504L, sender = "+15550009004")
            assertNull(lockedNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        }

    private fun createDispatcher(simSlotResolver: ((Int) -> SimSlotChannelDescriptor?)?): AndroidSmsNotificationDispatcher =
        AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            routingStores =
                NotificationRoutingStores(
                    appMetadataDao = db.appMetadataDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                ),
            simSlotResolver = simSlotResolver,
        )

    private fun latestPostedNotificationForThread(
        dispatcher: AndroidSmsNotificationDispatcher,
        threadId: Long,
        sender: String,
    ): Notification {
        val notificationId = dispatcher.threadNotificationId(threadId = threadId, sender = sender)
        val posted = shadowOf(notificationManager).getNotification(notificationId)
        assertNotNull("Expected notification $notificationId to be posted", posted)
        return posted
    }
}
