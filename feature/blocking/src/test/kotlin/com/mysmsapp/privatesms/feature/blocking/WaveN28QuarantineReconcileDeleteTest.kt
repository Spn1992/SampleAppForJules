package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.PassbookCleanupHook
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN28QuarantineReconcileDeleteTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeTelephonyProviderGateway(
        var allowDelete: Boolean = true,
        var failReadWith: Throwable? = null,
    ) : TelephonyProviderGateway {
        val smsMap = LinkedHashMap<Long, SmsEnvelope>()
        val deletedSmsIds = mutableListOf<Long>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
            failReadWith?.let { throw it }
            return smsMap[providerSmsId]
        }

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsMap.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean {
            if (!allowDelete) return false
            deletedSmsIds += providerSmsId
            return smsMap.remove(providerSmsId) != null
        }

        override fun deleteMms(providerPduId: Long): Boolean = allowDelete

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            smsMap[envelope.originalProviderId] = envelope
            return InsertedProviderMessage(
                providerId = envelope.originalProviderId,
                threadId = envelope.originalThreadId,
                providerUri = canonicalUri(MessageProtocol.SMS, envelope.originalProviderId),
            )
        }

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = throw UnsupportedOperationException("Not used in test")

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$providerId"
                MessageProtocol.MMS -> "content://mms/$providerId"
            }
    }

    private fun createStateMachine(providerGateway: FakeTelephonyProviderGateway): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = database.vaultTrashDao(),
            providerGateway = providerGateway,
            attachmentCrypto = mockk<TinkStreamingAttachmentCrypto>(relaxed = true),
            passbookCleanupHook =
                PassbookCleanupHook { ids ->
                    database.passbookDao().deleteMessagesAndDerivedByIds(ids)
                },
        )

    private fun createReconciler(
        providerGateway: FakeTelephonyProviderGateway,
        stateMachine: VaultTrashStateMachine,
    ): TelephonySyncReconciler =
        TelephonySyncReconciler(
            dao = database.vaultTrashDao(),
            providerGateway = providerGateway,
            stateMachine = stateMachine,
        )

    private fun createRepository(
        providerGateway: FakeTelephonyProviderGateway,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
        recordedReconciledUris: MutableList<String> = mutableListOf(),
    ): BlockingRepository {
        val stateMachine = createStateMachine(providerGateway)
        val reconciler = createReconciler(providerGateway, stateMachine)
        return BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            vaultTrashStateMachine = stateMachine,
            scanConfig = QuarantinedScanConfig(computeDispatcher = computeDispatcher),
            reconcileProviderUri = { uri ->
                recordedReconciledUris += uri
                reconciler.reconcileWithProvider(triggeredUri = uri, includeHiddenCounts = false)
            },
        )
    }

    private suspend fun seedUnindexedProviderSpamSms(
        providerGateway: FakeTelephonyProviderGateway,
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long = 1_740_000_000_000L,
    ) {
        providerGateway.smsMap[providerId] =
            SmsEnvelope(
                originalProviderId = providerId,
                originalThreadId = 11L,
                address = sender,
                body = body,
                dateMillis = timestampMillis,
                dateSentMillis = timestampMillis,
                smsType = 1,
                read = false,
                seen = false,
            )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:$providerId",
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = timestampMillis,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = timestampMillis,
                    updatedAt = timestampMillis,
                ),
            ),
        )
    }

    private suspend fun seedIndexedProviderSpamSms(
        providerGateway: FakeTelephonyProviderGateway,
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long = 1_740_000_000_000L,
    ): Long {
        seedUnindexedProviderSpamSms(
            providerGateway = providerGateway,
            providerId = providerId,
            sender = sender,
            body = body,
            timestampMillis = timestampMillis,
        )
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 11L,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = false,
                    displayTitle = sender,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        database.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = sender,
                displayTitle = sender,
                searchableBody = body,
            ),
        )
        return metaId
    }

    private suspend fun seedOrphanedLocalSpamSms(
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long = 1_740_000_000_000L,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:$providerId",
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = timestampMillis,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = timestampMillis,
                    updatedAt = timestampMillis,
                ),
            ),
        )
    }

    @Test
    fun deleteQuarantinedMessage_defaultsToMoveToRecycleBinAndReconcilesUnindexedSpam() =
        runBlocking {
            val gateway = FakeTelephonyProviderGateway()
            val reconciledUris = mutableListOf<String>()
            seedUnindexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 501L,
                sender = "VM-UNINDEXED-P",
                body = "Unindexed spam offer",
            )
            // Unrelated provider SMS should not be reconciled or touched
            gateway.smsMap[502L] =
                SmsEnvelope(
                    originalProviderId = 502L,
                    originalThreadId = 12L,
                    address = "+919800000001",
                    body = "Unrelated inbox message",
                    dateMillis = 1_740_000_000_100L,
                    dateSentMillis = 1_740_000_000_100L,
                    smsType = 1,
                    read = true,
                    seen = true,
                )
            assertNull(database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, 501L))

            val repository = createRepository(gateway, recordedReconciledUris = reconciledUris)
            val result = repository.deleteQuarantinedMessage("sms:501")

            assertEquals(listOf("content://sms/501"), reconciledUris)
            assertEquals(
                BatchDeleteResult(
                    affectedCount = 1,
                    movedToRecycleBinCount = 1,
                    permanentlyDeletedCount = 0,
                    orphanedCount = 0,
                ),
                result,
            )
            assertEquals(listOf(501L), gateway.deletedSmsIds)
            assertNull(gateway.readSmsEnvelope(501L))
            assertNotNull(gateway.readSmsEnvelope(502L))
            val trashedMetas = database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED)
            assertEquals(1, trashedMetas.size)
            assertEquals("VM-UNINDEXED-P", trashedMetas.single().address)
            assertNull(database.passbookDao().getSmsById("sms:501"))
        }

    @Test
    fun deleteQuarantinedMessage_deletePermanently_reconcilesUnindexedSpamAndPurgesFromProvider() =
        runBlocking {
            val gateway = FakeTelephonyProviderGateway()
            val reconciledUris = mutableListOf<String>()
            seedUnindexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 503L,
                sender = "VM-UNINDEXED-PERM-P",
                body = "Unindexed permanent delete spam",
            )
            assertNull(database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, 503L))

            val repository = createRepository(gateway, recordedReconciledUris = reconciledUris)
            val result =
                repository.deleteQuarantinedMessage(
                    smsId = "sms:503",
                    mode = QuarantineBatchDeleteMode.DELETE_PERMANENTLY,
                )

            assertEquals(listOf("content://sms/503"), reconciledUris)
            assertEquals(
                BatchDeleteResult(
                    affectedCount = 1,
                    movedToRecycleBinCount = 0,
                    permanentlyDeletedCount = 1,
                    orphanedCount = 0,
                ),
                result,
            )
            assertEquals(listOf(503L), gateway.deletedSmsIds)
            assertNull(gateway.readSmsEnvelope(503L))
            assertNull(database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, 503L))
            assertNull(database.passbookDao().getSmsById("sms:503"))
        }

    @Test
    fun deleteQuarantinedMessages_moveToRecycleBin_reconcilesOnlyMissingUrisAndTransitionsToTrashOwned() =
        runBlocking {
            val gateway = FakeTelephonyProviderGateway()
            val reconciledUris = mutableListOf<String>()
            seedIndexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 601L,
                sender = "VM-INDEXED-P",
                body = "Already indexed spam",
            )
            seedUnindexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 602L,
                sender = "VM-UNINDEXED-P",
                body = "Unindexed spam 1",
            )
            seedUnindexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 603L,
                sender = "VM-UNINDEXED2-P",
                body = "Unindexed spam 2",
            )

            val repository = createRepository(gateway, recordedReconciledUris = reconciledUris)
            val result =
                repository.deleteQuarantinedMessages(
                    smsIds = listOf("sms:601", "sms:602", "sms:603"),
                    mode = QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN,
                )

            // Only missing IDs 602 and 603 are reconciled; already-indexed 601 is skipped
            assertEquals(listOf("content://sms/602", "content://sms/603"), reconciledUris)
            assertEquals(3, result.affectedCount)
            assertEquals(3, result.movedToRecycleBinCount)
            assertEquals(0, result.permanentlyDeletedCount)
            assertEquals(0, result.orphanedCount)

            val trashedMetas = database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED)
            assertEquals(3, trashedMetas.size)
            assertEquals(setOf("VM-INDEXED-P", "VM-UNINDEXED-P", "VM-UNINDEXED2-P"), trashedMetas.map { it.address }.toSet())
            assertTrue(gateway.smsMap.isEmpty())
            assertNull(database.passbookDao().getSmsById("sms:601"))
            assertNull(database.passbookDao().getSmsById("sms:602"))
            assertNull(database.passbookDao().getSmsById("sms:603"))
        }

    @Test
    fun deleteQuarantinedMessages_deletePermanently_reconcilesUnindexedSpamAndPurgesFromProvider() =
        runBlocking {
            val gateway = FakeTelephonyProviderGateway()
            val reconciledUris = mutableListOf<String>()
            seedUnindexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 701L,
                sender = "VM-PERM1-P",
                body = "Unindexed permanent delete 1",
            )
            seedUnindexedProviderSpamSms(
                providerGateway = gateway,
                providerId = 702L,
                sender = "VM-PERM2-P",
                body = "Unindexed permanent delete 2",
            )

            val repository = createRepository(gateway, recordedReconciledUris = reconciledUris)
            val result =
                repository.deleteQuarantinedMessages(
                    smsIds = listOf("sms:701", "sms:702"),
                    mode = QuarantineBatchDeleteMode.DELETE_PERMANENTLY,
                )

            assertEquals(listOf("content://sms/701", "content://sms/702"), reconciledUris)
            assertEquals(2, result.affectedCount)
            assertEquals(0, result.movedToRecycleBinCount)
            assertEquals(2, result.permanentlyDeletedCount)
            assertEquals(0, result.orphanedCount)
            assertEquals(setOf(701L, 702L), gateway.deletedSmsIds.toSet())
            assertTrue(gateway.smsMap.isEmpty())
            assertTrue(database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED).isEmpty())
            assertNull(database.passbookDao().getSmsById("sms:701"))
            assertNull(database.passbookDao().getSmsById("sms:702"))
        }

    @Test
    fun deleteQuarantinedMessages_orphanedRowsCleanUpLocallyWithoutProviderDeleteOrRecycleBinClaim() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val gateway = FakeTelephonyProviderGateway()
                val reconciledUris = mutableListOf<String>()
                seedOrphanedLocalSpamSms(
                    providerId = 801L,
                    sender = "VM-ORPHAN1-P",
                    body = "Orphaned spam 1",
                )
                seedOrphanedLocalSpamSms(
                    providerId = 802L,
                    sender = "VM-ORPHAN2-P",
                    body = "Orphaned spam 2",
                )
                val repository =
                    createRepository(
                        providerGateway = gateway,
                        computeDispatcher = dispatcher,
                        recordedReconciledUris = reconciledUris,
                    )
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)

                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val q = state.quarantinedState as? QuarantinedContentState.Populated
                        q != null && q.messages.size == 2
                    }
                }

                viewModel.selectTab(BlockingTab.QUARANTINED)
                viewModel.requestEmptyQuarantine()
                viewModel.confirmBulkDeleteQuarantined(QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN)

                val finalState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { state ->
                            state.statusBannerMessage != null && state.totalQuarantinedCount == 0
                        }
                    }

                assertEquals(2, reconciledUris.size)
                assertEquals(setOf("content://sms/801", "content://sms/802"), reconciledUris.toSet())
                assertTrue(gateway.deletedSmsIds.isEmpty())
                assertNull(database.passbookDao().getSmsById("sms:801"))
                assertNull(database.passbookDao().getSmsById("sms:802"))
                assertFalse(finalState.statusBannerIsError)
                assertEquals("Removed 2 orphaned quarantined messages.", finalState.statusBannerMessage)
                assertEquals(
                    BlockingTextResource.Plural(
                        resId = R.plurals.blocking_status_bulk_removed_orphaned,
                        quantity = 2,
                    ),
                    finalState.statusBannerRes,
                )
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun confirmBulkDeleteQuarantined_mixedBatchBannerReportsMovedToRecycleBinCountNotAffectedCount() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val gateway = FakeTelephonyProviderGateway()
                seedUnindexedProviderSpamSms(
                    providerGateway = gateway,
                    providerId = 901L,
                    sender = "VM-REAL-P",
                    body = "Real provider spam",
                )
                seedOrphanedLocalSpamSms(
                    providerId = 902L,
                    sender = "VM-ORPHAN-P",
                    body = "Orphaned local spam",
                )
                val repository = createRepository(providerGateway = gateway, computeDispatcher = dispatcher)
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)

                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val q = state.quarantinedState as? QuarantinedContentState.Populated
                        q != null && q.messages.size == 2
                    }
                }

                viewModel.selectTab(BlockingTab.QUARANTINED)
                viewModel.requestEmptyQuarantine()
                viewModel.confirmBulkDeleteQuarantined(QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN)

                val finalState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { state ->
                            state.statusBannerMessage != null && state.totalQuarantinedCount == 0
                        }
                    }

                assertEquals(1, database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED).size)
                assertEquals(listOf(901L), gateway.deletedSmsIds)
                assertFalse(finalState.statusBannerIsError)
                assertEquals("Moved 1 quarantined message to Recycle Bin.", finalState.statusBannerMessage)
                assertEquals(
                    BlockingTextResource.Plural(
                        resId = R.plurals.blocking_status_bulk_moved_to_bin,
                        quantity = 1,
                    ),
                    finalState.statusBannerRes,
                )
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun deleteQuarantinedMessage_reconciliationFailureSurfacesErrorBannerAndKeepsLocalRowIntact() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val gateway =
                    FakeTelephonyProviderGateway(
                        allowDelete = true,
                        failReadWith = SecurityException("Provider read denied"),
                    )
                seedUnindexedProviderSpamSms(
                    providerGateway = gateway,
                    providerId = 951L,
                    sender = "VM-FAIL-P",
                    body = "Cannot reconcile without SMS permission",
                )
                val repository = createRepository(providerGateway = gateway, computeDispatcher = dispatcher)
                viewModel = BlockingViewModel(repository, { _, _ -> Report1909DispatchResult.Queued }, dispatcher)

                val item =
                    withTimeout(5_000L) {
                        (
                            viewModel.uiState
                                .first { it.quarantinedState is QuarantinedContentState.Populated }
                                .quarantinedState as QuarantinedContentState.Populated
                        ).messages.single()
                    }

                viewModel.deleteQuarantinedMessage(item)

                val errorState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { it.statusBannerIsError }
                    }
                assertTrue(errorState.statusBannerIsError)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_error_delete_quarantined),
                    errorState.statusBannerRes,
                )
                assertNotNull(database.passbookDao().getSmsById("sms:951"))
                assertTrue(gateway.smsMap.containsKey(951L))
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }
}
