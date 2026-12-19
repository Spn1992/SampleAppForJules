package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveConversationSuppressionLookupTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `foreground conversation bind scans suppressed IDs once and skips hidden message pruning`() =
        runBlocking {
            val now = 1_766_100_000_000L
            val metaId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 77L,
                        address = "VM-SWIGGY-P",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = now,
                        isRead = true,
                        displayTitle = "VM-SWIGGY-P",
                        previewSummary = "Vaulted offer",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 701L,
                    suppressedProviderUri = "content://sms/701",
                    envelopeFingerprint = "fp-701",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )

            val countingDao = CountingConversationPassbookDao(db.passbookDao())
            val passbookRepo = OfflinePassbookRepository(countingDao)
            val scopedRepo =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepo,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val threadRecords =
                listOf(
                    ThreadSmsRecord(
                        providerId = 701L,
                        threadId = 77L,
                        address = "VM-SWIGGY-P",
                        body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                        timestampEpochMs = now,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                    ThreadSmsRecord(
                        providerId = 702L,
                        threadId = 77L,
                        address = "VM-SWIGGY-P",
                        body = "Flat Rs.100 off on Swiggy orders above Rs.299. Use code SWIGGY100. Valid till tonight!",
                        timestampEpochMs = now + 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                )
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepo,
                    offlinePassbookRepository = passbookRepo,
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(threadRecords, resolvedThreadId = 77L),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    smsRoleController =
                        object : SmsRoleController {
                            override fun isSmsRoleAvailable(): Boolean = true

                            override fun isSmsRoleHeld(): Boolean = true

                            override fun isNotificationsPermissionGranted(): Boolean = true

                            override fun createRequestSmsRoleIntent(): Intent = Intent()

                            override fun createAppInfoSettingsIntent(): Intent = Intent()

                            override val packageName: String = context.packageName
                            override val sdkInt: Int = 34
                        },
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            viewModel.bindConversation(senderAddress = "VM-SWIGGY-P", threadId = 77L)

            assertEquals(
                "Foreground conversation bind must scan suppression_tombstone at most once per batch",
                1,
                countingDao.getAllSuppressedCalls.get(),
            )
            assertEquals(
                "Foreground conversation bind must not run getHiddenSuppressedSmsIds()",
                0,
                countingDao.getHiddenSuppressedCalls.get(),
            )
            assertEquals(
                "Foreground conversation bind must not run pruneHiddenSuppressedMessages()",
                0,
                countingDao.pruneHiddenCalls.get(),
            )
            assertEquals(listOf("sms:702"), passbookRepo.getAllMessagesSnapshot().map { it.smsId })
            assertEquals(
                listOf("sms:702"),
                db
                    .extractedOfferDao()
                    .observeAllOffers()
                    .first()
                    .map { it.sourceSmsId },
            )
        }

    private class CountingConversationPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val getAllSuppressedCalls = AtomicInteger(0)
        val getHiddenSuppressedCalls = AtomicInteger(0)
        val pruneHiddenCalls = AtomicInteger(0)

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
