package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAh1InboxScamOtpFixesTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(db.passbookDao())
        scopedRepository =
            ScopedInboxRepository(
                database = db,
                passbookRepository = passbookRepository,
                ioDispatcher = testDispatcher,
            )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `thread open preserves personal-number phishing banner and OTP audit metadata`() =
        runTest(testDispatcher) {
            val phishingRecord = samplePhishingRecord()
            val alphanumericOtpRecord = sampleAlphanumericOtpRecord()
            val outboundRecord = sampleOutboundRecord()
            val vm =
                createEnrichedViewModel(
                    records = listOf(phishingRecord, alphanumericOtpRecord, outboundRecord),
                    threadId = 7L,
                )

            vm.bindConversation(senderAddress = "+919876543210", threadId = 7L)
            advanceUntilIdle()

            val loadedById =
                vm.uiState.value.messages
                    .associateBy { it.sms.messageId }
            val loadedPhishing = loadedById.getValue(phishingRecord.stableMessageId)
            val loadedOtp = loadedById.getValue(alphanumericOtpRecord.stableMessageId)
            val loadedOutbound = loadedById.getValue(outboundRecord.stableMessageId)

            assertNotNull(
                "Personal-number phishing SMS must show phishingBanner on thread open",
                loadedPhishing.decision.phishingBanner,
            )
            assertFalse(loadedPhishing.decision.passbookEligible)
            assertTrue(
                "Alphanumeric OTP SMS must receive MessageLabel.OTP",
                MessageLabel.OTP in loadedOtp.decision.labels,
            )
            assertNull(
                "Outbound user reply must not be flagged with a phishingBanner",
                loadedOutbound.decision.phishingBanner,
            )

            val auditPhishing =
                runBlocking { db.classificationAuditDao().getByMessageId(phishingRecord.stableMessageId) }
            val auditOtp =
                runBlocking { db.classificationAuditDao().getByMessageId(alphanumericOtpRecord.stableMessageId) }
            assertNotNull(auditPhishing)
            assertTrue("Room audit row must preserve phishingFlagged = true", auditPhishing!!.phishingFlagged)
            assertFalse("Room audit row must preserve passbookEligible = false", auditPhishing.passbookEligible)
            assertNotNull(auditOtp)
            assertTrue("Room audit row must preserve OTP label", auditOtp!!.labelsCsv.contains("OTP"))
        }

    @Test
    fun `move-rule changes preserve personal-number phishing banner and Room audit metadata`() =
        runTest(testDispatcher) {
            val phishingRecord = samplePhishingRecord()
            val vm = createEnrichedViewModel(records = listOf(phishingRecord), threadId = 7L)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 7L)
            advanceUntilIdle()

            vm.selectMessageForMove(phishingRecord.stableMessageId)
            vm.selectDestination(SmsCategory.PROMOTIONS)
            vm.selectScope(RuleScope.SIMILAR_MESSAGES)
            vm.applyScopedMove()
            advanceUntilIdle()

            val afterMovePhishing =
                vm.uiState.value.messages
                    .first { it.sms.messageId == phishingRecord.stableMessageId }
            assertNotNull(
                "phishingBanner must remain present after applyScopedMove",
                afterMovePhishing.decision.phishingBanner,
            )
            val auditAfterMove =
                runBlocking { db.classificationAuditDao().getByMessageId(phishingRecord.stableMessageId) }
            assertTrue(
                "Room audit row must still preserve phishingFlagged after applyScopedMove",
                auditAfterMove?.phishingFlagged == true,
            )

            val appliedRuleId =
                afterMovePhishing.decision.whyIsThisHere.appliedScopedRule
                    ?.ruleId
            assertNotNull("Expected scoped rule to be applied", appliedRuleId)
            vm.removeRule(appliedRuleId!!)
            advanceUntilIdle()

            val afterRemovePhishing =
                vm.uiState.value.messages
                    .first { it.sms.messageId == phishingRecord.stableMessageId }
            assertNotNull(
                "phishingBanner must remain present after removeRule",
                afterRemovePhishing.decision.phishingBanner,
            )
            val auditAfterRemove =
                runBlocking { db.classificationAuditDao().getByMessageId(phishingRecord.stableMessageId) }
            assertTrue(
                "Room audit row must still preserve phishingFlagged after removeRule",
                auditAfterRemove?.phishingFlagged == true,
            )
        }

    private fun samplePhishingRecord(): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = 101L,
            threadId = 7L,
            address = "+919876543210",
            body =
                "Urgent: Your SBI bank account KYC will be blocked today. " +
                    "Update your KYC now at http://bit.ly/fake-sbi-kyc",
            timestampEpochMs = 1_765_000_000_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    private fun sampleAlphanumericOtpRecord(): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = 102L,
            threadId = 7L,
            address = "+919876543210",
            body = "Use verification code B4N8Q2 to sign in. Valid for 5 minutes.",
            timestampEpochMs = 1_765_000_060_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    private fun sampleOutboundRecord(): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = 103L,
            threadId = 7L,
            address = "+919876543210",
            body = "Please update your KYC at the bank branch, not by SMS.",
            timestampEpochMs = 1_765_000_120_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
            subId = 1,
            isRead = true,
        )

    private fun createEnrichedViewModel(
        records: List<ThreadSmsRecord>,
        threadId: Long,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = passbookRepository,
            telephonyThreadRepository =
                FakeInMemoryTelephonyThreadRepository(
                    initialRecords = records,
                    resolvedThreadId = threadId,
                ),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            ioDispatcher = testDispatcher,
            draftSaveDebounceMs = 0L,
            classificationAuditDao = db.classificationAuditDao(),
            extractedOfferDao = db.extractedOfferDao(),
        )

    @Test
    fun `extractOtpCodeForBubble extracts alphanumeric and Indian-format OTPs accurately`() {
        assertEquals(
            "482916",
            extractOtpCodeForBubble(
                "482916 is your OTP for HDFC Bank txn of Rs. 1,250.00 on A/c XX4821. Valid for 10 mins.",
            ),
        )
        assertEquals(
            "B4N8Q2",
            extractOtpCodeForBubble(
                "Your one-time verification code is B4N8Q2. Do not share with anyone.",
            ),
        )
        assertEquals(
            "904218",
            extractOtpCodeForBubble(
                "Dear Customer, Rs. 2,500.00 payment requires OTP 904218 on Card ending 4821.",
            ),
        )
        assertNull(
            "Non-OTP financial SMS with amounts and dates must return null",
            extractOtpCodeForBubble(
                "Rs. 5,000.00 debited from A/c XX4821 on 12/12/2026. Avl Bal INR 42,000.",
            ),
        )
    }

    @Test
    fun `evaluateThreadRecordsDelta resolves and forwards isSavedContact for thread records`() =
        runTest(testDispatcher) {
            val savedSender = "+919900112233"
            val unsavedSender = "+919988776655"
            val savedContactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address == savedSender) {
                            ContactSummary(displayName = "Ananya", phoneNumber = savedSender)
                        } else {
                            null
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val savedRecord =
                ThreadSmsRecord(
                    providerId = 201L,
                    threadId = 21L,
                    address = savedSender,
                    body = "See you at 7pm tonight!",
                    timestampEpochMs = 1_765_010_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )
            val unsavedRecord =
                ThreadSmsRecord(
                    providerId = 202L,
                    threadId = 21L,
                    address = unsavedSender,
                    body = "Are you available tomorrow?",
                    timestampEpochMs = 1_765_010_060_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )

            val telephonyRepo =
                FakeInMemoryTelephonyThreadRepository(
                    initialRecords = listOf(savedRecord, unsavedRecord),
                    resolvedThreadId = 21L,
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    contactsResolver = savedContactsResolver,
                    ioDispatcher = testDispatcher,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = savedSender, threadId = 21L)
            advanceUntilIdle()

            val byId =
                vm.uiState.value.messages
                    .associateBy { it.sms.messageId }
            assertTrue(
                "Saved contact sender must have isSavedContact = true",
                byId.getValue(savedRecord.stableMessageId).sms.isSavedContact,
            )
            assertFalse(
                "Unsaved sender must have isSavedContact = false",
                byId.getValue(unsavedRecord.stableMessageId).sms.isSavedContact,
            )
        }

    @Test
    fun `resolveSimLabel never guesses slot via modulo-2 when SIM is removed or permission denied`() {
        val activeSims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 10,
                    simSlotIndex = 0,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    isDefaultSms = true,
                ),
                ActiveSimSlot(
                    subscriptionId = 12,
                    simSlotIndex = 1,
                    carrierName = "Jio",
                    displayName = "Jio",
                    isDefaultSms = false,
                ),
            )

        assertEquals("SIM 1", LiveConversationViewModel.resolveSimLabel(10, activeSims))
        assertEquals("SIM 2", LiveConversationViewModel.resolveSimLabel(12, activeSims))
        assertNull(
            "Removed SIM subscriptionId must return null instead of modulo-2 guess",
            LiveConversationViewModel.resolveSimLabel(15, activeSims),
        )
        assertNull(
            "Empty activeSims (READ_PHONE_STATE denied) must return null instead of modulo-2 guess",
            LiveConversationViewModel.resolveSimLabel(10, emptyList()),
        )
        assertNull(
            "Invalid subscriptionId must return null",
            LiveConversationViewModel.resolveSimLabel(
                SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                activeSims,
            ),
        )
    }

    @Test
    fun `bindConversation leaves outbound simLabel null when READ_PHONE_STATE is denied`() =
        runTest(testDispatcher) {
            val deniedSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = false

                    override fun getActiveSims(): List<ActiveSimSlot> = emptyList()

                    override fun getDefaultSmsSubscriptionId(): Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID
                }
            val outboundRec =
                ThreadSmsRecord(
                    providerId = 301L,
                    threadId = 31L,
                    address = "+919876543210",
                    body = "Sent on removed SIM",
                    timestampEpochMs = 1_765_020_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    subId = 15,
                    isRead = true,
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository =
                        FakeInMemoryTelephonyThreadRepository(
                            initialRecords = listOf(outboundRec),
                            resolvedThreadId = 31L,
                        ),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    activeSimProvider = deniedSimProvider,
                    ioDispatcher = testDispatcher,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919876543210", threadId = 31L)
            advanceUntilIdle()

            val outboundMeta = vm.uiState.value.outboundMetaByMessageId[outboundRec.stableMessageId]
            assertNotNull(outboundMeta)
            assertNull(
                "Outbound simLabel must be null when READ_PHONE_STATE is denied",
                outboundMeta!!.simLabel,
            )
        }
}
