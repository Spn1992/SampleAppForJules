package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import com.mysmsapp.privatesms.feature.backup.worker.enrichFinanceRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class PassbookBackupStateRelinkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val passphrase = "wave-n197-passbook-pass!".toCharArray()

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    @Test
    @Suppress("LongMethod")
    fun financialMonthStartDay_validatesRange1To28_andGatesByIncludeFinance() =
        runBlocking {
            val key = BackupSettingsAllowlist.PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY
            assertEquals(PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY, key)
            assertTrue(key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)
            assertTrue(BackupSettingsAllowlist.isAllowedKey(key))

            // Valid values (1, 15, 28, trimmed) are accepted and canonicalized.
            assertEquals(mapOf(key to "1"), BackupSettingsAllowlist.filterAllowed(mapOf(key to "1")))
            assertEquals(mapOf(key to "15"), BackupSettingsAllowlist.filterAllowed(mapOf(key to " 15 ")))
            assertEquals(mapOf(key to "28"), BackupSettingsAllowlist.filterAllowed(mapOf(key to "28")))

            // Out-of-range and malformed values are rejected.
            for (invalid in listOf("0", "29", "-5", "abc", "", "15.5")) {
                assertTrue(
                    "Expected '$invalid' to be rejected",
                    BackupSettingsAllowlist.filterAllowed(mapOf(key to invalid)).isEmpty(),
                )
            }

            val now = 1_766_500_000_000L
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = "15",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            // Finance-only export + finance-only restore preserves the financial month start day.
            val financeOnlyArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("month_start_finance_only"),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                    now = now,
                )
            val financeRestore =
                restoreArchiveToDb(
                    archiveFile = financeOnlyArchive,
                    db = targetDb,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                )
            assertEquals(1, financeRestore.organizationCounts.settingsRestored)
            assertEquals("15", targetDb.appMetadataDao().getByKey(key)?.metadataValue)

            // Export with includeFinance = false omits passbook_local_financial_month_start_day.
            val noFinanceExportArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("month_start_no_finance_export"),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                    now = now,
                )
            val freshTarget1 = buildInMemoryDb()
            try {
                restoreArchiveToDb(archiveFile = noFinanceExportArchive, db = freshTarget1)
                assertNull(freshTarget1.appMetadataDao().getByKey(key))
            } finally {
                freshTarget1.close()
            }

            // Restore with includeFinance = false omits passbook_local_financial_month_start_day even if in archive.
            val freshTarget2 = buildInMemoryDb()
            try {
                restoreArchiveToDb(
                    archiveFile = financeOnlyArchive,
                    db = freshTarget2,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                )
                assertNull(freshTarget2.appMetadataDao().getByKey(key))
            } finally {
                freshTarget2.close()
            }

            // Crafted archive header with out-of-range value "29" is rejected on restore.
            val outOfRangeArchive =
                writeRawNdjsonArchive(
                    records =
                        listOf(
                            NdjsonArchiveRecord.Header(
                                schemaVersion = 2,
                                backupId = UUID.randomUUID().toString(),
                                createdAtEpochMs = now,
                                settings = mapOf(key to "29"),
                            ),
                        ),
                    now = now,
                )
            val freshTarget3 = buildInMemoryDb()
            try {
                val outOfRangeOutcome = restoreArchiveToDb(archiveFile = outOfRangeArchive, db = freshTarget3)
                assertEquals(0, outOfRangeOutcome.organizationCounts.settingsRestored)
                assertNull(freshTarget3.appMetadataDao().getByKey(key))
            } finally {
                freshTarget3.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun cashWalletOpeningBalance_validatesJsonAndGatesByIncludeFinance() =
        runBlocking {
            val key = BackupSettingsAllowlist.PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY
            assertEquals(PassbookLocalMetadataJsonCodec.METADATA_KEY_CASH_WALLET_OPENING_BALANCE, key)
            assertTrue(key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)
            assertTrue(BackupSettingsAllowlist.isAllowedKey(key))

            val validJson =
                """{"openingBalancePaise":500000,"effectiveDateEpochMillis":1762000000000,"updatedAtEpochMillis":1762050000000}"""
            val zeroJson =
                """{"openingBalancePaise":0,"effectiveDateEpochMillis":1762000000000,"updatedAtEpochMillis":1762000000000}"""
            assertEquals(mapOf(key to validJson), BackupSettingsAllowlist.filterAllowed(mapOf(key to validJson)))
            assertEquals(mapOf(key to zeroJson), BackupSettingsAllowlist.filterAllowed(mapOf(key to zeroJson)))

            for (invalid in listOf(
                "",
                "{}",
                "[]",
                """{"openingBalancePaise":-100,"effectiveDateEpochMillis":1762000000000}""",
                """{"openingBalancePaise":1000,"effectiveDateEpochMillis":0}""",
                "not-json",
            )) {
                assertTrue(
                    "Expected '$invalid' to be rejected",
                    BackupSettingsAllowlist.filterAllowed(mapOf(key to invalid)).isEmpty(),
                )
            }

            val now = 1_766_500_000_000L
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = validJson,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            // Finance-only export + finance-only restore preserves cash wallet opening balance.
            val financeOnlyArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("cash_wallet_finance_only"),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                    now = now,
                )
            val financeRestore =
                restoreArchiveToDb(
                    archiveFile = financeOnlyArchive,
                    db = targetDb,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                )
            assertEquals(1, financeRestore.organizationCounts.settingsRestored)
            assertEquals(validJson, targetDb.appMetadataDao().getByKey(key)?.metadataValue)

            // Export with includeFinance = false omits cash wallet opening balance.
            val noFinanceExportArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("cash_wallet_no_finance_export"),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                    now = now,
                )
            val freshTarget1 = buildInMemoryDb()
            try {
                restoreArchiveToDb(archiveFile = noFinanceExportArchive, db = freshTarget1)
                assertNull(freshTarget1.appMetadataDao().getByKey(key))
            } finally {
                freshTarget1.close()
            }

            // Restore with includeFinance = false omits cash wallet opening balance even if in archive.
            val freshTarget2 = buildInMemoryDb()
            try {
                restoreArchiveToDb(
                    archiveFile = financeOnlyArchive,
                    db = freshTarget2,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                )
                assertNull(freshTarget2.appMetadataDao().getByKey(key))
            } finally {
                freshTarget2.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun hideBalancesDefault_validatesBooleanAndGatesByIncludeFinance() =
        runBlocking {
            val key = BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY
            assertEquals(PassbookPrivacyPreferencesStore.KEY_PASSBOOK_HIDE_BALANCES_DEFAULT, key)
            assertTrue(key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)
            assertTrue(BackupSettingsAllowlist.isAllowedKey(key))

            assertEquals(mapOf(key to "true"), BackupSettingsAllowlist.filterAllowed(mapOf(key to "true")))
            assertEquals(mapOf(key to "true"), BackupSettingsAllowlist.filterAllowed(mapOf(key to " TRUE ")))
            assertEquals(mapOf(key to "false"), BackupSettingsAllowlist.filterAllowed(mapOf(key to " false ")))
            for (invalid in listOf("", "   ", "yes", "1", "0", "maybe")) {
                assertTrue(
                    "Expected '$invalid' to be rejected",
                    BackupSettingsAllowlist.filterAllowed(mapOf(key to invalid)).isEmpty(),
                )
            }

            val now = 1_766_500_000_000L
            sourceDb.appMetadataDao().upsert(AppMetadataEntity(key, "true", now, now))
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY, "true", now, now),
            )
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD, "false", now, now),
            )

            // Finance-only export + finance-only restore preserves passbook_hide_balances_default while excluding general settings.
            val financeOnlyArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("hide_balances_finance_only"),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                    now = now,
                )
            val financeRestore =
                restoreArchiveToDb(
                    archiveFile = financeOnlyArchive,
                    db = targetDb,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                )
            assertEquals(1, financeRestore.organizationCounts.settingsRestored)
            assertEquals("true", targetDb.appMetadataDao().getByKey(key)?.metadataValue)
            assertNull(targetDb.appMetadataDao().getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY))
            assertNull(targetDb.appMetadataDao().getByKey(RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD))

            // Export with includeFinance = false omits passbook_hide_balances_default while exporting general settings.
            val noFinanceExportArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("hide_balances_no_finance_export"),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                    now = now,
                )
            val freshTarget1 = buildInMemoryDb()
            try {
                restoreArchiveToDb(archiveFile = noFinanceExportArchive, db = freshTarget1)
                assertNull(freshTarget1.appMetadataDao().getByKey(key))
                assertEquals(
                    "true",
                    freshTarget1.appMetadataDao().getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY)?.metadataValue,
                )
                assertEquals(
                    "false",
                    freshTarget1.appMetadataDao().getByKey(RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD)?.metadataValue,
                )
            } finally {
                freshTarget1.close()
            }

            // Restore with includeFinance = false omits passbook_hide_balances_default even if present in archive.
            val freshTarget2 = buildInMemoryDb()
            try {
                restoreArchiveToDb(
                    archiveFile = financeOnlyArchive,
                    db = freshTarget2,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                )
                assertNull(freshTarget2.appMetadataDao().getByKey(key))
            } finally {
                freshTarget2.close()
            }

            // Crafted archive header with malformed boolean is rejected on restore.
            val malformedArchive =
                writeRawNdjsonArchive(
                    records =
                        listOf(
                            NdjsonArchiveRecord.Header(
                                schemaVersion = 2,
                                backupId = UUID.randomUUID().toString(),
                                createdAtEpochMs = now,
                                settings = mapOf(key to "maybe"),
                            ),
                        ),
                    now = now,
                )
            val freshTarget3 = buildInMemoryDb()
            try {
                val malformedOutcome = restoreArchiveToDb(archiveFile = malformedArchive, db = freshTarget3)
                assertEquals(0, malformedOutcome.organizationCounts.settingsRestored)
                assertNull(freshTarget3.appMetadataDao().getByKey(key))
            } finally {
                freshTarget3.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun passbookRecurringCommitments_ndjsonCodec_andFullEncryptedRoundTrip_respectsIncludeFinance() =
        runBlocking {
            val now = 1_766_600_000_000L
            val activeEmi =
                PassbookRecurringCommitmentEntity(
                    merchantKey = "hdfc_car_loan",
                    lifecycleState = "ACTIVE",
                    remainingInstallments = 14,
                    cadenceOverride = "MONTHLY",
                    commitmentKindOverride = "EMI",
                    updatedAtEpochMillis = now,
                )
            val pausedSub =
                PassbookRecurringCommitmentEntity(
                    merchantKey = "spotify_india",
                    lifecycleState = "PAUSED",
                    remainingInstallments = null,
                    cadenceOverride = "QUARTERLY",
                    commitmentKindOverride = "SUBSCRIPTION",
                    updatedAtEpochMillis = now + 5_000L,
                )
            sourceDb.passbookRecurringCommitmentDao().upsert(activeEmi)
            sourceDb.passbookRecurringCommitmentDao().upsert(pausedSub)

            // Verify NDJSON codec serialization and deserialization.
            val codecRecord =
                PassbookRecurringCommitmentBackupRecord(
                    merchantKey = activeEmi.merchantKey,
                    lifecycleState = activeEmi.lifecycleState,
                    remainingInstallments = activeEmi.remainingInstallments,
                    cadenceOverride = activeEmi.cadenceOverride,
                    commitmentKindOverride = activeEmi.commitmentKindOverride,
                    updatedAtEpochMillis = activeEmi.updatedAtEpochMillis,
                )
            val out = ByteArrayOutputStream()
            val writer = BackupArchiveNdjsonCodec.openWriter(out)
            writer.writeRecord(NdjsonArchiveRecord.PassbookRecurringCommitment(codecRecord))
            writer.flush()
            val serialized = out.toString(StandardCharsets.UTF_8.name())
            assertTrue(serialized.contains("\"type\":\"passbook_recurring_commitment\""))
            val decoded = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded.add(it) }
            assertEquals(listOf(NdjsonArchiveRecord.PassbookRecurringCommitment(codecRecord)), decoded)

            // Full encrypted export + restore with includeFinance = true.
            val archiveFile =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("recurring_roundtrip"),
                    contentSelection = BackupContentSelection(includeFinance = true),
                    now = now,
                )
            val outcome = restoreArchiveToDb(archiveFile = archiveFile, db = targetDb)
            assertEquals(2, outcome.organizationCounts.passbookRecurringCommitmentsRestored)

            val restoredByKey = targetDb.passbookRecurringCommitmentDao().getAllSnapshot().associateBy { it.merchantKey }
            assertEquals(2, restoredByKey.size)
            assertEquals(activeEmi, restoredByKey["hdfc_car_loan"])
            assertEquals(pausedSub, restoredByKey["spotify_india"])

            // Export with includeFinance = false omits recurring commitments.
            val noFinanceArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("recurring_no_finance"),
                    contentSelection = BackupContentSelection(includeFinance = false),
                    now = now,
                )
            val targetWithoutFinanceExport = buildInMemoryDb()
            try {
                val noFinanceOutcome = restoreArchiveToDb(archiveFile = noFinanceArchive, db = targetWithoutFinanceExport)
                assertEquals(0, noFinanceOutcome.organizationCounts.passbookRecurringCommitmentsRestored)
                assertTrue(targetWithoutFinanceExport.passbookRecurringCommitmentDao().getAllSnapshot().isEmpty())
            } finally {
                targetWithoutFinanceExport.close()
            }

            // Restore with includeFinance = false skips recurring commitments present in archive.
            val targetWithoutFinanceRestore = buildInMemoryDb()
            try {
                val skippedOutcome =
                    restoreArchiveToDb(
                        archiveFile = archiveFile,
                        db = targetWithoutFinanceRestore,
                        contentSelection = RestoreContentSelection(includeFinance = false),
                    )
                assertEquals(0, skippedOutcome.organizationCounts.passbookRecurringCommitmentsRestored)
                assertTrue(targetWithoutFinanceRestore.passbookRecurringCommitmentDao().getAllSnapshot().isEmpty())
            } finally {
                targetWithoutFinanceRestore.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun passbookRecurringCommitments_mergeRestore_usesLastWriteWinsOnUpdatedAtEpochMillis() =
        runBlocking {
            val baseTime = 1_766_700_000_000L
            // Backup has older Netflix, newer EMI, and brand-new Gym.
            sourceDb.passbookRecurringCommitmentDao().upsert(
                PassbookRecurringCommitmentEntity(
                    merchantKey = "netflix",
                    lifecycleState = "ACTIVE",
                    remainingInstallments = null,
                    cadenceOverride = "MONTHLY",
                    commitmentKindOverride = "SUBSCRIPTION",
                    updatedAtEpochMillis = baseTime + 1_000L,
                ),
            )
            sourceDb.passbookRecurringCommitmentDao().upsert(
                PassbookRecurringCommitmentEntity(
                    merchantKey = "home_emi",
                    lifecycleState = "ACTIVE",
                    remainingInstallments = 4,
                    cadenceOverride = "MONTHLY",
                    commitmentKindOverride = "EMI",
                    updatedAtEpochMillis = baseTime + 5_000L,
                ),
            )
            sourceDb.passbookRecurringCommitmentDao().upsert(
                PassbookRecurringCommitmentEntity(
                    merchantKey = "cult_fit",
                    lifecycleState = "CANCELLED",
                    remainingInstallments = 0,
                    cadenceOverride = null,
                    commitmentKindOverride = "SUBSCRIPTION",
                    updatedAtEpochMillis = baseTime + 2_000L,
                ),
            )

            // Target device already has a newer local edit for Netflix and an older edit for Home EMI.
            val localNewerNetflix =
                PassbookRecurringCommitmentEntity(
                    merchantKey = "netflix",
                    lifecycleState = "PAUSED",
                    remainingInstallments = null,
                    cadenceOverride = "ANNUAL",
                    commitmentKindOverride = "SUBSCRIPTION",
                    updatedAtEpochMillis = baseTime + 10_000L,
                )
            val localOlderEmi =
                PassbookRecurringCommitmentEntity(
                    merchantKey = "home_emi",
                    lifecycleState = "ACTIVE",
                    remainingInstallments = 9,
                    cadenceOverride = null,
                    commitmentKindOverride = "EMI",
                    updatedAtEpochMillis = baseTime + 1_000L,
                )
            targetDb.passbookRecurringCommitmentDao().upsert(localNewerNetflix)
            targetDb.passbookRecurringCommitmentDao().upsert(localOlderEmi)

            val archiveFile =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("recurring_lww_merge"),
                    contentSelection = BackupContentSelection(includeFinance = true),
                    now = baseTime + 20_000L,
                )

            val outcome = restoreArchiveToDb(archiveFile = archiveFile, db = targetDb)
            assertEquals(2, outcome.organizationCounts.passbookRecurringCommitmentsRestored)

            val merged = targetDb.passbookRecurringCommitmentDao().getAllSnapshot().associateBy { it.merchantKey }
            assertEquals(3, merged.size)
            // Newer local edit survives.
            assertEquals(localNewerNetflix, merged["netflix"])
            // Newer backup edit wins.
            assertEquals(4, merged.getValue("home_emi").remainingInstallments)
            assertEquals("MONTHLY", merged.getValue("home_emi").cadenceOverride)
            assertEquals(baseTime + 5_000L, merged.getValue("home_emi").updatedAtEpochMillis)
            // New backup entry inserted.
            assertEquals("CANCELLED", merged.getValue("cult_fit").lifecycleState)
            assertEquals(0, merged.getValue("cult_fit").remainingInstallments)
        }

    @Test
    @Suppress("LongMethod")
    fun financeTransactionPointers_relinkCrossDevice_preserveCounterparty_andDegradeMissingToNull() =
        runBlocking {
            val now = 1_766_800_000_000L
            // Verify entity -> record mapping preserves all four linkage fields.
            val entity =
                FinancialTransactionEntity(
                    id = "txn_sms:10",
                    sourceSmsId = "sms:10",
                    pairedSourceSmsId = "sms:20",
                    accountId = "bank_account_hdfc_1234",
                    counterpartyAccountId = "bank_account_icici_5678",
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    counterpartyLast4 = "5678",
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                    supersededByTransactionId = "txn_sms:30",
                    matchedMandateId = "txn_sms:40",
                    umnOrMandateRef = "UMN12345",
                    rrn = "123456789012",
                    merchantRaw = "Self Transfer",
                    merchantNormalized = "self transfer",
                    merchantDisplayName = "Self Transfer",
                    amountPaise = 250_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = now,
                    paymentRail = PaymentRail.IMPS,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = 1_000_000L,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = now,
                    updatedAt = now,
                )
            val mappedRecord = entity.toFinanceTransactionRecord()
            assertEquals("sms:20", mappedRecord.pairedSourceSmsId)
            assertEquals("bank_account_icici_5678", mappedRecord.counterpartyAccountId)
            assertEquals("txn_sms:30", mappedRecord.supersededByTransactionId)
            assertEquals("txn_sms:40", mappedRecord.matchedMandateId)

            val sms10 = SmsMessageRecord("HDFCBK", now, "INR 2500 debited from a/c 1234", providerMessageId = 10L)
            val sms20 = SmsMessageRecord("ICICIB", now + 1_000L, "INR 2500 credited to a/c 5678", providerMessageId = 20L)
            val sms30 = SmsMessageRecord("HDFCBK", now + 2_000L, "INR 2500 settled RRN 123456789012", providerMessageId = 30L)
            val sms40 = SmsMessageRecord("HDFCBK", now - 86_400_000L, "Mandate registered UMN12345", providerMessageId = 40L)
            val sms50 = SmsMessageRecord("HDFCBK", now + 3_000L, "INR 999 debited from a/c 1234", providerMessageId = 50L)
            val sms60MissingOnTarget =
                SmsMessageRecord("ICICIB", now + 4_000L, "Deleted on target device", providerMessageId = 60L)

            val fp10 = MessageDeduplicator.messageFingerprint(sms10)
            val fp20 = MessageDeduplicator.messageFingerprint(sms20)
            val fp30 = MessageDeduplicator.messageFingerprint(sms30)
            val fp40 = MessageDeduplicator.messageFingerprint(sms40)
            val fp50 = MessageDeduplicator.messageFingerprint(sms50)
            val fp60 = MessageDeduplicator.messageFingerprint(sms60MissingOnTarget)

            // Verify BackupOrchestrator pre-scans and enriches all pointer fingerprints via StreamingBackupDataSource.
            val missingLinksRecord =
                FinanceTransactionRecord(
                    id = "txn_sms:50",
                    institution = "HDFC",
                    isCredit = false,
                    amountMinorUnits = 99_900L,
                    maskedAccountLast4 = "1234",
                    timestampEpochMs = now + 3_000L,
                    sourceMessageFingerprint = "sms:50",
                    merchantOrPayee = "Partial Links",
                    pairedSourceSmsId = "sms:60",
                    counterpartyAccountId = "wallet_paytm_9999",
                    supersededByTransactionId = "txn_sms:60",
                    matchedMandateId = "txn_sms:999", // No SMS 999 anywhere -> missing fingerprint
                )

            val customDataSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = now

                    override fun smsMessages(): Flow<SmsMessageRecord> =
                        listOf(sms10, sms20, sms30, sms40, sms50, sms60MissingOnTarget).asFlow()

                    override fun financeTransactions(): Flow<FinanceTransactionRecord> = listOf(mappedRecord, missingLinksRecord).asFlow()
                }

            val exportedArchive =
                runOrchestratorBackupWithDataSource(
                    dataSource = customDataSource,
                    safDir = tempFolder.newFolder("cross_device_relink"),
                    contentSelection = BackupContentSelection(includeFinance = true),
                    now = now,
                )

            // Read back the enriched NDJSON Finance records to verify canonical fingerprints were written.
            val enrichedFinance = readFinanceRecordsFromArchive(exportedArchive)
            assertEquals(2, enrichedFinance.size)
            val enrichedPrimary = enrichedFinance.first { it.id == "txn_sms:10" }
            assertEquals(fp10, enrichedPrimary.sourceMessageFingerprint)
            assertEquals(fp20, enrichedPrimary.pairedSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enrichedPrimary.pairedSourceProtocol)
            assertEquals(fp30, enrichedPrimary.supersededByMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enrichedPrimary.supersededByProtocol)
            assertEquals(fp40, enrichedPrimary.matchedMandateMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enrichedPrimary.matchedMandateProtocol)

            // Restore onto target device with reassigned Telephony _id values (10->110, 20->120, 30->130, 40->140, 50->150; 60 absent).
            val targetSmsByFp =
                mapOf(
                    fp10 to 110L,
                    fp20 to 120L,
                    fp30 to 130L,
                    fp40 to 140L,
                    fp50 to 150L,
                )
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )
            val restoredCount =
                restoreStore.replaceFinanceTransactionsWithSourceLinks(
                    transactions = enrichedFinance,
                    resolveSmsProviderId = { fp -> targetSmsByFp[fp] },
                )
            assertEquals(2, restoredCount)

            val persistedById = targetDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            val remappedPrimary = persistedById["txn_sms:110"]
            assertNotNull(remappedPrimary)
            assertEquals("sms:110", remappedPrimary!!.sourceSmsId)
            assertEquals("sms:120", remappedPrimary.pairedSourceSmsId)
            assertEquals("bank_account_icici_5678", remappedPrimary.counterpartyAccountId)
            assertEquals("txn_sms:130", remappedPrimary.supersededByTransactionId)
            assertEquals("txn_sms:140", remappedPrimary.matchedMandateId)

            // Linked messages missing on target device degrade safely to null without failing restore.
            val remappedPartial = persistedById["txn_sms:150"]
            assertNotNull(remappedPartial)
            assertEquals("sms:150", remappedPartial!!.sourceSmsId)
            assertNull(remappedPartial.pairedSourceSmsId)
            assertEquals("wallet_paytm_9999", remappedPartial.counterpartyAccountId)
            assertNull(remappedPartial.supersededByTransactionId)
            assertNull(remappedPartial.matchedMandateId)

            // Also verify enrichFinanceRecord directly preserves pre-existing fingerprints.
            val directEnriched =
                enrichFinanceRecord(
                    finance = mappedRecord.copy(pairedSourceMessageFingerprint = fp60, pairedSourceProtocol = "SMS"),
                    smsFingerprintsByProviderId = mapOf(10L to fp10, 20L to fp20, 30L to fp30, 40L to fp40),
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            assertEquals(fp60, directEnriched.record.pairedSourceMessageFingerprint)
            assertEquals(fp30, directEnriched.record.supersededByMessageFingerprint)
            assertEquals(fp40, directEnriched.record.matchedMandateMessageFingerprint)
        }

    @Test
    fun legacyPsmsbk01Archive_withoutNewFieldsOrRecurringCommitments_restoresCleanly() =
        runBlocking {
            val now = 1_766_900_000_000L
            val backupId = UUID.randomUUID()
            val archiveFile = tempFolder.newFile("legacy_psmsbk01_${UUID.randomUUID()}.psmsbak")
            val legacyHeaderJson =
                """{"type":"header","schemaVersion":2,"backupId":"$backupId","createdAtEpochMs":$now,"appVersion":"1.0.0","settings":{"default_inbox_tab":"PERSONAL"}}"""
            val legacyFinanceJson =
                """{"type":"finance","record":{"id":"txn_manual_legacy","institution":"SBI","isCredit":false,"amountMinorUnits":12500,"currency":"INR","maskedAccountLast4":"4321","timestampEpochMs":$now,"sourceMessageFingerprint":"manual_legacy_1","merchantOrPayee":"Legacy Cafe"}}"""

            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = fileArtifactStore(archiveFile),
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                sink.write("$legacyHeaderJson\n$legacyFinanceJson\n".toByteArray(StandardCharsets.UTF_8))
                sink.flush()
            }

            val outcome = restoreArchiveToDb(archiveFile = archiveFile, db = targetDb)
            assertEquals(1, outcome.summary.financeRecordsMerged)
            assertEquals(0, outcome.organizationCounts.passbookRecurringCommitmentsRestored)
            assertEquals(0, outcome.organizationCounts.passbookSmartRemindersRestored)
            assertEquals(1, outcome.organizationCounts.settingsRestored)

            val restoredTx = targetDb.passbookDao().getTransactionsSnapshot().single()
            assertEquals("txn_manual_legacy", restoredTx.id)
            assertNull(restoredTx.pairedSourceSmsId)
            assertNull(restoredTx.counterpartyAccountId)
            assertNull(restoredTx.supersededByTransactionId)
            assertNull(restoredTx.matchedMandateId)
            assertTrue(targetDb.passbookRecurringCommitmentDao().getAllSnapshot().isEmpty())
            assertTrue(targetDb.passbookDao().getRemindersSnapshot().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun passbookSmartReminders_ndjsonCodec_andFullEncryptedRoundTrip_respectsIncludeFinance() =
        runBlocking {
            val now = 1_767_000_000_000L
            val activeReminder =
                SmartReminderEntity(
                    reminderId = "rem_autopay_netflix",
                    sourceSmsId = "sms:101",
                    linkedTransactionId = "txn_sms:101",
                    title = "Netflix AutoPay due",
                    provider = "Netflix",
                    amountPaise = 64_900L,
                    dueAtEpochMillis = now + 86_400_000L,
                    umnOrMandateRef = "UMN987654321",
                    accountLast4 = "4321",
                    state = ReminderLifecycleState.ACTIVE,
                    createdAt = now,
                    updatedAt = now + 1_000L,
                )
            val dismissedReminder =
                SmartReminderEntity(
                    reminderId = "rem_autopay_spotify",
                    sourceSmsId = "sms:102",
                    linkedTransactionId = "txn_sms:102",
                    title = "Spotify UPI Mandate",
                    provider = "Spotify",
                    amountPaise = 11_900L,
                    dueAtEpochMillis = now + 172_800_000L,
                    umnOrMandateRef = null,
                    accountLast4 = "8765",
                    state = ReminderLifecycleState.DISMISSED,
                    createdAt = now,
                    updatedAt = now + 2_000L,
                )
            sourceDb.passbookDao().upsertReminders(listOf(activeReminder, dismissedReminder))

            // Verify NDJSON codec serialization and deserialization.
            val codecRecord =
                PassbookSmartReminderBackupRecord(
                    reminderId = activeReminder.reminderId,
                    sourceSmsId = activeReminder.sourceSmsId,
                    linkedTransactionId = activeReminder.linkedTransactionId,
                    title = activeReminder.title,
                    provider = activeReminder.provider,
                    amountPaise = activeReminder.amountPaise,
                    dueAtEpochMillis = activeReminder.dueAtEpochMillis,
                    umnOrMandateRef = activeReminder.umnOrMandateRef,
                    accountLast4 = activeReminder.accountLast4,
                    state = activeReminder.state.name,
                    createdAt = activeReminder.createdAt,
                    updatedAt = activeReminder.updatedAt,
                    sourceMessageFingerprint = "fp_101",
                    protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                )
            val out = ByteArrayOutputStream()
            val writer = BackupArchiveNdjsonCodec.openWriter(out)
            writer.writeRecord(NdjsonArchiveRecord.PassbookSmartReminder(codecRecord))
            writer.flush()
            val serialized = out.toString(StandardCharsets.UTF_8.name())
            assertTrue(serialized.contains("\"type\":\"passbook_smart_reminder\""))
            val decoded = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded.add(it) }
            assertEquals(listOf(NdjsonArchiveRecord.PassbookSmartReminder(codecRecord)), decoded)

            // Full encrypted export + restore with includeFinance = true.
            val archiveFile =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("smart_reminders_roundtrip"),
                    contentSelection = BackupContentSelection(includeFinance = true),
                    now = now,
                )
            val outcome = restoreArchiveToDb(archiveFile = archiveFile, db = targetDb)
            assertEquals(2, outcome.organizationCounts.passbookSmartRemindersRestored)

            val restoredById = targetDb.passbookDao().getRemindersSnapshot().associateBy { it.reminderId }
            assertEquals(2, restoredById.size)
            assertEquals(activeReminder, restoredById["rem_autopay_netflix"])
            assertEquals(dismissedReminder, restoredById["rem_autopay_spotify"])

            // Export with includeFinance = false omits smart reminders.
            val noFinanceArchive =
                runOrchestratorBackup(
                    db = sourceDb,
                    safDir = tempFolder.newFolder("smart_reminders_no_finance"),
                    contentSelection = BackupContentSelection(includeFinance = false),
                    now = now,
                )
            val targetWithoutFinanceExport = buildInMemoryDb()
            try {
                val noFinanceOutcome = restoreArchiveToDb(archiveFile = noFinanceArchive, db = targetWithoutFinanceExport)
                assertEquals(0, noFinanceOutcome.organizationCounts.passbookSmartRemindersRestored)
                assertTrue(targetWithoutFinanceExport.passbookDao().getRemindersSnapshot().isEmpty())
            } finally {
                targetWithoutFinanceExport.close()
            }

            // Restore with includeFinance = false skips smart reminders present in archive.
            val targetWithoutFinanceRestore = buildInMemoryDb()
            try {
                val skippedOutcome =
                    restoreArchiveToDb(
                        archiveFile = archiveFile,
                        db = targetWithoutFinanceRestore,
                        contentSelection = RestoreContentSelection(includeFinance = false),
                    )
                assertEquals(0, skippedOutcome.organizationCounts.passbookSmartRemindersRestored)
                assertTrue(targetWithoutFinanceRestore.passbookDao().getRemindersSnapshot().isEmpty())
            } finally {
                targetWithoutFinanceRestore.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun passbookSmartReminders_relinksIds_mergesUpdatedAt_resolvesUniqueConflicts_andSkipsInvalid() =
        runBlocking {
            val baseTime = 1_767_100_000_000L
            val sms10 = SmsMessageRecord("HDFCBK", baseTime, "AutoPay INR 499 will be debited from a/c 1234", providerMessageId = 10L)
            val sms20 =
                SmsMessageRecord("ICICIB", baseTime + 1_000L, "AutoPay INR 999 will be debited from a/c 5678", providerMessageId = 20L)
            val fp10 = MessageDeduplicator.messageFingerprint(sms10)
            val fp20 = MessageDeduplicator.messageFingerprint(sms20)

            val backupRem10 =
                PassbookSmartReminderBackupRecord(
                    reminderId = "rem_10",
                    sourceSmsId = "sms:10",
                    linkedTransactionId = "txn_sms:10",
                    title = "Prime AutoPay",
                    provider = "Amazon Prime",
                    amountPaise = 49_900L,
                    dueAtEpochMillis = baseTime + 86_400_000L,
                    umnOrMandateRef = "UMN10",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.COMPLETED.name,
                    createdAt = baseTime,
                    updatedAt = baseTime + 5_000L,
                )
            val backupRem20 =
                PassbookSmartReminderBackupRecord(
                    reminderId = "rem_20",
                    sourceSmsId = "sms:20",
                    linkedTransactionId = "txn_sms:20",
                    title = "Cloud AutoPay",
                    provider = "Cloud Storage",
                    amountPaise = 99_900L,
                    dueAtEpochMillis = baseTime + 172_800_000L,
                    umnOrMandateRef = "UMN20",
                    accountLast4 = "5678",
                    state = ReminderLifecycleState.ACTIVE.name,
                    createdAt = baseTime,
                    updatedAt = baseTime + 2_000L,
                )

            val customDataSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = baseTime

                    override fun smsMessages(): Flow<SmsMessageRecord> = listOf(sms10, sms20).asFlow()

                    override fun passbookSmartReminders(): Flow<PassbookSmartReminderBackupRecord> =
                        listOf(backupRem10, backupRem20).asFlow()
                }
            val exportedArchive =
                runOrchestratorBackupWithDataSource(
                    dataSource = customDataSource,
                    safDir = tempFolder.newFolder("smart_reminders_relink"),
                    contentSelection = BackupContentSelection(includeFinance = true),
                    now = baseTime,
                )
            val enrichedReminders = readSmartReminderRecordsFromArchive(exportedArchive)
            assertEquals(2, enrichedReminders.size)
            val enriched10 = enrichedReminders.first { it.reminderId == "rem_10" }
            val enriched20 = enrichedReminders.first { it.reminderId == "rem_20" }
            assertEquals(fp10, enriched10.sourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enriched10.protocol)
            assertEquals(fp20, enriched20.sourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enriched20.protocol)

            // Seed target DB:
            // 1. Existing older local row on relinked txn_sms:210 with DIFFERENT reminderId -> backup (updatedAt +5000) should supersede it cleanly.
            // 2. Existing newer local row on relinked txn_sms:220 (DISMISSED at +10000) -> local should survive older backup (+2000).
            val localOlderConflict =
                SmartReminderEntity(
                    reminderId = "rem_local_old_210",
                    sourceSmsId = "sms:210",
                    linkedTransactionId = "txn_sms:210",
                    title = "Old Local Prime",
                    provider = "Amazon Prime",
                    amountPaise = 49_900L,
                    dueAtEpochMillis = baseTime + 86_400_000L,
                    umnOrMandateRef = "UMN10",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.ACTIVE,
                    createdAt = baseTime,
                    updatedAt = baseTime + 1_000L,
                )
            val localNewerDismissed =
                SmartReminderEntity(
                    reminderId = "rem_local_new_220",
                    sourceSmsId = "sms:220",
                    linkedTransactionId = "txn_sms:220",
                    title = "Cloud AutoPay",
                    provider = "Cloud Storage",
                    amountPaise = 99_900L,
                    dueAtEpochMillis = baseTime + 172_800_000L,
                    umnOrMandateRef = "UMN20",
                    accountLast4 = "5678",
                    state = ReminderLifecycleState.DISMISSED,
                    createdAt = baseTime,
                    updatedAt = baseTime + 10_000L,
                )
            targetDb.passbookDao().upsertReminders(listOf(localOlderConflict, localNewerDismissed))

            // Add same-batch unique linkedTransactionId conflict (older vs newer) and invalid records.
            val batchDupOlder =
                PassbookSmartReminderBackupRecord(
                    reminderId = "rem_dup_old",
                    sourceSmsId = "sms:300",
                    linkedTransactionId = "txn_sms:300",
                    title = "Older Dup",
                    provider = "DupCo",
                    amountPaise = 10_000L,
                    dueAtEpochMillis = baseTime + 50_000L,
                    accountLast4 = "9999",
                    state = ReminderLifecycleState.ACTIVE.name,
                    createdAt = baseTime,
                    updatedAt = baseTime + 1_000L,
                )
            val batchDupNewer =
                batchDupOlder.copy(
                    reminderId = "rem_dup_new",
                    title = "Newer Dup",
                    state = ReminderLifecycleState.EXPIRED.name,
                    updatedAt = baseTime + 6_000L,
                )
            val invalidBlankId = batchDupOlder.copy(reminderId = "   ", linkedTransactionId = "txn_sms:301")
            val invalidUnknownState =
                batchDupOlder.copy(reminderId = "rem_bad_state", linkedTransactionId = "txn_sms:302", state = "INVALID_STATE")
            val invalidAccountLast4 =
                batchDupOlder.copy(reminderId = "rem_bad_last4", linkedTransactionId = "txn_sms:303", accountLast4 = "123456789012")

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )
            val targetSmsByFp = mapOf(fp10 to 210L, fp20 to 220L)
            val restoredCount =
                restoreStore.restorePassbookSmartRemindersBatch(
                    reminders =
                        listOf(
                            enriched10,
                            enriched20,
                            batchDupOlder,
                            batchDupNewer,
                            invalidBlankId,
                            invalidUnknownState,
                            invalidAccountLast4,
                        ),
                    resolveSmsProviderId = { fp -> targetSmsByFp[fp] },
                )
            // Only enriched10 (superseding rem_local_old_210) and batchDupNewer should be upserted.
            assertEquals(2, restoredCount)

            val persistedByLinkedTx = targetDb.passbookDao().getRemindersSnapshot().associateBy { it.linkedTransactionId }
            assertEquals(3, persistedByLinkedTx.size)

            // Relinked txn_sms:210 updated to COMPLETED with relinked sourceSmsId sms:210.
            val rem210 = persistedByLinkedTx.getValue("txn_sms:210")
            assertEquals("sms:210", rem210.sourceSmsId)
            assertEquals(ReminderLifecycleState.COMPLETED, rem210.state)
            assertEquals(baseTime + 5_000L, rem210.updatedAt)

            // Relinked txn_sms:220 preserved newer local DISMISSED state.
            assertEquals(localNewerDismissed, persistedByLinkedTx["txn_sms:220"])

            // Same-batch duplicate linkedTransactionId kept newer updatedAt row.
            val rem300 = persistedByLinkedTx.getValue("txn_sms:300")
            assertEquals("rem_dup_new", rem300.reminderId)
            assertEquals(ReminderLifecycleState.EXPIRED, rem300.state)
            assertEquals("Newer Dup", rem300.title)
        }

    private suspend fun runOrchestratorBackup(
        db: PrivateSmsDatabase,
        safDir: File,
        contentSelection: BackupContentSelection,
        now: Long,
    ): File {
        val dataSource =
            StreamingDeviceBackupDataSource(
                context = application,
                database = db,
                providerGateway = null,
                attachmentCrypto = null,
                createdAtEpochMs = now,
            )
        return runOrchestratorBackupWithDataSource(
            dataSource = dataSource,
            safDir = safDir,
            contentSelection = contentSelection,
            now = now,
        )
    }

    private suspend fun runOrchestratorBackupWithDataSource(
        dataSource: StreamingBackupDataSource,
        safDir: File,
        contentSelection: BackupContentSelection,
        now: Long,
    ): File {
        val logger = PrivacySafeLogger()
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3A${safDir.name}"
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val payloadProvider =
            object : BackupPayloadProvider, StreamingBackupSourceProvider {
                override suspend fun collectPayload(nowEpochMs: Long): BackupPayload =
                    BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

                override suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
            }
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = safDir.name,
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updateContentSelection(contentSelection)
        val safStorage =
            SafBackupStorage(
                gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) },
                logger = logger,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                dispatcherProvider = dispatcherProvider,
                argon2Config = fastArgon2,
            )
        orchestrator.runBackupNow(nowEpochMs = now)
        val entry = safStorage.listBackups(treeUri).first()
        val outFile = tempFolder.newFile("exported_${UUID.randomUUID()}.psmsbak")
        safStorage.openBackupStream(treeUri, entry.uriString).use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        }
        return outFile
    }

    private suspend fun writeRawNdjsonArchive(
        records: List<NdjsonArchiveRecord>,
        now: Long,
    ): File {
        val backupId = UUID.randomUUID()
        val archiveFile = tempFolder.newFile("raw_ndjson_${UUID.randomUUID()}.psmsbak")
        StreamingBackupEngine().createAndVerifyBackupSuspend(
            destinationStore = fileArtifactStore(archiveFile),
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = now,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            for (record in records) {
                writer.writeRecord(record)
            }
            writer.flush()
        }
        return archiveFile
    }

    private fun readFinanceRecordsFromArchive(archiveFile: File): List<FinanceTransactionRecord> {
        val results = mutableListOf<FinanceTransactionRecord>()
        archiveFile.inputStream().use { encrypted ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encrypted,
                credential = StreamingUnlockCredential.Passphrase(passphrase.copyOf()),
            ) { plaintextStream, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(plaintextStream) { record ->
                    if (record is NdjsonArchiveRecord.Finance) {
                        results.add(record.record)
                    }
                }
            }
        }
        return results
    }

    private fun readSmartReminderRecordsFromArchive(archiveFile: File): List<PassbookSmartReminderBackupRecord> {
        val results = mutableListOf<PassbookSmartReminderBackupRecord>()
        archiveFile.inputStream().use { encrypted ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encrypted,
                credential = StreamingUnlockCredential.Passphrase(passphrase.copyOf()),
            ) { plaintextStream, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(plaintextStream) { record ->
                    if (record is NdjsonArchiveRecord.PassbookSmartReminder) {
                        results.add(record.record)
                    }
                }
            }
        }
        return results
    }

    private suspend fun restoreArchiveToDb(
        archiveFile: File,
        db: PrivateSmsDatabase,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): RestoreOutcome.Completed {
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { db },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = PrivacySafeLogger(),
                dispatcherProvider = dispatcherProvider,
            )
        val restoreManager =
            BackupRestoreManager(
                store = restoreStore,
                logger = PrivacySafeLogger(),
                dispatcherProvider = dispatcherProvider,
            )
        return restoreManager.restoreFromArchiveStream(
            openArchiveStream = { archiveFile.inputStream() },
            credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
            conflictPolicy = conflictPolicy,
            contentSelection = contentSelection,
        ) as RestoreOutcome.Completed
    }

    private fun fileArtifactStore(archiveFile: File): BackupArtifactStore =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = archiveFile.outputStream()

            override fun openInputStream(): InputStream = archiveFile.inputStream()
        }
}
