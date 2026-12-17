package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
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
class WaveAo2NotificationsSecurityAndRoutingTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var routingStores: NotificationRoutingStores

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context
            .getSharedPreferences(NotificationActionContract.SECURITY_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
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
        routingStores =
            NotificationRoutingStores(
                appMetadataDao = db.appMetadataDao(),
                scopedMoveRuleDao = db.scopedMoveRuleDao(),
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                classificationAuditDao = db.classificationAuditDao(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun newDispatcher(stores: NotificationRoutingStores = routingStores): AndroidSmsNotificationDispatcher =
        AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            routingStores = stores,
        )

    private fun notificationForThread(
        dispatcher: AndroidSmsNotificationDispatcher,
        threadId: Long,
        sender: String,
    ): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notificationId = dispatcher.threadNotificationId(threadId, sender)
        return manager.activeNotifications.first { it.id == notificationId }.notification
    }

    private fun assertRepliesSuppressed(notification: Notification) {
        assertNull(
            "Scam/phishing notification must not attach inline Reply action",
            notification.actions?.firstOrNull { it.title?.toString() == "Reply" },
        )
        assertTrue(
            "Scam/phishing notification must not attach any RemoteInput",
            notification.actions.orEmpty().all { it.remoteInputs.isNullOrEmpty() },
        )
        assertFalse(
            "Scam/phishing notification must disable system-generated contextual actions",
            notification.allowSystemGeneratedContextualActions,
        )
    }

    @Test
    fun `scam and phishing flags via explicit flag, phishing banner, and audit suppress all reply affordances`() =
        runBlocking {
            val dispatcher = newDispatcher()

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7001"),
                sender = "+919811110001",
                body = "Where are you right now?",
                threadId = 701L,
                senderDisplayName = null,
                category = SmsCategory.PERSONAL,
                smartRepliesEnabled = true,
                isScamFlagged = true,
            )
            assertRepliesSuppressed(notificationForThread(dispatcher, 701L, "+919811110001"))

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7002"),
                sender = "+919811110002",
                body = "Are you free tonight?",
                threadId = 702L,
                category = SmsCategory.PERSONAL,
                routingOptions =
                    IncomingNotificationRoutingOptions(
                        phishingBanner = PhishingBanner("phish-1", "Warning", "Suspicious phishing message"),
                    ),
            )
            assertRepliesSuppressed(notificationForThread(dispatcher, 702L, "+919811110002"))

            val auditedUri = Uri.parse("content://sms/inbox/7003")
            db.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = auditedUri.toString(),
                        category = SmsCategory.PROMOTIONS.name,
                        customFolderName = null,
                        labelsCsv = "",
                        transactionScore = 0.1,
                        promotionScore = 0.9,
                        confidence = 0.98,
                        traiSuffix = "PROMOTIONAL",
                        traiPriorWeight = 0.8,
                        winningRuleId = "phishing.guard",
                        rulePackVersion = "1.0",
                        normalizedTemplateHash = "hash",
                        phishingFlagged = true,
                        passbookEligible = false,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = 1_000L,
                    ),
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = auditedUri,
                sender = "+919811110003",
                body = "Please confirm details",
                threadId = 703L,
                senderDisplayName = null,
                category = SmsCategory.PERSONAL,
            )
            assertRepliesSuppressed(notificationForThread(dispatcher, 703L, "+919811110003"))
        }

    @Test
    fun `notification-layer scam heuristics and -P phishing cues suppress replies while normal personal SMS retains them`() {
        val dispatcher = newDispatcher()

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/7004"),
            sender = "+919811110004",
            body = "Your KYC is suspended. Click bit.ly/verify-kyc now to avoid block!",
            threadId = 704L,
            senderDisplayName = null,
            category = SmsCategory.PERSONAL,
        )
        assertRepliesSuppressed(notificationForThread(dispatcher, 704L, "+919811110004"))

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/7005"),
            sender = "VM-HDFCBK-P",
            body = "Rs. 5000 debited from your HDFC Bank account. Update your KYC immediately.",
            threadId = 705L,
            senderDisplayName = null,
            category = SmsCategory.PROMOTIONS,
        )
        assertRepliesSuppressed(notificationForThread(dispatcher, 705L, "VM-HDFCBK-P"))

        dispatcher.notifyIncomingMms(
            mmsUri = Uri.parse("content://mms/inbox/7006"),
            sender = "+919811110006",
            subject = "Install security-update.apk to unlock your account",
            retryableDownloadPending = false,
            threadId = 706L,
            senderDisplayName = null,
            category = SmsCategory.PERSONAL,
        )
        assertRepliesSuppressed(notificationForThread(dispatcher, 706L, "+919811110006"))

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/7007"),
            sender = "+919876543210",
            body = "Where are you right now?",
            threadId = 707L,
            senderDisplayName = "Aarav",
            category = SmsCategory.PERSONAL,
        )
        val normalNotif = notificationForThread(dispatcher, 707L, "+919876543210")
        val replyAction = normalNotif.actions?.firstOrNull { it.title?.toString() == "Reply" }
        assertNotNull("Normal personal SMS must retain Reply action", replyAction)
        assertTrue("Normal personal SMS must allow generated replies", replyAction!!.allowGeneratedReplies)
        assertTrue(normalNotif.allowSystemGeneratedContextualActions)
        assertEquals(
            3,
            replyAction.remoteInputs
                .single()
                .choices
                ?.size,
        )
    }

    @Test
    fun `omitted OTP metadata preserves persisted AppMetadataDao clipboard auto-clear delay in PendingIntents`() =
        runBlocking {
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
                    metadataValue = "120",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            val dispatcher = newDispatcher()

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7101"),
                sender = "AD-HDFCBK-S",
                body = "Your OTP is 849201 for HDFC login.",
                subId = 1,
                threadId = 711L,
                senderDisplayName = "HDFC Bank",
                category = SmsCategory.TRANSACTIONS,
            )

            val notif = notificationForThread(dispatcher, 711L, "AD-HDFCBK-S")
            assertEquals(120, notif.extras.getInt(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))

            val copyIntent = shadowOf(notif.actions.first { it.title?.toString() == "Copy OTP" }.actionIntent).savedIntent
            val copyDeleteIntent =
                shadowOf(notif.actions.first { it.title?.toString() == "Copy & Delete" }.actionIntent).savedIntent
            assertEquals(120, copyIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))
            assertEquals(
                120,
                copyDeleteIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1),
            )
        }

    @Test
    fun `OTP auto-clear falls back to SharedPreferences and respects explicit zero or positive overrides`() =
        runBlocking {
            context
                .getSharedPreferences(NotificationActionContract.SECURITY_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS, 60)
                .commit()

            val prefsOnlyDispatcher = newDispatcher(stores = NotificationRoutingStores())
            prefsOnlyDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7102"),
                sender = "AD-AIRTEL-S",
                body = "Your OTP is 451920.",
                threadId = 712L,
            )
            val prefsNotif = notificationForThread(prefsOnlyDispatcher, 712L, "AD-AIRTEL-S")
            val prefsCopyIntent =
                shadowOf(prefsNotif.actions.first { it.title?.toString() == "Copy OTP" }.actionIntent).savedIntent
            assertEquals(60, prefsCopyIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))

            // Explicit disable overrides persisted preference
            prefsOnlyDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7103"),
                sender = "AD-ICICIB-S",
                body = "Your OTP is 771122.",
                threadId = 713L,
                senderDisplayName = "ICICI",
                category = SmsCategory.TRANSACTIONS,
                otpMetadata =
                    OtpNotificationMetadata(
                        clipboardAutoClearSeconds = 0,
                        clipboardAutoClearExplicitlyConfigured = true,
                    ),
            )
            val disabledNotif = notificationForThread(prefsOnlyDispatcher, 713L, "AD-ICICIB-S")
            val disabledIntent =
                shadowOf(disabledNotif.actions.first { it.title?.toString() == "Copy OTP" }.actionIntent).savedIntent
            assertEquals(0, disabledIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))

            // Authoritative AppMetadataDao "0" overrides stale SharedPreferences "60"
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
                    metadataValue = "0",
                    createdAtEpochMillis = 2_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            val dbDispatcher = newDispatcher()
            dbDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7104"),
                sender = "AD-SBIBNK-S",
                body = "Your OTP is 998877.",
                threadId = 714L,
            )
            val dbZeroNotif = notificationForThread(dbDispatcher, 714L, "AD-SBIBNK-S")
            val dbZeroIntent =
                shadowOf(dbZeroNotif.actions.first { it.title?.toString() == "Copy OTP" }.actionIntent).savedIntent
            assertEquals(0, dbZeroIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))
        }

    @Test
    fun `explicit categoryOverride and SingleMessageOverride route to resolved category channel`() =
        runBlocking {
            val dispatcher = newDispatcher()

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7201"),
                sender = "AD-HDFCBK-S",
                body = "Account alert summary",
                threadId = 721L,
                category = SmsCategory.TRANSACTIONS,
                routingOptions = IncomingNotificationRoutingOptions(categoryOverride = SmsCategory.PROMOTIONS),
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                notificationForThread(dispatcher, 721L, "AD-HDFCBK-S").channelId,
            )

            val overriddenUri = Uri.parse("content://sms/inbox/7202")
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = overriddenUri.toString(),
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = null,
                    updatedAtEpochMs = 1_000L,
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = overriddenUri,
                sender = "VM-SHOP-P",
                body = "Order receipt ready",
                threadId = 722L,
                senderDisplayName = "Shop",
                category = SmsCategory.PROMOTIONS,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                notificationForThread(dispatcher, 722L, "VM-SHOP-P").channelId,
            )
        }

    @Test
    fun `persisted ScopedMoveRule ALL_NON_OTP routes incoming notification to overridden category channel`() =
        runBlocking {
            val dispatcher = newDispatcher()
            db.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity.fromModel(
                    ScopedMoveRule(
                        ruleId = "rule-promo-1",
                        normalizedSender = "AD-MYBANK-S",
                        displaySender = "AD-MYBANK-S",
                        scope = RuleScope.ALL_NON_OTP,
                        targetCategory = SmsCategory.PROMOTIONS,
                        customFolderName = null,
                        normalizedTemplateHash = "",
                        intentLabels = emptySet(),
                        createdAtEpochMs = 1_000L,
                        updatedAtEpochMs = 1_000L,
                    ),
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7203"),
                sender = "AD-MYBANK-S",
                body = "Monthly newsletter from MyBank",
                threadId = 723L,
                senderDisplayName = "MyBank",
                category = SmsCategory.TRANSACTIONS,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                notificationForThread(dispatcher, 723L, "AD-MYBANK-S").channelId,
            )
        }

    @Test
    fun `muted senders via explicit flag or formatted triage state never alert on loud or default channels`() =
        runBlocking {
            assertEquals(
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                NotificationChannelRouter.selectIncomingChannelId(
                    sender = "+919876543210",
                    body = "Your OTP is 849201",
                    category = SmsCategory.PERSONAL,
                    isMutedSender = true,
                ),
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val dispatcher = newDispatcher()

            // Explicit isMutedSender suppresses SMS and MMS notifications completely
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7301"),
                sender = "+919800007301",
                body = "Hello there",
                threadId = 731L,
                category = SmsCategory.PERSONAL,
                routingOptions = IncomingNotificationRoutingOptions(isMutedSender = true),
            )
            dispatcher.notifyIncomingMms(
                mmsUri = Uri.parse("content://mms/inbox/7302"),
                sender = "+919800007301",
                subject = "Photo",
                retryableDownloadPending = false,
                threadId = 731L,
                category = SmsCategory.PERSONAL,
                routingOptions = IncomingNotificationRoutingOptions(isMutedSender = true),
            )
            assertEquals(0, manager.activeNotifications.size)

            // Muted sender persisted with un-normalized formatting suppresses normalized/national variants
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:+91 98765-43210",
                    isMuted = true,
                    updatedAtMillis = 1_000L,
                ),
            )
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/7303"),
                sender = "9876543210",
                body = "Should stay silent and suppressed",
                threadId = 733L,
                senderDisplayName = "Muted Contact",
                category = SmsCategory.PERSONAL,
            )
            assertEquals(0, manager.activeNotifications.size)
        }
}
