package com.mysmsapp.privatesms

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN233InboxMoveRuleAnchorSyncTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var scopedInboxRepository: ScopedInboxRepository

    private val baseTime = 1_793_700_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(db.passbookDao())
        scopedInboxRepository =
            ScopedInboxRepository(
                database = db,
                passbookRepository = passbookRepository,
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `inbox thread move resolves latestMessageId and real stored body without writing thread_anchor IDs`() =
        runTest {
            val fullDebitBody =
                "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                    "UPI Ref 634011229404. Avl Bal: INR 42,100.00."
            val debitSms =
                IncomingSms(
                    messageId = "sms:7001",
                    sender = "AX-HDFCBK-S",
                    body = fullDebitBody,
                    timestampEpochMs = baseTime,
                    simSlot = 1,
                )
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(debitSms),
                nowEpochMs = baseTime,
                persistDerivedLedger = true,
            )
            assertEquals(1, db.passbookDao().getTransactionsSnapshot().size)

            val thread =
                InboxThreadSummary(
                    threadKey = "thread_hdfc_7001",
                    threadId = 701L,
                    senderAddress = "AX-HDFCBK-S",
                    displayTitle = "HDFC Bank",
                    avatarInitials = "HB",
                    snippet = "INR 1,450.00 debited...",
                    isMms = false,
                    timestampEpochMs = baseTime,
                    formattedTimestamp = "10:00 AM",
                    unreadCount = 0,
                    category = SmsCategory.TRANSACTIONS,
                    latestMessageId = "sms:7001",
                )

            val anchors =
                resolveInboxMoveAnchorMessages(
                    threads = listOf(thread),
                    scope = RuleScope.JUST_THIS_MESSAGE,
                    contactsResolver = EmptyContactsResolver,
                    scopedInboxRepository = scopedInboxRepository,
                )
            assertEquals(1, anchors.size)
            assertEquals("sms:7001", anchors.single().messageId)
            assertEquals(fullDebitBody, anchors.single().body)
            assertEquals(1, anchors.single().simSlot)

            scopedInboxRepository.applyMoveDecisions(
                anchorMessages = anchors,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 60_000L,
            )

            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(db.passbookDao().getAccountsSnapshot().isEmpty())
            assertTrue(db.singleMessageOverrideDao().getAllOverrides().none { it.messageId.startsWith("thread_anchor:") })
            assertTrue(db.classificationAuditDao().getAllReachableInAllMessages().none { it.messageId.startsWith("thread_anchor:") })
            assertEquals(SmsCategory.PROMOTIONS.name, db.singleMessageOverrideDao().getByMessageId("sms:7001")?.targetCategory)
        }

    @Test
    @Suppress("LongMethod")
    fun `inbox thread move resolves provider-backed FTS body and syncs extracted_offers`() =
        runTest {
            val fullOfferBody =
                "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!"
            val metaId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 801L,
                        address = "VM-SWIGGY-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 8001L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime,
                        isRead = false,
                        displayTitle = "Swiggy",
                        previewSummary = "Flat Rs.150 off...",
                        simSlot = 0,
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            db.boundedMessageQueryDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = "VM-SWIGGY-S",
                    displayTitle = "Swiggy",
                    searchableBody = fullOfferBody,
                ),
            )

            val thread =
                InboxThreadSummary(
                    threadKey = "thread_swiggy_8001",
                    threadId = 801L,
                    senderAddress = "VM-SWIGGY-S",
                    displayTitle = "Swiggy",
                    avatarInitials = "SW",
                    snippet = "Flat Rs.150 off...",
                    isMms = false,
                    timestampEpochMs = baseTime,
                    formattedTimestamp = "10:05 AM",
                    unreadCount = 1,
                    category = SmsCategory.PERSONAL,
                    latestMessageId = "sms:8001",
                )

            val anchors =
                resolveInboxMoveAnchorMessages(
                    threads = listOf(thread),
                    scope = RuleScope.JUST_THIS_MESSAGE,
                    contactsResolver = EmptyContactsResolver,
                    scopedInboxRepository = scopedInboxRepository,
                )
            assertEquals("sms:8001", anchors.single().messageId)
            assertEquals(fullOfferBody, anchors.single().body)

            scopedInboxRepository.applyMoveDecisions(
                anchorMessages = anchors,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 60_000L,
            )

            val offers = db.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(listOf("sms:8001"), offers.map { it.sourceSmsId })
            assertEquals("SWIGGY150", offers.single().couponCode)
            assertFalse(db.passbookDao().getAllMessagesSnapshot().any { it.smsId.startsWith("thread_anchor:") })
        }

    @Test
    @Suppress("LongMethod")
    fun `missing latestMessageId skips JUST_THIS_MESSAGE and still applies scoped sender rule without synthetic IDs`() =
        runTest {
            val realOfferSms =
                IncomingSms(
                    messageId = "sms:9002",
                    sender = "VM-SWIGGY-S",
                    body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMs = baseTime,
                )
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(realOfferSms),
                nowEpochMs = baseTime,
            )
            assertEquals(1, db.extractedOfferDao().countAll())

            val threadWithoutId =
                InboxThreadSummary(
                    threadKey = "thread_swiggy_no_id",
                    threadId = 902L,
                    senderAddress = "VM-SWIGGY-S",
                    displayTitle = "Swiggy",
                    avatarInitials = "SW",
                    snippet = "Flat Rs.150 off on Swiggy...",
                    isMms = false,
                    timestampEpochMs = baseTime,
                    formattedTimestamp = "10:10 AM",
                    unreadCount = 0,
                    category = SmsCategory.PROMOTIONS,
                    latestMessageId = null,
                )

            // JUST_THIS_MESSAGE skips thread with no canonical ID
            val singleAnchors =
                resolveInboxMoveAnchorMessages(
                    threads = listOf(threadWithoutId),
                    scope = RuleScope.JUST_THIS_MESSAGE,
                    contactsResolver = EmptyContactsResolver,
                    scopedInboxRepository = scopedInboxRepository,
                )
            assertTrue(singleAnchors.isEmpty())

            // ALL_NON_OTP creates sender rule, rematerializes real stored message, and writes zero synthetic IDs
            val scopedAnchors =
                resolveInboxMoveAnchorMessages(
                    threads = listOf(threadWithoutId),
                    scope = RuleScope.ALL_NON_OTP,
                    contactsResolver = EmptyContactsResolver,
                    scopedInboxRepository = scopedInboxRepository,
                )
            assertEquals(1, scopedAnchors.size)
            assertEquals("", scopedAnchors.single().messageId)

            scopedInboxRepository.applyMoveDecisions(
                anchorMessages = scopedAnchors,
                targetCategory = SmsCategory.SPAM,
                scope = RuleScope.ALL_NON_OTP,
                nowEpochMs = baseTime + 60_000L,
            )

            assertEquals(1, db.scopedMoveRuleDao().countAll())
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().isEmpty())
            assertTrue(db.singleMessageOverrideDao().getAllOverrides().isEmpty())
            assertTrue(
                db.classificationAuditDao().getAllReachableInAllMessages().none {
                    it.messageId.isBlank() ||
                        it.messageId.startsWith("thread_anchor:")
                },
            )
        }
}
