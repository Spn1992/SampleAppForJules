package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.ExtractedOtp
import com.mysmsapp.privatesms.intelligence.extractors.OtpExtractorBoundary
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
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
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAt4InboxTriageAndEnrichmentTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    @Suppress("LongMethod")
    fun `LiveConversationViewModel delegates enrichment once via MessageEnrichmentPipeline and preserves phishing OTP guard`() =
        runTest(testDispatcher) {
            val scamEvaluationCalls = AtomicInteger(0)
            val otpExtractionCalls = AtomicInteger(0)
            val delegateDetector = DeterministicScamDetector()
            val delegateOtpExtractor = DeterministicOtpExtractor()
            val countingDetector =
                object : ScamSignalBoundary {
                    override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult {
                        scamEvaluationCalls.incrementAndGet()
                        return delegateDetector.evaluate(input)
                    }
                }
            val countingOtpExtractor =
                object : OtpExtractorBoundary {
                    override fun extract(body: String): ExtractedOtp? {
                        otpExtractionCalls.incrementAndGet()
                        return delegateOtpExtractor.extract(body)
                    }
                }
            val scopedRepository =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                    scamDetector = countingDetector,
                    otpExtractor = countingOtpExtractor,
                )

            val phishingWithOtp =
                ThreadSmsRecord(
                    providerId = 501L,
                    threadId = 41L,
                    address = "+919876543210",
                    body =
                        "Urgent: Your SBI bank account KYC will be blocked today. " +
                            "Update your KYC now at http://bit.ly/fake-sbi-kyc immediately.",
                    timestampEpochMs = 1_765_000_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )
            val legitimateOtp =
                ThreadSmsRecord(
                    providerId = 502L,
                    threadId = 41L,
                    address = "AX-HDFCBK-T",
                    body = "Use verification code B4N8Q2 to sign in. Valid for 5 minutes.",
                    timestampEpochMs = 1_765_000_060_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )
            val outboundReply =
                ThreadSmsRecord(
                    providerId = 503L,
                    threadId = 41L,
                    address = "+919876543210",
                    body = "Thanks, I will visit the bank branch directly.",
                    timestampEpochMs = 1_765_000_120_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    subId = 1,
                    isRead = true,
                )

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository =
                        FakeInMemoryTelephonyThreadRepository(
                            initialRecords = listOf(phishingWithOtp, legitimateOtp, outboundReply),
                            resolvedThreadId = 41L,
                        ),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    ioDispatcher = testDispatcher,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919876543210", threadId = 41L)
            advanceUntilIdle()

            // Only the 2 inbound messages should be evaluated by the scam detector, and ONLY once each
            // (no duplicate local enrichment pass in LiveConversationViewModel).
            assertEquals(
                "Expected scam detector to run once per inbound message via shared pipeline",
                2,
                scamEvaluationCalls.get(),
            )
            // OTP extractor must be skipped on the phishing SMS (PR #246 phishing-OTP guard) and
            // never invoked redundantly across enrichment passes.
            assertTrue(
                "Expected OTP extractor to run at most once (skipped on phishing SMS and outbound reply)",
                otpExtractionCalls.get() <= 1,
            )

            val loadedById =
                vm.uiState.value.messages
                    .associateBy { it.sms.messageId }
            val phishingDecision = loadedById.getValue(phishingWithOtp.stableMessageId).decision
            val otpDecision = loadedById.getValue(legitimateOtp.stableMessageId).decision
            val outboundDecision = loadedById.getValue(outboundReply.stableMessageId).decision

            assertNotNull("Phishing SMS must still receive phishingBanner", phishingDecision.phishingBanner)
            assertFalse(
                "PR #246 phishing-OTP guard must suppress MessageLabel.OTP when phishingBanner is set",
                MessageLabel.OTP in phishingDecision.labels,
            )
            assertTrue(
                "Legitimate OTP SMS must receive MessageLabel.OTP",
                MessageLabel.OTP in otpDecision.labels,
            )
            assertNull("Outbound reply must not have phishingBanner", outboundDecision.phishingBanner)
        }

    @Test
    @Suppress("LongMethod")
    fun `archived thread stays archived for older messages and auto-unarchives when newer message arrives`() =
        runTest(testDispatcher) {
            val scopedRepository =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            val archivedAtMs = 1_765_000_500_000L
            runBlocking {
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:55",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
            }

            val olderRecord =
                ThreadSmsRecord(
                    providerId = 601L,
                    threadId = 55L,
                    address = "+919811122233",
                    body = "Old message before archive",
                    timestampEpochMs = archivedAtMs - 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )
            val fakeRepo =
                FakeInMemoryTelephonyThreadRepository(
                    initialRecords = listOf(olderRecord),
                    resolvedThreadId = 55L,
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository = fakeRepo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    ioDispatcher = testDispatcher,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919811122233", threadId = 55L)
            advanceUntilIdle()

            val stateAfterOldLoad = runBlocking { db.threadTriageStateDao().getByThreadKey("thread:55") }
            assertTrue(
                "Loading only older messages must keep thread archived",
                stateAfterOldLoad?.isArchived == true,
            )

            // Now a newer message arrives after the archive timestamp
            fakeRepo.receiveSms(
                ThreadSmsRecord(
                    providerId = 602L,
                    threadId = 55L,
                    address = "+919811122233",
                    body = "New reply after archive!",
                    timestampEpochMs = archivedAtMs + 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = false,
                ),
            )
            advanceUntilIdle()

            val stateAfterNewMessage = runBlocking { db.threadTriageStateDao().getByThreadKey("thread:55") }
            assertFalse(
                "Receiving a newer message in an archived thread must auto-unarchive it",
                stateAfterNewMessage?.isArchived == true,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `archived sender-keyed thread with normalized grouping or canonical key auto-unarchives on newer message`() =
        runTest(testDispatcher) {
            val scopedRepository =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            val archivedAtMs = 1_765_000_500_000L
            runBlocking {
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "sender:9811122244",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "sender:+919811122244",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
            }

            val newerRecord =
                ThreadSmsRecord(
                    providerId = 701L,
                    threadId = 0L,
                    address = "+91 98111-22244",
                    body = "Hello after archive",
                    timestampEpochMs = archivedAtMs + 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = false,
                )
            val fakeRepo =
                FakeInMemoryTelephonyThreadRepository(
                    initialRecords = listOf(newerRecord),
                    resolvedThreadId = -1L,
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository = fakeRepo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    ioDispatcher = testDispatcher,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+91 98111-22244", threadId = -1L)
            advanceUntilIdle()

            assertFalse(
                "10-digit grouping sender key must auto-unarchive",
                runBlocking { db.threadTriageStateDao().getByThreadKey("sender:9811122244")?.isArchived == true },
            )
            assertFalse(
                "E.164 canonical sender key must auto-unarchive",
                runBlocking { db.threadTriageStateDao().getByThreadKey("sender:+919811122244")?.isArchived == true },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `archived thread stays archived on newer message when keepArchivedChatsArchived is enabled`() =
        runTest(testDispatcher) {
            val scopedRepository =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            val archivedAtMs = 1_765_000_500_000L
            runBlocking {
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:56",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
                db.appMetadataDao().upsertValue(
                    key = KEY_KEEP_ARCHIVED_CHATS_ARCHIVED,
                    value = "true",
                    nowMillis = archivedAtMs,
                )
            }

            val newerRecord =
                ThreadSmsRecord(
                    providerId = 801L,
                    threadId = 56L,
                    address = "+919811122255",
                    body = "New message while keep archived is enabled",
                    timestampEpochMs = archivedAtMs + 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = false,
                )
            val fakeRepo =
                FakeInMemoryTelephonyThreadRepository(
                    initialRecords = listOf(newerRecord),
                    resolvedThreadId = 56L,
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository = fakeRepo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    appMetadataDao = db.appMetadataDao(),
                    ioDispatcher = testDispatcher,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919811122255", threadId = 56L)
            advanceUntilIdle()

            assertTrue(
                "Newer incoming message must keep thread archived when keepArchivedChatsArchived is enabled",
                runBlocking { db.threadTriageStateDao().getByThreadKey("thread:56")?.isArchived == true },
            )
        }
}
