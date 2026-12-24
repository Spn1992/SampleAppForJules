package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN466SyncWriteBatchingAndTombstoneBenchmarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var rawDao: VaultTrashDao
    private lateinit var spyDao: SyncCountingVaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private val sqlStatementCount = AtomicInteger(0)
    private val tombstoneSqlCount = AtomicInteger(0)
    private val txnDepth = AtomicInteger(0)
    private val topLevelTxns = AtomicInteger(0)
    private var currentClockMillis: Long = 1_766_500_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .setQueryCallback(
                    { sqlQuery, _ ->
                        when {
                            sqlQuery.startsWith("BEGIN") -> {
                                if (txnDepth.getAndIncrement() == 0) {
                                    topLevelTxns.incrementAndGet()
                                }
                            }
                            sqlQuery == "TRANSACTION SUCCESSFUL" -> Unit
                            sqlQuery == "END TRANSACTION" -> txnDepth.decrementAndGet()
                            else -> {
                                sqlStatementCount.incrementAndGet()
                                val trimmed = sqlQuery.trimStart()
                                if (
                                    trimmed.startsWith("SELECT", ignoreCase = true) &&
                                    trimmed.contains("suppression_tombstone", ignoreCase = true)
                                ) {
                                    tombstoneSqlCount.incrementAndGet()
                                }
                            }
                        }
                    },
                    Runnable::run,
                ).build()
        rawDao = database.vaultTrashDao()
        spyDao = SyncCountingVaultTrashDao(rawDao)
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("wave_n466_mms"))
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("wave_n466_vault"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = rawDao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun idleSyncWith200Tombstones_executesZeroSuppressionTombstoneQueries() =
        runTest {
            seedSuppressionTombstones(count = 200, startProviderId = 50_000L)
            repeat(40) { index ->
                seedProviderSms(
                    address = "+1555000100${index % 5}",
                    body = "Existing inbox message $index",
                )
            }
            val reconciler = newReconciler()
            val initialReport = reconciler.reconcileWithProvider()
            assertEquals(40, initialReport.importedProviderMessages)

            resetAllCounters()
            val idleReport = reconciler.reconcileWithProvider()

            assertEquals(0, idleReport.importedProviderMessages)
            assertEquals(0, idleReport.prunedExternallyDeletedProviderMessages)
            assertEquals(0, idleReport.suppressedTombstoneMatches)
            assertEquals(0, spyDao.getAllSuppressionTombstonesCalls.get())
            assertEquals(0, spyDao.findTombstonesByProviderIdsCalls.get())
            assertEquals(
                "Idle/zero-delta sync must execute 0 suppression_tombstone SQL queries",
                0,
                tombstoneSqlCount.get(),
            )
        }

    @Test
    fun import500MessagesWith200Tombstones_batchesRoomWritesAndUsesIndexedTombstoneLookups() =
        runTest {
            seed500MessageAnd200TombstoneFixture()
            val reconciler = newReconciler()
            resetAllCounters()

            val startNanos = System.nanoTime()
            val report = reconciler.reconcileWithProvider()
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

            assertEquals(480, report.importedProviderMessages)
            assertEquals(10, report.autoVaultedIncomingMessages)
            assertEquals(20, report.suppressedTombstoneMatches)
            assertEquals(0, report.prunedExternallyDeletedProviderMessages)

            assertEquals("Must not run full-table getAllSuppressionTombstones()", 0, spyDao.getAllSuppressionTombstonesCalls.get())
            assertTrue(
                "Expected bounded targeted tombstone lookups (<= 4), got ${spyDao.findTombstonesByProviderIdsCalls.get()}",
                spyDao.findTombstonesByProviderIdsCalls.get() in 1..4,
            )
            assertEquals("Must not run per-row insertMessageMeta()", 0, spyDao.insertMessageMetaCalls.get())
            assertEquals("Must not run per-row upsertFtsEntry()", 0, spyDao.upsertFtsEntryCalls.get())
            assertTrue(
                "Expected batched insertMessageMetas calls in 5..6, got ${spyDao.insertMessageMetasCalls.get()}",
                spyDao.insertMessageMetasCalls.get() in 5..6,
            )
            assertTrue(
                "Expected batched upsertFtsEntries calls in 5..6, got ${spyDao.upsertFtsEntriesCalls.get()}",
                spyDao.upsertFtsEntriesCalls.get() in 5..6,
            )
            assertTrue(
                "Expected bounded SELECT suppression_tombstone SQL queries (<= 4), got ${tombstoneSqlCount.get()}",
                tombstoneSqlCount.get() in 1..4,
            )
            assertTrue(
                "Expected bounded top-level transactions (<= 25), got ${topLevelTxns.get()}",
                topLevelTxns.get() <= 25,
            )

            println(
                "WaveN466 benchmark (500 messages + 200 tombstones): " +
                    "elapsedMs=${"%.2f".format(elapsedMs)}, " +
                    "topLevelTxns=${topLevelTxns.get()}, " +
                    "sqlStatements=${sqlStatementCount.get()}, " +
                    "tombstoneSql=${tombstoneSqlCount.get()}, " +
                    "insertBatchCalls=${spyDao.insertMessageMetasCalls.get()}, " +
                    "ftsBatchCalls=${spyDao.upsertFtsEntriesCalls.get()}",
            )
        }

    private suspend fun seed500MessageAnd200TombstoneFixture() {
        val smsIds =
            (1..400).map { index ->
                val address =
                    if (index <= 10) {
                        VAULTED_ADDRESS
                    } else {
                        "+1555111${(index % 10).toString().padStart(4, '0')}"
                    }
                seedProviderSms(
                    address = address,
                    body = "Batch SMS import body $index",
                )
            }
        val mmsIds =
            (1..100).map { index ->
                seedProviderMms(
                    sender = "+1555222${(index % 5).toString().padStart(4, '0')}",
                    body = "Batch MMS import body $index",
                )
            }
        val vaultedThreadId = provider.readSmsEnvelope(smsIds.first())!!.originalThreadId
        rawDao.upsertVaultedThread(
            VaultedThreadEntity(
                threadId = vaultedThreadId,
                normalizedAddressKey = VAULTED_ADDRESS,
                lockedAtMillis = currentClockMillis,
            ),
        )
        // Seed 200 tombstones: 15 matching incoming SMS, 5 matching incoming MMS, 180 unrelated.
        seedMatchingTombstones(MessageProtocol.SMS, smsIds.takeLast(15))
        seedMatchingTombstones(MessageProtocol.MMS, mmsIds.takeLast(5))
        seedSuppressionTombstones(count = 180, startProviderId = 90_000L)
    }

    @Test
    fun reconciliationUpdatesAndDeletionVerification_batchMetaUpdatesAndQueryOnlyMissingIds() =
        runTest {
            val smsIds =
                (1..130).map { index ->
                    seedProviderSms(
                        address = "+1555333000${index % 4}",
                        body = "Reconcile msg $index",
                    )
                }
            val reconciler = newReconciler()
            assertEquals(130, reconciler.reconcileWithProvider().importedProviderMessages)

            // Flip read state on 120 rows, delete 10 rows (4 suppressed, 6 externally deleted).
            val deletedIds = smsIds.take(10)
            val suppressedDeletedIds = deletedIds.take(4)
            seedMatchingTombstones(MessageProtocol.SMS, suppressedDeletedIds)
            for (pid in deletedIds) {
                provider.deleteSms(pid)
            }
            for (pid in smsIds.drop(10)) {
                provider.setSmsRead(pid, read = false)
            }

            currentClockMillis += TelephonySyncReconciler.DELETION_VERIFY_MIN_INTERVAL_MS + 1_000L
            resetAllCounters()
            val report = reconciler.reconcileWithProvider()

            assertEquals(6, report.prunedExternallyDeletedProviderMessages)
            assertEquals(4, report.suppressedTombstoneMatches)
            assertEquals(0, spyDao.getAllSuppressionTombstonesCalls.get())
            assertEquals("Must not run per-row updateMessageMeta()", 0, spyDao.updateMessageMetaCalls.get())
            assertEquals("Expected 2 batched updateMessageMetas chunks for 120 rows", 2, spyDao.updateMessageMetasCalls.get())
            assertEquals(
                "Expected 1 targeted tombstone lookup for the 10 missing provider IDs",
                1,
                spyDao.findTombstonesByProviderIdsCalls.get(),
            )
        }

    @Test
    fun refreshContactDisplayTitles_batchesByTitleAndNeverIndexesHiddenRowsInFts() =
        runTest {
            val addresses = listOf("+15554440001", "+15554440002", "+15554440003", "+15554440004")
            repeat(120) { index ->
                seedProviderSms(
                    address = addresses[index % 4],
                    body = "Contact refresh body $index",
                )
            }
            val hiddenId =
                rawDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 99L,
                        address = addresses[0],
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 777_001L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = currentClockMillis,
                        isRead = true,
                        displayTitle = "Vault Secret",
                        previewSummary = "hidden",
                        attachmentCount = 0,
                        mmsPhotoCount = 0,
                        createdAtMillis = currentClockMillis,
                        updatedAtMillis = currentClockMillis,
                        normalizedAddress = addresses[0],
                    ),
                )

            var permissionGranted = false
            val resolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = permissionGranted

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (!permissionGranted) {
                            null
                        } else {
                            ContactSummary(displayName = "Contact ${address.takeLast(4)}", phoneNumber = address)
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }
            val reconciler = newReconciler(contactsResolver = resolver)
            assertEquals(120, reconciler.reconcileWithProvider().importedProviderMessages)

            // Flip permission on and race-hide 1 provider-backed row right before flushDisplayTitleUpdates.
            val allProviderBacked = rawDao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            val racedMeta = allProviderBacked.first()
            spyDao.onBeforeGetProviderBackedIds = {
                rawDao.updateMessageMeta(racedMeta.copy(storageState = MessageStorageState.VAULT_OWNED))
                rawDao.deleteFtsEntry(racedMeta.messageMetaId)
            }

            permissionGranted = true
            resetAllCounters()
            val updatedCount = reconciler.refreshContactDisplayTitlesIfNeeded(force = true)

            assertEquals(119, updatedCount)
            assertEquals(0, spyDao.updateProviderBackedDisplayTitleCalls.get())
            assertEquals(0, spyDao.updateFtsDisplayTitleCalls.get())
            assertTrue(
                "Expected grouped batch display-title updates (<= 8), got ${spyDao.updateProviderBackedDisplayTitlesCalls.get()}",
                spyDao.updateProviderBackedDisplayTitlesCalls.get() in 4..8,
            )
            assertEquals(
                spyDao.updateProviderBackedDisplayTitlesCalls.get(),
                spyDao.updateFtsDisplayTitlesCalls.get(),
            )
            assertEquals("Vault Secret", rawDao.getMessageMetaById(hiddenId)?.displayTitle)
            assertEquals(racedMeta.displayTitle, rawDao.getMessageMetaById(racedMeta.messageMetaId)?.displayTitle)
            assertFalse(rawDao.searchProviderBackedMessages("Contact").any { it.messageMetaId == hiddenId })
            assertFalse(rawDao.searchProviderBackedMessages("Contact").any { it.messageMetaId == racedMeta.messageMetaId })
        }

    @Test
    fun explainQueryPlanOnFindTombstonesByProviderIds_usesCompositeIndex() =
        runTest {
            seedSuppressionTombstones(count = 200, startProviderId = 1_000L)
            val sqliteDb = database.openHelper.readableDatabase
            val plan =
                buildString {
                    sqliteDb
                        .query(
                            SimpleSQLiteQuery(
                                "EXPLAIN QUERY PLAN SELECT * FROM suppression_tombstone " +
                                    "WHERE protocol = 'SMS' AND suppressed_provider_id IN (1001, 1002, 1003)",
                            ),
                        ).use { cursor ->
                            val col = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
                            while (cursor.moveToNext()) {
                                appendLine(cursor.getString(col).orEmpty())
                            }
                        }
                }
            assertTrue(
                "Expected indexed search on suppression_tombstone, got: $plan",
                plan.contains("SEARCH suppression_tombstone USING INDEX") ||
                    plan.contains("SEARCH TABLE suppression_tombstone USING INDEX"),
            )
            assertTrue(
                "Expected composite index, got: $plan",
                plan.contains("index_suppression_tombstone_protocol_suppressed_provider_id"),
            )
            assertFalse(
                "Must not full-scan suppression_tombstone, got: $plan",
                plan.contains("SCAN suppression_tombstone") ||
                    plan.contains("SCAN TABLE suppression_tombstone"),
            )
        }

    private fun newReconciler(contactsResolver: ContactsResolver = EmptyContactsResolver): TelephonySyncReconciler =
        TelephonySyncReconciler(
            dao = spyDao,
            providerGateway = provider,
            stateMachine = stateMachine,
            clockMillis = { currentClockMillis },
            contactsResolver = contactsResolver,
            runInTransaction = { block -> database.withTransaction { block() } },
        )

    private fun resetAllCounters() {
        spyDao.reset()
        sqlStatementCount.set(0)
        tombstoneSqlCount.set(0)
        txnDepth.set(0)
        topLevelTxns.set(0)
    }

    private fun seedProviderSms(
        address: String,
        body: String,
    ): Long =
        provider.seedSms(
            address = address,
            body = body,
            dateMillis = currentClockMillis,
            read = true,
            subId = 1,
        )

    private fun seedProviderMms(
        sender: String,
        body: String,
    ): Long =
        provider.seedGroupMms(
            subject = null,
            addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "text/plain",
                        fileName = "body.txt",
                        textContent = body,
                    ),
                ),
            dateSeconds = currentClockMillis / 1_000L,
            read = true,
        )

    private suspend fun seedMatchingTombstones(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ) {
        val metas =
            providerIds.map { pid ->
                MessageMetaEntity(
                    threadId = 800L,
                    address = "+15559990000",
                    protocol = protocol,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = currentClockMillis,
                    isRead = true,
                    displayTitle = "Suppressed",
                    previewSummary = "suppressed $pid",
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    createdAtMillis = currentClockMillis,
                    updatedAtMillis = currentClockMillis,
                    normalizedAddress = "+15559990000",
                )
            }
        val metaIds = rawDao.insertMessageMetas(metas)
        val tombstones =
            metaIds.mapIndexed { idx, metaId ->
                val pid = providerIds[idx]
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = protocol,
                    suppressedProviderId = pid,
                    suppressedProviderUri = "content://${protocol.name.lowercase()}/$pid",
                    envelopeFingerprint = "fp-${protocol.name}-$pid",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = currentClockMillis,
                )
            }
        rawDao.upsertSuppressionTombstones(tombstones)
    }

    private suspend fun seedSuppressionTombstones(
        count: Int,
        startProviderId: Long,
    ) {
        val smsIds = (0 until count step 2).map { startProviderId + it }
        val mmsIds = (1 until count step 2).map { startProviderId + it }
        seedMatchingTombstones(MessageProtocol.SMS, smsIds)
        seedMatchingTombstones(MessageProtocol.MMS, mmsIds)
    }

    @Suppress("TooManyFunctions")
    private class SyncCountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val insertMessageMetaCalls = AtomicInteger(0)
        val insertMessageMetasCalls = AtomicInteger(0)
        val updateMessageMetaCalls = AtomicInteger(0)
        val updateMessageMetasCalls = AtomicInteger(0)
        val upsertFtsEntryCalls = AtomicInteger(0)
        val upsertFtsEntriesCalls = AtomicInteger(0)
        val updateProviderBackedDisplayTitleCalls = AtomicInteger(0)
        val updateProviderBackedDisplayTitlesCalls = AtomicInteger(0)
        val updateFtsDisplayTitleCalls = AtomicInteger(0)
        val updateFtsDisplayTitlesCalls = AtomicInteger(0)
        val getAllSuppressionTombstonesCalls = AtomicInteger(0)
        val findTombstonesByProviderIdsCalls = AtomicInteger(0)
        var onBeforeGetProviderBackedIds: (suspend () -> Unit)? = null

        fun reset() {
            insertMessageMetaCalls.set(0)
            insertMessageMetasCalls.set(0)
            updateMessageMetaCalls.set(0)
            updateMessageMetasCalls.set(0)
            upsertFtsEntryCalls.set(0)
            upsertFtsEntriesCalls.set(0)
            updateProviderBackedDisplayTitleCalls.set(0)
            updateProviderBackedDisplayTitlesCalls.set(0)
            updateFtsDisplayTitleCalls.set(0)
            updateFtsDisplayTitlesCalls.set(0)
            getAllSuppressionTombstonesCalls.set(0)
            findTombstonesByProviderIdsCalls.set(0)
        }

        override suspend fun insertMessageMeta(entity: MessageMetaEntity): Long {
            insertMessageMetaCalls.incrementAndGet()
            return delegate.insertMessageMeta(entity)
        }

        override suspend fun insertMessageMetas(entities: List<MessageMetaEntity>): List<Long> {
            insertMessageMetasCalls.incrementAndGet()
            return delegate.insertMessageMetas(entities)
        }

        override suspend fun updateMessageMeta(entity: MessageMetaEntity) {
            updateMessageMetaCalls.incrementAndGet()
            delegate.updateMessageMeta(entity)
        }

        override suspend fun updateMessageMetas(entities: List<MessageMetaEntity>) {
            updateMessageMetasCalls.incrementAndGet()
            delegate.updateMessageMetas(entities)
        }

        override suspend fun upsertFtsEntry(entry: MessageSearchFtsEntity) {
            upsertFtsEntryCalls.incrementAndGet()
            delegate.upsertFtsEntry(entry)
        }

        override suspend fun upsertFtsEntries(entries: List<MessageSearchFtsEntity>) {
            upsertFtsEntriesCalls.incrementAndGet()
            delegate.upsertFtsEntries(entries)
        }

        override suspend fun getProviderBackedIdsByIds(messageMetaIds: List<Long>): List<Long> {
            val hook = onBeforeGetProviderBackedIds
            if (hook != null) {
                onBeforeGetProviderBackedIds = null
                hook()
            }
            return delegate.getProviderBackedIdsByIds(messageMetaIds)
        }

        override suspend fun updateProviderBackedDisplayTitle(
            messageMetaId: Long,
            displayTitle: String,
            updatedAtMillis: Long,
        ): Int {
            updateProviderBackedDisplayTitleCalls.incrementAndGet()
            return delegate.updateProviderBackedDisplayTitle(messageMetaId, displayTitle, updatedAtMillis)
        }

        override suspend fun updateProviderBackedDisplayTitles(
            messageMetaIds: List<Long>,
            displayTitle: String,
            updatedAtMillis: Long,
        ): Int {
            updateProviderBackedDisplayTitlesCalls.incrementAndGet()
            return delegate.updateProviderBackedDisplayTitles(messageMetaIds, displayTitle, updatedAtMillis)
        }

        override suspend fun updateFtsDisplayTitle(
            messageMetaId: Long,
            displayTitle: String,
        ) {
            updateFtsDisplayTitleCalls.incrementAndGet()
            delegate.updateFtsDisplayTitle(messageMetaId, displayTitle)
        }

        override suspend fun updateFtsDisplayTitles(
            messageMetaIds: List<Long>,
            displayTitle: String,
        ) {
            updateFtsDisplayTitlesCalls.incrementAndGet()
            delegate.updateFtsDisplayTitles(messageMetaIds, displayTitle)
        }

        override suspend fun getAllSuppressionTombstones(): List<SuppressionTombstoneEntity> {
            getAllSuppressionTombstonesCalls.incrementAndGet()
            return delegate.getAllSuppressionTombstones()
        }

        override suspend fun findTombstonesByProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<SuppressionTombstoneEntity> {
            findTombstonesByProviderIdsCalls.incrementAndGet()
            return delegate.findTombstonesByProviderIds(protocol, providerIds)
        }
    }

    private companion object {
        const val VAULTED_ADDRESS = "+15551119999"
    }
}
