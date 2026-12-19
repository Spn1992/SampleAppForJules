package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatchSuppressionAndReminderLookupTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `evaluateAndPersistBatch reuses precomputed suppressedSmsIds and skips prune when pruneHiddenSuppressed is false`() =
        runTest {
            val now = 1_766_000_000_000L
            seedSuppressionTombstone(providerId = 801L, ownershipState = MessageStorageState.VAULT_OWNED, now = now)
            seedSuppressionTombstone(providerId = 802L, ownershipState = MessageStorageState.TRASH_OWNED, now = now)

            val countingDao = CountingSuppressionPassbookDao(database.passbookDao())
            val passbookRepo = OfflinePassbookRepository(countingDao)
            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookRepository = passbookRepo,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val precomputedSuppressed = passbookRepo.getSuppressedPassbookSmsIds()
            assertEquals(setOf("sms:801", "sms:802"), precomputedSuppressed)
            countingDao.resetCounts()

            val batch =
                listOf(
                    IncomingSms(
                        messageId = "sms:801",
                        sender = "AD-HDFCBK-T",
                        body = "INR 2,500.00 debited from A/c XX4821 at SWIGGY via UPI Ref 634512345678.",
                        timestampEpochMs = now,
                    ),
                    IncomingSms(
                        messageId = "sms:802",
                        sender = "VM-SWIGGY-P",
                        body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                        timestampEpochMs = now + 1_000L,
                    ),
                    IncomingSms(
                        messageId = "sms:803",
                        sender = "AD-HDFCBK-T",
                        body = "INR 1,200.00 debited from A/c XX4821 at ZOMATO via UPI Ref 634512345679.",
                        timestampEpochMs = now + 2_000L,
                    ),
                    IncomingSms(
                        messageId = "sms:804",
                        sender = "VM-ZOMATO-P",
                        body = "Flat Rs.100 off on Zomato orders above Rs.299. Use code ZOMATO100. Valid till tonight!",
                        timestampEpochMs = now + 3_000L,
                    ),
                )

            scopedRepo.evaluateAndPersistBatch(
                messages = batch,
                nowEpochMs = now,
                suppressedSmsIds = precomputedSuppressed,
                pruneHiddenSuppressed = false,
            )

            assertEquals(
                "Precomputed suppressedSmsIds must avoid rescanning suppression_tombstone",
                0,
                countingDao.getAllSuppressedCalls.get(),
            )
            assertEquals(
                "pruneHiddenSuppressed = false must skip getHiddenSuppressedSmsIds()",
                0,
                countingDao.getHiddenSuppressedCalls.get(),
            )
            assertEquals(
                "pruneHiddenSuppressed = false must skip pruneHiddenSuppressedMessages()",
                0,
                countingDao.pruneHiddenCalls.get(),
            )

            val storedSmsIds = passbookRepo.getAllMessagesSnapshot().map { it.smsId }.toSet()
            assertEquals(setOf("sms:803", "sms:804"), storedSmsIds)
            assertFalse("sms:801" in storedSmsIds)
            assertFalse("sms:802" in storedSmsIds)

            val storedTxnSourceIds =
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(setOf("sms:803"), storedTxnSourceIds)

            val storedOfferSourceIds =
                database
                    .extractedOfferDao()
                    .observeAllOffers()
                    .first()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(setOf("sms:804"), storedOfferSourceIds)
        }

    @Test
    fun `evaluateAndPersistBatch with null suppressedSmsIds and pruneHiddenSuppressed false fetches suppressed IDs once`() =
        runTest {
            val now = 1_766_000_100_000L
            seedSuppressionTombstone(providerId = 811L, ownershipState = MessageStorageState.VAULT_OWNED, now = now)

            val countingDao = CountingSuppressionPassbookDao(database.passbookDao())
            val passbookRepo = OfflinePassbookRepository(countingDao)
            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookRepository = passbookRepo,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val batch =
                listOf(
                    IncomingSms(
                        messageId = "sms:811",
                        sender = "VM-SWIGGY-P",
                        body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                        timestampEpochMs = now,
                    ),
                    IncomingSms(
                        messageId = "sms:812",
                        sender = "VM-ZOMATO-P",
                        body = "Flat Rs.100 off on Zomato orders above Rs.299. Use code ZOMATO100. Valid till tonight!",
                        timestampEpochMs = now + 1_000L,
                    ),
                )

            scopedRepo.evaluateAndPersistBatch(
                messages = batch,
                nowEpochMs = now,
                suppressedSmsIds = null,
                pruneHiddenSuppressed = false,
            )

            assertEquals(
                "evaluateAndPersistBatch must fetch suppressed IDs once and reuse across ledger and offers",
                1,
                countingDao.getAllSuppressedCalls.get(),
            )
            assertEquals(0, countingDao.getHiddenSuppressedCalls.get())
            assertEquals(0, countingDao.pruneHiddenCalls.get())
            assertEquals(listOf("sms:812"), passbookRepo.getAllMessagesSnapshot().map { it.smsId })
            assertEquals(
                listOf("sms:812"),
                database
                    .extractedOfferDao()
                    .observeAllOffers()
                    .first()
                    .map { it.sourceSmsId },
            )
        }

    @Test
    fun `extractAndPersistOffers performs zero suppression queries when batch has zero promotion or offer candidates`() =
        runTest {
            val now = 1_766_000_200_000L
            seedSuppressionTombstone(providerId = 821L, ownershipState = MessageStorageState.VAULT_OWNED, now = now)

            val countingDao = CountingSuppressionPassbookDao(database.passbookDao())
            val passbookRepo = OfflinePassbookRepository(countingDao)
            val scorer = JointSmsScorer()
            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    scorer = scorer,
                    passbookRepository = passbookRepo,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val nonPromoMessages =
                listOf(
                    IncomingSms(
                        messageId = "sms:822",
                        sender = "+919876543210",
                        body = "Are we still on for lunch at 1pm?",
                        timestampEpochMs = now,
                    ),
                    IncomingSms(
                        messageId = "sms:823",
                        sender = "AD-HDFCBK-S",
                        body = "Your OTP is 482910 for NetBanking login. Do not share.",
                        timestampEpochMs = now + 1_000L,
                    ),
                )
            val decisions =
                nonPromoMessages.zip(scorer.classifyBatch(nonPromoMessages))

            scopedRepo.extractAndPersistOffers(
                decisions = decisions,
                nowEpochMs = now,
                suppressedSmsIds = null,
            )

            assertEquals(
                "extractAndPersistOffers must run 0 suppression queries when no promotion/offer candidates exist",
                0,
                countingDao.getAllSuppressedCalls.get(),
            )
        }

    @Test
    fun `getRemindersByIds returns matching non-suppressed reminders and excludes vaulted, trashed, and non-provider-backed ones`() =
        runTest {
            val now = 1_766_000_300_000L
            seedSuppressionTombstone(providerId = 901L, ownershipState = MessageStorageState.VAULT_OWNED, now = now)
            seedSuppressionTombstone(providerId = 902L, ownershipState = MessageStorageState.TRASH_OWNED, now = now)
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 20L,
                    address = "AD-AIRTEL-S",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 903L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = "AD-AIRTEL-S",
                    previewSummary = "Hidden meta row",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )

            val visibleSmsReminder = sampleReminder("rem-visible-sms", sourceMessageId = 900L, now = now)
            val manualReminder = sampleReminder("rem-manual", sourceMessageId = null, now = now)
            val vaultedReminder = sampleReminder("rem-vaulted", sourceMessageId = 901L, now = now)
            val trashedReminder = sampleReminder("rem-trashed", sourceMessageId = 902L, now = now)
            val hiddenMetaReminder = sampleReminder("rem-hidden-meta", sourceMessageId = 903L, now = now)
            val unrequestedReminder = sampleReminder("rem-unrequested", sourceMessageId = 904L, now = now)

            val dao = database.reminderScheduleDao()
            dao.upsertReminders(
                listOf(
                    visibleSmsReminder,
                    manualReminder,
                    vaultedReminder,
                    trashedReminder,
                    hiddenMetaReminder,
                    unrequestedReminder,
                ),
            )

            val results =
                dao.getRemindersByIds(
                    listOf(
                        "rem-visible-sms",
                        "rem-manual",
                        "rem-vaulted",
                        "rem-trashed",
                        "rem-hidden-meta",
                        "rem-missing",
                    ),
                )
            val returnedIds = results.map { it.reminderId }.toSet()
            assertEquals(setOf("rem-visible-sms", "rem-manual"), returnedIds)
            assertTrue("rem-unrequested" !in returnedIds)
        }

    private suspend fun seedSuppressionTombstone(
        providerId: Long,
        ownershipState: MessageStorageState,
        now: Long,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10L,
                    address = "AD-TEST-S",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = ownershipState,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = "AD-TEST-S",
                    previewSummary = "Hidden",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = providerId,
                suppressedProviderUri = "content://sms/$providerId",
                envelopeFingerprint = "fp-$providerId",
                ownershipState = ownershipState,
                createdAtMillis = now,
            ),
        )
    }

    private fun sampleReminder(
        id: String,
        sourceMessageId: Long?,
        now: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = sourceMessageId,
            reminderType = ReminderType.BILL.name,
            title = "Reminder $id",
            providerName = "Provider",
            eventEpochMillis = now + 3_600_000L,
            amountPaise = 10_000L,
            referenceCode = "REF-$id",
            status = ReminderStatus.ACTIVE.name,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private class CountingSuppressionPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val getAllSuppressedCalls = AtomicInteger(0)
        val getHiddenSuppressedCalls = AtomicInteger(0)
        val pruneHiddenCalls = AtomicInteger(0)

        fun resetCounts() {
            getAllSuppressedCalls.set(0)
            getHiddenSuppressedCalls.set(0)
            pruneHiddenCalls.set(0)
        }

        override suspend fun getAllSuppressedPassbookSmsIds(): List<String> {
            getAllSuppressedCalls.incrementAndGet()
            return delegate.getAllSuppressedPassbookSmsIds()
        }

        override suspend fun getHiddenSuppressedSmsIds(): List<String> {
            getHiddenSuppressedCalls.incrementAndGet()
            return delegate.getHiddenSuppressedSmsIds()
        }

        override suspend fun pruneHiddenSuppressedMessages(): Int {
            pruneHiddenCalls.incrementAndGet()
            return delegate.pruneHiddenSuppressedMessages()
        }

        override suspend fun syncDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
            pruneHiddenSuppressed: Boolean,
            precomputedSuppressedIds: Set<String>?,
        ) {
            super.syncDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
                precomputedSuppressedIds = precomputedSuppressedIds,
            )
        }

        override suspend fun replaceDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
            precomputedSuppressedIds: Set<String>?,
            pruneHiddenSuppressed: Boolean,
        ) {
            super.replaceDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
                precomputedSuppressedIds = precomputedSuppressedIds,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }
    }
}
