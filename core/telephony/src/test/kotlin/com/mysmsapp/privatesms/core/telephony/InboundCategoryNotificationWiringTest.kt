package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsMessage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboundCategoryNotificationWiringTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        Robolectric.setupContentProvider(MinimalInsertProvider::class.java, "sms")
        Robolectric.setupContentProvider(MinimalInsertProvider::class.java, "mms")
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `InboundSmsPersistenceHandler classifies incoming SMS and forwards SmsCategory to SmsNotificationDispatcher`() {
        val dispatcher = RecordingNotificationDispatcher()
        val handler =
            InboundSmsPersistenceHandler(
                context = context,
                notificationDispatcher = dispatcher,
                backgroundInboxSorter = NoOpInboxSorter(),
                notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                contactsResolver = singleContactResolver("+919800001234", "Ananya Sharma"),
            )

        persistSingleSms(handler, "AD-MYNTRA", "FLAT 50% OFF Weekend Sale! Use promo code SAVE50 now.", 1_730_000_001_000L)
        persistSingleSms(handler, "VM-HDFCBK", "Your OTP is 482910 for Rs 1500 debited from A/c XX4321.", 1_730_000_011_000L)
        persistSingleSms(handler, "+919800001234", "Hey, are we still meeting for dinner at 8?", 1_730_000_021_000L)

        assertEquals(3, dispatcher.smsCalls.size)
        assertEquals(SmsCategory.PROMOTIONS, dispatcher.smsCalls[0].category)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[1].category)
        assertEquals(SmsCategory.PERSONAL, dispatcher.smsCalls[2].category)
        assertEquals("Ananya Sharma", dispatcher.smsCalls[2].senderDisplayName)
    }

    @Test
    fun `InboundMmsPersistenceHandler classifies incoming MMS and forwards SmsCategory to SmsNotificationDispatcher`() {
        val dispatcher = RecordingNotificationDispatcher()
        val handler =
            InboundMmsPersistenceHandler(
                context = context,
                smsTransportGateway = NoOpSmsTransportGateway(),
                mobileDataChecker =
                    object : MobileDataAvailabilityChecker {
                        override fun isMobileDataAvailable(): Boolean = false
                    },
                postPersistenceCoordinator =
                    InboundMessagePostPersistenceCoordinator(
                        context = context,
                        notificationDispatcher = dispatcher,
                        backgroundInboxSorter = NoOpInboxSorter(),
                        notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                        contactsResolver = singleContactResolver("+919800009999", "Rohan Mehta"),
                    ),
            )

        val pduBytes =
            MmsPduCodec.encode(
                NotificationIndPdu(
                    transactionId = "tx-wave-o2-mms",
                    contentLocation = "http://mmsc.example.net/mms/wave-o2",
                    messageSizeBytes = 4096L,
                    expirySeconds = 86_400L,
                    from = MmsAddress("+919800009999"),
                    subject = MmsEncodedText("Family dinner photos"),
                ),
            )

        val result =
            kotlinx.coroutines.runBlocking {
                handler.persistAndDownloadInboundMmsSuspend(wapPushPduBytes = pduBytes, subId = 2)
            }
        assertNotNull(result)
        assertEquals(1, dispatcher.mmsCalls.size)
        assertEquals(SmsCategory.PERSONAL, dispatcher.mmsCalls[0].category)
        assertEquals("Rohan Mehta", dispatcher.mmsCalls[0].senderDisplayName)
    }

    @Test
    fun `inbound SMS and MMS persistence handlers forward saved OTP clipboard auto-clear setting in OtpNotificationMetadata`() {
        val dispatcher = RecordingNotificationDispatcher()
        val preferenceReader = TelephonyMetadataPreferenceReader.fixed(otpClipboardAutoClearSeconds = 90)
        val smsHandler =
            InboundSmsPersistenceHandler(
                context = context,
                notificationDispatcher = dispatcher,
                backgroundInboxSorter = NoOpInboxSorter(),
                notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                preferenceReader = preferenceReader,
            )
        val mmsHandler =
            buildOfflineMmsHandler(
                dispatcher = dispatcher,
                preferenceReader = preferenceReader,
            )

        val receivedAt = 1_730_000_050_000L
        persistSingleSms(smsHandler, "VM-HDFCBK", "Your OTP is 482910.", receivedAt)
        val pduBytes =
            MmsPduCodec.encode(
                NotificationIndPdu(
                    transactionId = "tx-wave-ao1-otp",
                    contentLocation = "http://mmsc.example.net/mms/ao1",
                    messageSizeBytes = 2048L,
                    expirySeconds = 86_400L,
                    from = MmsAddress("+919800007777"),
                    subject = MmsEncodedText("OTP MMS"),
                ),
            )
        assertNotNull(
            kotlinx.coroutines.runBlocking {
                mmsHandler.persistAndDownloadInboundMmsSuspend(wapPushPduBytes = pduBytes, subId = 1)
            },
        )

        assertEquals(1, dispatcher.smsCalls.size)
        assertEquals(
            90,
            dispatcher.smsCalls
                .single()
                .otpMetadata.clipboardAutoClearSeconds,
        )
        assertEquals(
            receivedAt,
            dispatcher.smsCalls
                .single()
                .otpMetadata.receivedAtEpochMs,
        )
        assertEquals(1, dispatcher.mmsCalls.size)
        assertEquals(
            90,
            dispatcher.mmsCalls
                .single()
                .otpMetadata.clipboardAutoClearSeconds,
        )
    }

    @Test
    fun `InboundSmsPersistenceHandler preserves safety-guard categoryOverride for protected alerts under scoped rules`() {
        val debitBody = "Rs. 1,250.00 debited from HDFC A/c XX4821 at SWIGGY on 05-Dec-2026."
        val mandateBody =
            "AutoPay pre-debit alert: Rs. 499.00 will be debited from HDFC A/c XX4821 on 28-Dec-2026 for Netflix Mandate Ref UMN12345."
        val securityBody = "Security alert: Unauthorized login attempt detected on your NetBanking account."
        val promoBody = "Exclusive festive offer: Get 10% cashback on HDFC credit card spends this weekend."
        val debitLabels = JointSmsScorer().classify(IncomingSms("m-debit", "AX-HDFCBK-S", debitBody)).labels

        kotlinx.coroutines.runBlocking {
            database.scopedMoveRuleDao().upsertRule(inboundAllNonOtpRule("sc-all-promo", "AX-HDFCBK-S", SmsCategory.PROMOTIONS))
            database.scopedMoveRuleDao().upsertRule(
                inboundSimilarMessagesRule(
                    ruleId = "sc-sim-debit",
                    sender = "AX-HDFCBK-S",
                    category = SmsCategory.PROMOTIONS,
                    templateHash = SmsTemplateNormalizer.computeTemplateHash(debitBody),
                    intentLabels = debitLabels,
                ),
            )
            database.scopedMoveRuleDao().upsertRule(inboundAllNonOtpRule("sc-all-spam", "VM-ICICIB-T", SmsCategory.SPAM))
        }

        val dispatcher = RecordingNotificationDispatcher()
        val handler =
            InboundSmsPersistenceHandler(
                context = context,
                notificationDispatcher = dispatcher,
                backgroundInboxSorter = NoOpInboxSorter(),
                notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                scopedMoveRuleDao = database.scopedMoveRuleDao(),
                isUserUnlocked = { true },
            )

        persistSingleSms(handler, "AX-HDFCBK-S", debitBody, 1_730_000_101_000L)
        persistSingleSms(handler, "AX-HDFCBK-S", mandateBody, 1_730_000_102_000L)
        persistSingleSms(handler, "VM-ICICIB-T", securityBody, 1_730_000_103_000L)
        persistSingleSms(handler, "AX-HDFCBK-S", promoBody, 1_730_000_104_000L)

        assertEquals(4, dispatcher.smsCalls.size)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[0].category)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[0].categoryOverride)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[1].category)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[1].categoryOverride)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[2].category)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[2].categoryOverride)
        assertEquals(SmsCategory.PROMOTIONS, dispatcher.smsCalls[3].category)
        assertEquals(SmsCategory.PROMOTIONS, dispatcher.smsCalls[3].categoryOverride)
    }

    @Test
    fun `InboundSmsPersistenceHandler respects TRAI promotional hard-cap and SIMILAR_MESSAGES intentLabels mismatch`() {
        val statementBody = "Your monthly statement is ready for viewing."
        kotlinx.coroutines.runBlocking {
            database.scopedMoveRuleDao().upsertRule(inboundAllNonOtpRule("sc-trai-p", "VM-SHOP-P", SmsCategory.TRANSACTIONS))
            database.scopedMoveRuleDao().upsertRule(
                inboundSimilarMessagesRule(
                    ruleId = "sc-sim-mismatch",
                    sender = "AD-ACMEBK-S",
                    category = SmsCategory.PROMOTIONS,
                    templateHash = SmsTemplateNormalizer.computeTemplateHash(statementBody),
                    intentLabels = setOf(MessageLabel.SECURITY_ALERT),
                ),
            )
        }

        val dispatcher = RecordingNotificationDispatcher()
        val handler =
            InboundSmsPersistenceHandler(
                context = context,
                notificationDispatcher = dispatcher,
                backgroundInboxSorter = NoOpInboxSorter(),
                notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                scopedMoveRuleDao = database.scopedMoveRuleDao(),
                isUserUnlocked = { true },
            )

        persistSingleSms(handler, "VM-SHOP-P", "Mega sale ends tonight!", 1_730_000_105_000L)
        persistSingleSms(handler, "AD-ACMEBK-S", statementBody, 1_730_000_106_000L)

        assertEquals(2, dispatcher.smsCalls.size)
        assertEquals(SmsCategory.PROMOTIONS, dispatcher.smsCalls[0].category)
        assertNull(dispatcher.smsCalls[0].categoryOverride)
        assertEquals(SmsCategory.TRANSACTIONS, dispatcher.smsCalls[1].category)
        assertNull(dispatcher.smsCalls[1].categoryOverride)
    }

    private fun persistSingleSms(
        handler: InboundSmsPersistenceHandler,
        sender: String,
        body: String,
        receivedAtEpochMs: Long,
    ) {
        kotlinx.coroutines.runBlocking {
            handler.persistInboundSmsSuspend(
                messages = arrayOf(build3gppSmsMessage(sender = sender, body = body)),
                subId = 1,
                receivedAtEpochMs = receivedAtEpochMs,
            )
        }
    }

    private fun singleContactResolver(
        expectedAddress: String,
        displayName: String,
    ): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                if (address == expectedAddress) ContactSummary(displayName = displayName, phoneNumber = address) else null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private fun build3gppSmsMessage(
        sender: String,
        body: String,
    ): SmsMessage {
        val out = ByteArrayOutputStream()
        out.write(0x00)
        out.write(0x04)
        if (sender.startsWith("+") && sender.drop(1).all { it.isDigit() }) {
            val digits = sender.drop(1)
            out.write(digits.length)
            out.write(0x91)
            var i = 0
            while (i < digits.length) {
                val lo = digits[i].digitToInt()
                val hi = if (i + 1 < digits.length) digits[i + 1].digitToInt() else 0x0F
                out.write((hi shl 4) or lo)
                i += 2
            }
        } else {
            val septets = sender.map { it.code and 0x7F }
            out.write((septets.size * 7 + 3) / 4)
            out.write(0xD0)
            out.write(packGsm7Bit(septets))
        }
        out.write(0x00)
        out.write(0x08)
        out.write(byteArrayOf(0x62, 0x21, 0x70, 0x01, 0x51, 0x03, 0x00))
        val ucs2 = body.toByteArray(Charsets.UTF_16BE)
        out.write(ucs2.size)
        out.write(ucs2)
        return SmsMessage.createFromPdu(out.toByteArray(), "3gpp")
    }

    private fun packGsm7Bit(septets: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        var bitBuffer = 0
        var bitCount = 0
        for (septet in septets) {
            bitBuffer = bitBuffer or ((septet and 0x7F) shl bitCount)
            bitCount += 7
            while (bitCount >= 8) {
                out.write(bitBuffer and 0xFF)
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }
        if (bitCount > 0) out.write(bitBuffer and 0xFF)
        return out.toByteArray()
    }

    private fun buildOfflineMmsHandler(
        dispatcher: SmsNotificationDispatcher,
        preferenceReader: TelephonyMetadataPreferenceReader,
    ): InboundMmsPersistenceHandler =
        InboundMmsPersistenceHandler(
            context = context,
            smsTransportGateway = NoOpSmsTransportGateway(),
            mobileDataChecker =
                object : MobileDataAvailabilityChecker {
                    override fun isMobileDataAvailable(): Boolean = false
                },
            postPersistenceCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpInboxSorter(),
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    preferenceReader = preferenceReader,
                ),
        )

    private data class RecordedNotification(
        val senderDisplayName: String?,
        val category: SmsCategory?,
        val otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        val categoryOverride: SmsCategory? = null,
    )

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val smsCalls = mutableListOf<RecordedNotification>()
        val mmsCalls = mutableListOf<RecordedNotification>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            smsCalls += RecordedNotification(null, null)
        }

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
        ) {
            smsCalls += RecordedNotification(senderDisplayName, category)
        }

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
        ) {
            smsCalls += RecordedNotification(senderDisplayName, category, otpMetadata)
        }

        @Suppress("LongParameterList")
        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            smartRepliesEnabled: Boolean,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            smsCalls +=
                RecordedNotification(
                    senderDisplayName = senderDisplayName,
                    category = category,
                    otpMetadata = otpMetadata,
                    categoryOverride = routingOptions.categoryOverride,
                )
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            mmsCalls += RecordedNotification(null, null)
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
        ) {
            mmsCalls += RecordedNotification(senderDisplayName, category)
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
        ) {
            mmsCalls += RecordedNotification(senderDisplayName, category, otpMetadata)
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class NoOpSmsTransportGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    class MinimalInsertProvider : ContentProvider() {
        private var nextId = 1L

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, nextId++)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"
    }
}

private fun inboundAllNonOtpRule(
    ruleId: String,
    sender: String,
    category: SmsCategory,
): ScopedMoveRuleEntity =
    ScopedMoveRuleEntity.fromModel(
        ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = sender,
            scope = RuleScope.ALL_NON_OTP,
            targetCategory = category,
            customFolderName = null,
            normalizedTemplateHash = "",
            intentLabels = emptySet(),
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        ),
    )

private fun inboundSimilarMessagesRule(
    ruleId: String,
    sender: String,
    category: SmsCategory,
    templateHash: String,
    intentLabels: Set<MessageLabel>,
): ScopedMoveRuleEntity =
    ScopedMoveRuleEntity.fromModel(
        ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = sender,
            scope = RuleScope.SIMILAR_MESSAGES,
            targetCategory = category,
            customFolderName = null,
            normalizedTemplateHash = templateHash,
            intentLabels = intentLabels,
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        ),
    )
