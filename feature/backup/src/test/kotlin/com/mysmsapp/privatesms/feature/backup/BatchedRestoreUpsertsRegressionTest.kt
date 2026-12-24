package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.database.Cursor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class BatchedRestoreUpsertsRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var counter: CountingTransactionTracker

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        counter = CountingTransactionTracker()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .openHelperFactory(CountingOpenHelperFactory(FrameworkSQLiteOpenHelperFactory(), counter))
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun restoreAppSettings_batchesInChunks_preservesCreatedAtWithoutPerKeyQueries_andIsolatesExternalContributors() =
        runBlocking {
            val metadataDao = database.appMetadataDao()
            val existingKey1 = "${BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX}1"
            val existingKey2 = "${BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX}2"
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = existingKey1,
                    metadataValue = "old-sig-1",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = existingKey2,
                    metadataValue = "old-sig-2",
                    createdAtEpochMillis = 2_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
            )

            var externalCalled = false
            var inTransactionDuringExternal = true
            val failingContributor =
                object : BackupExternalPreferencesContributor {
                    override val managedKeys: Set<String> = setOf("theme_preference")

                    override suspend fun exportPreferences(): Map<String, String> = emptyMap()

                    override suspend fun restorePreferences(entries: Map<String, String>): Int {
                        externalCalled = true
                        inTransactionDuringExternal = database.inTransaction()
                        throw IllegalStateException("Simulated external prefs failure")
                    }
                }

            val store = buildStore(externalPreferencesContributors = setOf(failingContributor))
            val settings =
                buildMap {
                    for (i in 1..260) {
                        put("${BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX}$i", "sig-$i")
                    }
                    put("theme_preference", "DARK")
                    put("disallowed_secret_key", "must-be-ignored")
                }

            counter.reset()
            val restoredCount = store.restoreAppSettings(settings)

            assertEquals(260, restoredCount)
            assertTrue("External contributor must be invoked", externalCalled)
            assertFalse("External contributor must run outside any Room transaction", inTransactionDuringExternal)
            val txCount = counter.outerTransactions.get()
            assertTrue(
                "260 metadata rows must commit in 2 chunked transactions (<= 4 incl. Room invalidation sync), got $txCount",
                txCount in 2..4,
            )
            assertEquals(
                "restoreAppSettings must use batch getByKeys instead of per-key getByKey queries",
                0,
                counter.singleKeyMetadataQueries.get(),
            )

            val restored1 = metadataDao.getByKey(existingKey1)
            val restored2 = metadataDao.getByKey(existingKey2)
            val restored260 = metadataDao.getByKey("${BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX}260")
            assertNotNull(restored1)
            assertNotNull(restored2)
            assertNotNull(restored260)
            assertEquals("sig-1", restored1!!.metadataValue)
            assertEquals(1_000L, restored1.createdAtEpochMillis)
            assertEquals("sig-2", restored2!!.metadataValue)
            assertEquals(2_000L, restored2.createdAtEpochMillis)
            assertEquals("sig-260", restored260!!.metadataValue)
        }

    @Test
    fun restoreThreadCustomizationsBatch_batchesInChunks_andReturnsExactRecordCount() =
        runBlocking {
            val store = buildStore()
            val customizations =
                buildList {
                    for (i in 1..150) {
                        add(
                            ThreadCustomizationBackupRecord(
                                threadKey = "thread:$i",
                                customGroupName = "Group $i",
                                chatThemeColor = "#112233",
                                updatedAtEpochMillis = 1_767_000_000_000L + i,
                                normalizedAddressKey = "+91987777${i.toString().padStart(4, '0')}",
                            ),
                        )
                    }
                    for (i in 151..180) {
                        add(
                            ThreadCustomizationBackupRecord(
                                threadKey = "thread:$i",
                                customGroupName = "Only Name $i",
                                chatThemeColor = null,
                                updatedAtEpochMillis = 1_767_000_000_000L + i,
                                normalizedAddressKey = "+91987777${i.toString().padStart(4, '0')}",
                            ),
                        )
                    }
                    for (i in 181..200) {
                        add(
                            ThreadCustomizationBackupRecord(
                                threadKey = "thread:$i",
                                customGroupName = "   ",
                                chatThemeColor = "",
                                updatedAtEpochMillis = 1_767_000_000_000L + i,
                                normalizedAddressKey = "+91987777${i.toString().padStart(4, '0')}",
                            ),
                        )
                    }
                }

            counter.reset()
            val restoredRecords =
                store.restoreThreadCustomizationsBatch(customizations) { addressKey ->
                    addressKey.takeLast(4).toLongOrNull()
                }

            assertEquals(180, restoredRecords)
            val txCount = counter.outerTransactions.get()
            assertTrue(
                "330 metadata rows (150*2 + 30) must commit in 2 chunked transactions (<= 4 incl. Room invalidation sync), got $txCount",
                txCount in 2..4,
            )
            val dao = database.appMetadataDao()
            assertEquals("Group 1", dao.getByKey("${BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX}thread:1")?.metadataValue)
            assertEquals("#112233", dao.getByKey("${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}thread:150")?.metadataValue)
            assertEquals("Only Name 180", dao.getByKey("${BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX}thread:180")?.metadataValue)
        }

    @Test
    fun restorePassbookTransactionOverridesBatch_batchesInChunks_andPreservesConflictChecks() =
        runBlocking {
            val dao = database.passbookDao()
            dao.upsertUserOverride(
                UserTransactionOverrideEntity(
                    transactionId = "txn_1",
                    overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                    overriddenMerchantName = "KeepNewer",
                    updatedAtEpochMillis = 5_000L,
                ),
            )
            dao.upsertUserOverride(
                UserTransactionOverrideEntity(
                    transactionId = "txn_2",
                    overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                    overriddenMerchantName = "ReplaceOlder",
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            val overrides =
                (1..200).map { i ->
                    PassbookTransactionOverrideBackupRecord(
                        transactionId = "txn_$i",
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER.name,
                        overriddenMerchantName = "Merchant $i",
                        updatedAtEpochMillis = if (i == 1) 4_000L else 3_000L,
                    )
                }

            val store = buildStore()
            counter.reset()
            val restored = store.restorePassbookTransactionOverridesBatch(overrides) { null }

            assertEquals(199, restored)
            val txCount = counter.outerTransactions.get()
            assertTrue(
                "199 overrides must commit in 1 batched Room transaction (<= 2 incl. Room invalidation sync), got $txCount",
                txCount in 1..2,
            )
            val snapshot = dao.getOverridesSnapshot().associateBy { it.transactionId }
            assertEquals(200, snapshot.size)
            assertEquals("KeepNewer", snapshot["txn_1"]?.overriddenMerchantName)
            assertEquals("Merchant 2", snapshot["txn_2"]?.overriddenMerchantName)
            assertEquals("Merchant 200", snapshot["txn_200"]?.overriddenMerchantName)
        }

    @Test
    @Suppress("LongMethod")
    fun restoreTrustedSendersBatch_batchesInChunks_andPreservesNormalizationDuplicateResolutionAndReuse() =
        runBlocking {
            val dao = database.trustedSenderDao()
            dao.upsert(
                TrustedSenderEntity(
                    trustedId = "existing-id-1",
                    displayAddress = "+919800000001",
                    normalizedAddress = "+919800000001",
                    note = "old",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            dao.upsert(
                TrustedSenderEntity(
                    trustedId = "existing-newer",
                    displayAddress = "+919800000003",
                    normalizedAddress = "+919800000003",
                    note = "keep-me",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 9_000L,
                ),
            )

            val senders =
                buildList {
                    add(
                        TrustedSenderBackupRecord(
                            trustedId = "incoming-should-reuse-existing",
                            displayAddress = "+91 98000-00001",
                            normalizedAddress = "+91 98000-00001",
                            note = "updated-existing",
                            createdAtEpochMillis = 5_000L,
                            updatedAtEpochMillis = 3_000L,
                        ),
                    )
                    add(
                        TrustedSenderBackupRecord(
                            trustedId = "dup-first-id",
                            displayAddress = "+919800000002",
                            normalizedAddress = "+919800000002",
                            note = "first-dup",
                            createdAtEpochMillis = 1_100L,
                            updatedAtEpochMillis = 2_000L,
                        ),
                    )
                    add(
                        TrustedSenderBackupRecord(
                            trustedId = "dup-second-id",
                            displayAddress = "+91 98000 00002",
                            normalizedAddress = "+91 98000 00002",
                            note = "winning-dup",
                            createdAtEpochMillis = 1_500L,
                            updatedAtEpochMillis = 4_000L,
                        ),
                    )
                    add(
                        TrustedSenderBackupRecord(
                            trustedId = "dup-stale-id",
                            displayAddress = "+919800000002",
                            normalizedAddress = "+919800000002",
                            note = "stale-dup",
                            createdAtEpochMillis = 1_600L,
                            updatedAtEpochMillis = 3_000L,
                        ),
                    )
                    add(
                        TrustedSenderBackupRecord(
                            trustedId = "stale-vs-db",
                            displayAddress = "+919800000003",
                            normalizedAddress = "+919800000003",
                            note = "must-skip",
                            createdAtEpochMillis = 1_000L,
                            updatedAtEpochMillis = 5_000L,
                        ),
                    )
                    for (i in 4..200) {
                        val addr = "+91980000${i.toString().padStart(4, '0')}"
                        add(
                            TrustedSenderBackupRecord(
                                trustedId = "ts-$i",
                                displayAddress = addr,
                                normalizedAddress = addr,
                                note = "note-$i",
                                createdAtEpochMillis = 1_000L + i,
                                updatedAtEpochMillis = 2_000L + i,
                            ),
                        )
                    }
                }

            val store = buildStore()
            counter.reset()
            val restored = store.restoreTrustedSendersBatch(senders)

            // 1 existing update + 2 accepted in-batch dups + 197 unique = 200 (2 stale skipped)
            assertEquals(200, restored)
            val txCount = counter.outerTransactions.get()
            assertTrue(
                "Trusted senders batch must commit in 1 batched Room transaction (<= 2 incl. Room invalidation sync), got $txCount",
                txCount in 1..2,
            )
            val byNormalized = dao.getAll().associateBy { it.normalizedAddress }
            assertEquals(200, byNormalized.size)
            val updatedExisting = byNormalized.getValue("+919800000001")
            assertEquals("existing-id-1", updatedExisting.trustedId)
            assertEquals(1_000L, updatedExisting.createdAtEpochMillis)
            assertEquals("updated-existing", updatedExisting.note)

            val mergedDup = byNormalized.getValue("+919800000002")
            assertEquals("dup-first-id", mergedDup.trustedId)
            assertEquals(1_100L, mergedDup.createdAtEpochMillis)
            assertEquals(4_000L, mergedDup.updatedAtEpochMillis)
            assertEquals("winning-dup", mergedDup.note)

            val keptNewer = byNormalized.getValue("+919800000003")
            assertEquals("keep-me", keptNewer.note)
        }

    @Test
    @Suppress("LongMethod")
    fun restorePassbookMonthlyBudgetsBatch_batchesInChunks_andPreservesFilteringAndConflicts() =
        runBlocking {
            val dao = database.passbookMonthlyBudgetDao()
            dao.upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = "OVERALL",
                    yearMonth = "2026-01",
                    limitPaise = 500_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = 5_000L,
                ),
            )

            val budgets =
                buildList {
                    add(
                        PassbookMonthlyBudgetBackupRecord(
                            scopeKey = "OVERALL",
                            yearMonth = "2026-01",
                            limitPaise = 100_000L,
                            updatedAtEpochMillis = 4_000L,
                        ),
                    )
                    add(
                        PassbookMonthlyBudgetBackupRecord(
                            scopeKey = "   ",
                            yearMonth = "2026-02",
                            limitPaise = 100_000L,
                            updatedAtEpochMillis = 4_000L,
                        ),
                    )
                    add(
                        PassbookMonthlyBudgetBackupRecord(
                            scopeKey = "CATEGORY:Food",
                            yearMonth = "2026-02",
                            limitPaise = 0L,
                            updatedAtEpochMillis = 4_000L,
                        ),
                    )
                    for (i in 1..199) {
                        add(
                            PassbookMonthlyBudgetBackupRecord(
                                scopeKey = "CATEGORY:Cat$i",
                                yearMonth = "2026-03",
                                limitPaise = 10_000L * i,
                                updatedAtEpochMillis = 6_000L + i,
                            ),
                        )
                    }
                }

            val store = buildStore()
            counter.reset()
            val restored = store.restorePassbookMonthlyBudgetsBatch(budgets)

            assertEquals(199, restored)
            val txCount = counter.outerTransactions.get()
            assertTrue(
                "199 monthly budgets must commit in 1 batched Room transaction (<= 2 incl. Room invalidation sync), got $txCount",
                txCount in 1..2,
            )
            val snapshot = dao.getAllSnapshot().associateBy { it.scopeKey to it.yearMonth }
            assertEquals(200, snapshot.size)
            assertEquals(500_000L, snapshot["OVERALL" to "2026-01"]?.limitPaise)
            assertEquals(1_990_000L, snapshot["CATEGORY:Cat199" to "2026-03"]?.limitPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun restorePassbookRecurringCommitmentsBatch_batchesInChunks_andPreservesFilteringDuplicatesAndConflicts() =
        runBlocking {
            val dao = database.passbookRecurringCommitmentDao()
            dao.upsert(
                PassbookRecurringCommitmentEntity(
                    merchantKey = "merchant-existing-newer",
                    lifecycleState = "PAUSED",
                    remainingInstallments = 12,
                    cadenceOverride = "MONTHLY",
                    commitmentKindOverride = "EMI",
                    updatedAtEpochMillis = 9_000L,
                ),
            )
            dao.upsert(
                PassbookRecurringCommitmentEntity(
                    merchantKey = "merchant-existing-older",
                    lifecycleState = "ACTIVE",
                    remainingInstallments = 6,
                    cadenceOverride = "MONTHLY",
                    commitmentKindOverride = "SUBSCRIPTION",
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            val commitments =
                buildList {
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-existing-newer",
                            lifecycleState = "CANCELLED",
                            remainingInstallments = 1,
                            updatedAtEpochMillis = 5_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "  merchant-existing-older  ",
                            lifecycleState = "  PAUSED  ",
                            remainingInstallments = -2,
                            cadenceOverride = "  ANNUAL  ",
                            commitmentKindOverride = "   ",
                            updatedAtEpochMillis = 3_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-dup",
                            lifecycleState = "ACTIVE",
                            remainingInstallments = 5,
                            updatedAtEpochMillis = 2_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-dup",
                            lifecycleState = "PAUSED",
                            remainingInstallments = 4,
                            updatedAtEpochMillis = 4_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-dup",
                            lifecycleState = "CANCELLED",
                            remainingInstallments = 0,
                            cadenceOverride = "QUARTERLY",
                            commitmentKindOverride = "SUBSCRIPTION",
                            updatedAtEpochMillis = 4_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-dup",
                            lifecycleState = "ACTIVE",
                            remainingInstallments = 99,
                            updatedAtEpochMillis = 3_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "   ",
                            lifecycleState = "ACTIVE",
                            updatedAtEpochMillis = 6_000L,
                        ),
                    )
                    add(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-blank-state",
                            lifecycleState = "   ",
                            updatedAtEpochMillis = 6_000L,
                        ),
                    )
                    for (i in 1..197) {
                        add(
                            PassbookRecurringCommitmentBackupRecord(
                                merchantKey = "merchant-$i",
                                lifecycleState = "ACTIVE",
                                remainingInstallments = i,
                                cadenceOverride = "MONTHLY",
                                commitmentKindOverride = "EMI",
                                updatedAtEpochMillis = 6_000L + i,
                            ),
                        )
                    }
                }

            val store = buildStore()
            counter.reset()
            val restored = store.restorePassbookRecurringCommitmentsBatch(commitments)

            // 1 existing update + 3 accepted in-batch dups + 197 unique = 201 (1 stale vs DB, 1 stale dup, 2 invalid skipped)
            assertEquals(201, restored)
            val txCount = counter.outerTransactions.get()
            assertTrue(
                "Recurring commitments batch must commit in 1 batched Room transaction (<= 2 incl. Room invalidation sync), got $txCount",
                txCount in 1..2,
            )
            val snapshot = dao.getAllSnapshot().associateBy { it.merchantKey }
            assertEquals(200, snapshot.size)

            val keptNewer = snapshot.getValue("merchant-existing-newer")
            assertEquals("PAUSED", keptNewer.lifecycleState)
            assertEquals(12, keptNewer.remainingInstallments)
            assertEquals(9_000L, keptNewer.updatedAtEpochMillis)

            val updatedOlder = snapshot.getValue("merchant-existing-older")
            assertEquals("PAUSED", updatedOlder.lifecycleState)
            assertNull(updatedOlder.remainingInstallments)
            assertEquals("ANNUAL", updatedOlder.cadenceOverride)
            assertNull(updatedOlder.commitmentKindOverride)
            assertEquals(3_000L, updatedOlder.updatedAtEpochMillis)

            val mergedDup = snapshot.getValue("merchant-dup")
            assertEquals("CANCELLED", mergedDup.lifecycleState)
            assertEquals(0, mergedDup.remainingInstallments)
            assertEquals("QUARTERLY", mergedDup.cadenceOverride)
            assertEquals("SUBSCRIPTION", mergedDup.commitmentKindOverride)
            assertEquals(4_000L, mergedDup.updatedAtEpochMillis)

            assertEquals(197, snapshot.getValue("merchant-197").remainingInstallments)

            counter.reset()
            val skippedCount =
                store.restorePassbookRecurringCommitmentsBatch(
                    listOf(
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "   ",
                            lifecycleState = "ACTIVE",
                            updatedAtEpochMillis = 10_000L,
                        ),
                        PassbookRecurringCommitmentBackupRecord(
                            merchantKey = "merchant-existing-newer",
                            lifecycleState = "ACTIVE",
                            updatedAtEpochMillis = 8_000L,
                        ),
                    ),
                )
            assertEquals(0, skippedCount)
            assertEquals(
                "All-filtered/all-stale recurring commitments batch must skip dao.upsertAll",
                0,
                counter.outerTransactions.get(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun restorePendingScheduledSmsBatch_batchesInChunks_andReconcilesOutsideTransaction() =
        runBlocking {
            val nowMs = 1_770_000_000_000L
            var coordinatorQueried = false
            var inTransactionDuringReconcile = true
            var persistedCountBeforeReconcile = 0
            val scheduleProvider =
                Provider<DirectBootScheduleCoordinator> {
                    coordinatorQueried = true
                    inTransactionDuringReconcile = database.inTransaction()
                    persistedCountBeforeReconcile =
                        runBlocking {
                            database.scheduledMessageLedgerDao().getAllWithParts().size
                        }
                    throw UnsupportedOperationException("Sentinel stop before AlarmManager scheduling")
                }
            val store = buildStore(scheduleCoordinatorProvider = scheduleProvider, clockMillis = { nowMs })

            val records =
                (1..200).map { i ->
                    PendingScheduledSmsBackupRecord(
                        scheduleUuid = UUID.nameUUIDFromBytes("sched-$i".toByteArray()).toString(),
                        conversationId = i.toLong(),
                        recipientAddress = "+91984444${i.toString().padStart(4, '0')}",
                        recipientDisplayName = "Recipient $i",
                        bodyText = "Scheduled message #$i",
                        scheduledForEpochMillis = if (i <= 190) nowMs + i * 60_000L else nowMs - i * 60_000L,
                        createdAtEpochMillis = nowMs - 10_000L,
                        updatedAtEpochMillis = nowMs - 5_000L,
                    )
                }

            counter.reset()
            runCatching {
                store.restorePendingScheduledSmsBatch(
                    records = records,
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            }

            assertTrue("Schedule coordinator must be invoked for armed scheduled messages", coordinatorQueried)
            assertFalse("reconcileAll must run outside any active Room transaction", inTransactionDuringReconcile)
            assertEquals(200, persistedCountBeforeReconcile)
            val firstTxCount = counter.outerTransactions.get()
            assertTrue(
                "200 scheduled messages must commit in 1 chunked Room transaction (<= 2 incl. Room invalidation sync), got $firstTxCount",
                firstTxCount in 1..2,
            )

            // Verify exact counts and warnings when coordinator is absent
            val storeWithoutCoordinator = buildStore(scheduleCoordinatorProvider = null, clockMillis = { nowMs })
            counter.reset()
            val result =
                storeWithoutCoordinator.restorePendingScheduledSmsBatch(
                    records = records,
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            assertEquals(200, result.restoredCount)
            assertEquals(10, result.warnings.size)
            val secondTxCount = counter.outerTransactions.get()
            assertTrue(
                "200 scheduled messages re-upsert must commit in 1 chunked Room transaction (<= 2 incl. sync), got $secondTxCount",
                secondTxCount in 1..2,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun restorePendingScheduledSmsBatch_deletesAllStagedTinkAttachmentsWhenChunkTransactionFails() =
        runBlocking {
            val cryptoRoot = tempFolder.newFolder("scheduled_tink_rollback")
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val originBackupId = UUID.randomUUID()
            val plaintext1 = ByteArray(2048) { 0x31 }
            val plaintext2 = ByteArray(2048) { 0x42 }
            val sha1 = PartPayloadHasher.hashStream(ByteArrayInputStream(plaintext1)).sha256Hex
            val sha2 = PartPayloadHasher.hashStream(ByteArrayInputStream(plaintext2)).sha256Hex
            val encryptedBlobs = LinkedHashMap<String, ByteArray>()
            val blobTable = LinkedHashMap<String, SidecarBlobReference>()
            for ((sha, plain) in listOf(sha1 to plaintext1, sha2 to plaintext2)) {
                val encOut = ByteArrayOutputStream()
                val encrypted =
                    SidecarBlobCipher.encryptBlob(
                        plaintextInput = ByteArrayInputStream(plain),
                        ciphertextOutput = encOut,
                        expectedSha256Hex = sha,
                        backupId = originBackupId,
                    )
                encryptedBlobs[sha] = encOut.toByteArray()
                blobTable[sha] =
                    SidecarBlobReference(
                        sha256Hex = sha,
                        keyBase64 = encrypted.keyBase64,
                        originBackupId = originBackupId.toString(),
                        plaintextSizeBytes = encrypted.plaintextSizeBytes,
                        encryptedSizeBytes = encrypted.encryptedSizeBytes,
                        contentType = "image/jpeg",
                    )
            }
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

                    override fun openBlobInputStream(sha256Hex: String): InputStream =
                        ByteArrayInputStream(encryptedBlobs.getValue(sha256Hex))
                }
            val nowMs = 1_770_000_000_000L
            val records =
                listOf(sha1, sha2).mapIndexed { idx, sha ->
                    PendingScheduledSmsBackupRecord(
                        scheduleUuid = UUID.randomUUID().toString(),
                        conversationId = (idx + 1).toLong(),
                        recipientAddress = "+91985555000${idx + 1}",
                        recipientDisplayName = "MMS Recipient ${idx + 1}",
                        bodyText = "MMS #$idx",
                        scheduledForEpochMillis = nowMs + 60_000L,
                        createdAtEpochMillis = nowMs - 1_000L,
                        updatedAtEpochMillis = nowMs - 1_000L,
                        isMms = true,
                        attachmentCount = 1,
                        attachments =
                            listOf(
                                PendingScheduledMmsAttachmentBackupRecord(
                                    sortOrder = 0,
                                    contentType = "image/jpeg",
                                    displayName = "img-$idx.jpg",
                                    blobSha256 = sha,
                                    plaintextByteSize = 2048L,
                                ),
                            ),
                    )
                }

            val store = buildStore(attachmentCrypto = attachmentCrypto, clockMillis = { nowMs })
            // Close the database before restore so staging writes both Tink files and then the chunk transaction fails.
            database.close()

            val failed =
                runCatching {
                    store.restorePendingScheduledSmsBatch(
                        records = records,
                        resolveThreadIdByNormalizedAddress = { null },
                        blobTable = blobTable,
                        blobSource = blobSource,
                    )
                }.isFailure
            assertTrue("Expected scheduled MMS chunk transaction to fail on closed DB", failed)

            val attachmentDir = File(cryptoRoot, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME)
            val remainingFiles =
                if (attachmentDir.exists()) {
                    attachmentDir.walkTopDown().filter { it.isFile }.toList()
                } else {
                    emptyList()
                }
            assertEquals(
                "All staged Tink attachment files for the failed chunk must be deleted",
                emptyList<File>(),
                remainingFiles,
            )
        }

    private fun buildStore(
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>? = null,
        attachmentCrypto: TinkStreamingAttachmentCrypto? = null,
        externalPreferencesContributors: Set<BackupExternalPreferencesContributor> = emptySet(),
        clockMillis: () -> Long = System::currentTimeMillis,
    ): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = scheduleCoordinatorProvider,
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = null,
            attachmentCrypto = attachmentCrypto,
            externalPreferencesContributors = externalPreferencesContributors,
            clockMillis = clockMillis,
        )

    private class CountingTransactionTracker {
        val outerTransactions = AtomicInteger(0)
        val singleKeyMetadataQueries = AtomicInteger(0)

        fun reset() {
            outerTransactions.set(0)
            singleKeyMetadataQueries.set(0)
        }
    }

    private class CountingOpenHelperFactory(
        private val delegate: SupportSQLiteOpenHelper.Factory,
        private val tracker: CountingTransactionTracker,
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            CountingOpenHelper(delegate.create(configuration), tracker)
    }

    private class CountingOpenHelper(
        private val delegate: SupportSQLiteOpenHelper,
        private val tracker: CountingTransactionTracker,
    ) : SupportSQLiteOpenHelper by delegate {
        override val writableDatabase: SupportSQLiteDatabase
            get() = CountingSQLiteDatabase(delegate.writableDatabase, tracker)

        override val readableDatabase: SupportSQLiteDatabase
            get() = CountingSQLiteDatabase(delegate.readableDatabase, tracker)
    }

    private class CountingSQLiteDatabase(
        private val delegate: SupportSQLiteDatabase,
        private val tracker: CountingTransactionTracker,
    ) : SupportSQLiteDatabase by delegate {
        override fun beginTransaction() {
            if (!delegate.inTransaction()) {
                tracker.outerTransactions.incrementAndGet()
            }
            delegate.beginTransaction()
        }

        override fun beginTransactionNonExclusive() {
            if (!delegate.inTransaction()) {
                tracker.outerTransactions.incrementAndGet()
            }
            delegate.beginTransactionNonExclusive()
        }

        override fun beginTransactionReadOnly() {
            delegate.beginTransactionReadOnly()
        }

        override fun query(query: SupportSQLiteQuery): Cursor {
            recordIfSingleKeyMetadataQuery(query.sql)
            return delegate.query(query)
        }

        override fun query(
            query: SupportSQLiteQuery,
            cancellationSignal: android.os.CancellationSignal?,
        ): Cursor {
            recordIfSingleKeyMetadataQuery(query.sql)
            return delegate.query(query, cancellationSignal)
        }

        private fun recordIfSingleKeyMetadataQuery(sql: String) {
            if (sql.contains("FROM app_metadata WHERE metadata_key =")) {
                tracker.singleKeyMetadataQueries.incrementAndGet()
            }
        }
    }
}
