package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.PassbookBackupWatermarkHasher
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1141CustomSmsParserRuleBackupRoundTripTest {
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

    private val passphrase = "wave-n1141-custom-rules-pass!".toCharArray()
    private val baseNowMs = 1_799_000_000_000L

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

    @Test
    fun encryptedBackupAndRestore_roundTripsCustomSmsParserRulesAndUpdatesCounts() =
        runBlocking {
            val enabledRule = sampleCoopRule(ruleId = "rule_coop_1", enabled = true, updatedAt = baseNowMs)
            val disabledRule =
                CustomSmsParserRule(
                    ruleId = "rule_credit_2",
                    senderPattern = "*FINCR*",
                    senderMatchMode = CustomSmsSenderMatchMode.WILDCARD_GLOB,
                    debitKeywords = listOf("billed"),
                    creditKeywords = listOf("reversed"),
                    customCurrencyTokens = listOf("AED"),
                    amountTokenIndex = 1,
                    accountKind = AccountKind.CREDIT_CARD,
                    enabled = false,
                    createdAtEpochMillis = baseNowMs - 5_000L,
                    updatedAtEpochMillis = baseNowMs + 2_000L,
                )
            sourceDb.customSmsParserRuleDao().upsertAll(
                listOf(
                    CustomSmsParserRuleEntity.fromDomain(enabledRule),
                    CustomSmsParserRuleEntity.fromDomain(disabledRule),
                ),
            )

            val archiveFile = exportEncryptedBackup(contentSelection = BackupContentSelection(includeFinance = true))
            val rawArchive = String(archiveFile.readBytes(), Charsets.ISO_8859_1)
            assertFalse("Encrypted archive must not contain plaintext sender pattern", rawArchive.contains("COOPBK"))

            val restoreStore = createRestoreStore(targetDb)
            val completed = restoreArchive(archiveFile, restoreStore)

            assertEquals(2, completed.organizationCounts.customSmsParserRulesRestored)
            val status = formatRestoreCompletedStatus(completed.summary, completed.organizationCounts, application.resources)
            assertTrue("Expected status to mention 2 custom SMS rules, was: $status", status.contains("2 custom SMS rules"))

            val restoredRules = targetDb.customSmsParserRuleDao().getAllSnapshot().map { it.toDomain() }
            assertEquals(2, restoredRules.size)
            assertEquals(enabledRule, restoredRules.first { it.ruleId == "rule_coop_1" })
            assertEquals(disabledRule, restoredRules.first { it.ruleId == "rule_credit_2" })

            // Rules must never be persisted in plaintext SharedPreferences.
            val backupPrefs = application.getSharedPreferences("privatesms_backup_config", Context.MODE_PRIVATE)
            assertFalse(backupPrefs.all.values.any { it.toString().contains("COOPBK") })
        }

    @Test
    fun legacyArchiveWithoutCustomRules_restoresCleanlyWithoutTriggeringBackfill() =
        runBlocking {
            val archiveFile = exportEncryptedBackup(contentSelection = BackupContentSelection(includeFinance = true))
            val backfillCalls = AtomicInteger(0)
            val spyStore =
                object : SmsRestoreStore by InMemorySmsRestoreStore() {
                    override suspend fun rebuildPassbookForRestoredCustomRules() {
                        backfillCalls.incrementAndGet()
                    }
                }

            val completed = restoreArchive(archiveFile, spyStore)

            assertEquals(0, completed.organizationCounts.customSmsParserRulesRestored)
            assertEquals(0, backfillCalls.get())
        }

    @Test
    fun threadFilteredBackup_omitsCustomSmsParserRulesAndWatermarkDetectsRuleChanges() =
        runBlocking {
            val rule = sampleCoopRule(ruleId = "rule_thread_scope", enabled = true, updatedAt = baseNowMs)
            sourceDb.customSmsParserRuleDao().upsert(CustomSmsParserRuleEntity.fromDomain(rule))

            val filteredArchive =
                exportEncryptedBackup(
                    contentSelection =
                        BackupContentSelection(
                            includeFinance = true,
                            includedThreadIds = setOf(42L),
                        ),
                )
            val restoreStore = createRestoreStore(targetDb)
            val completed = restoreArchive(filteredArchive, restoreStore)
            assertEquals(0, completed.organizationCounts.customSmsParserRulesRestored)
            assertTrue(targetDb.customSmsParserRuleDao().getAllSnapshot().isEmpty())

            val emptyHash = computePassbookWatermarkHash(emptyList())
            val populatedHash =
                computePassbookWatermarkHash(
                    listOf(
                        CustomSmsParserRuleBackupRecord(
                            ruleId = rule.ruleId,
                            senderPattern = rule.senderPattern,
                            senderMatchMode = rule.senderMatchMode.name,
                            debitKeywords = rule.debitKeywords,
                            creditKeywords = rule.creditKeywords,
                            createdAtEpochMillis = rule.createdAtEpochMillis,
                            updatedAtEpochMillis = rule.updatedAtEpochMillis,
                        ),
                    ),
                )
            assertNotEquals("Watermark hash must change when custom SMS parser rules change", emptyHash, populatedHash)
        }

    @Test
    fun restoreCustomSmsParserRulesBatch_sanitizesValidatesAndAppliesLastWriteWins() =
        runBlocking {
            val existingNewer = sampleCoopRule(ruleId = "rule_keep_newer", enabled = true, updatedAt = baseNowMs + 10_000L)
            val existingOlder = sampleCoopRule(ruleId = "rule_overwrite_older", enabled = true, updatedAt = baseNowMs - 10_000L)
            targetDb.customSmsParserRuleDao().upsertAll(
                listOf(
                    CustomSmsParserRuleEntity.fromDomain(existingNewer),
                    CustomSmsParserRuleEntity.fromDomain(existingOlder),
                ),
            )

            val store = createRestoreStore(targetDb)
            val restoredCount = store.restoreCustomSmsParserRulesBatch(mixedValidityRuleBatch())

            assertEquals(1, restoredCount)
            assertEquals("COOPBK", targetDb.customSmsParserRuleDao().getById("rule_keep_newer")?.senderPattern)
            val updated = targetDb.customSmsParserRuleDao().getById("rule_overwrite_older")?.toDomain()
            assertNotNull(updated)
            assertEquals("NEWBK", updated!!.senderPattern)
            assertEquals(listOf("charged"), updated.debitKeywords)
            assertEquals(null, targetDb.customSmsParserRuleDao().getById("rule_invalid_wildcard"))
            assertEquals(null, targetDb.customSmsParserRuleDao().getById("rule_invalid_mode"))
            assertEquals(null, targetDb.customSmsParserRuleDao().getById("rule_no_keywords"))
        }

    private fun mixedValidityRuleBatch(): List<CustomSmsParserRuleBackupRecord> =
        listOf(
            CustomSmsParserRuleBackupRecord(
                ruleId = "rule_keep_newer",
                senderPattern = "STALEBK",
                senderMatchMode = "PRINCIPAL_CODE",
                debitKeywords = listOf("stale"),
                updatedAtEpochMillis = baseNowMs,
            ),
            CustomSmsParserRuleBackupRecord(
                ruleId = "rule_overwrite_older",
                senderPattern = "  NEWBK  ",
                senderMatchMode = "PRINCIPAL_CODE",
                debitKeywords = listOf("  charged  ", "charged"),
                creditKeywords = emptyList(),
                updatedAtEpochMillis = baseNowMs + 5_000L,
            ),
            CustomSmsParserRuleBackupRecord(
                ruleId = "rule_invalid_wildcard",
                senderPattern = "***",
                senderMatchMode = "WILDCARD_GLOB",
                debitKeywords = listOf("debited"),
                updatedAtEpochMillis = baseNowMs,
            ),
            CustomSmsParserRuleBackupRecord(
                ruleId = "rule_invalid_mode",
                senderPattern = "VALIDBK",
                senderMatchMode = "UNKNOWN_MODE",
                debitKeywords = listOf("debited"),
                updatedAtEpochMillis = baseNowMs,
            ),
            CustomSmsParserRuleBackupRecord(
                ruleId = "rule_no_keywords",
                senderPattern = "VALIDBK",
                senderMatchMode = "EXACT",
                debitKeywords = emptyList(),
                creditKeywords = emptyList(),
                updatedAtEpochMillis = baseNowMs,
            ),
        )

    @Test
    fun restoreWithCustomRules_backfillsPassbookOnceAndPreservesPromoPhishingOtpGuards() =
        runBlocking {
            val rule = sampleCoopRule(ruleId = "rule_backfill_1", enabled = true, updatedAt = baseNowMs)
            sourceDb.customSmsParserRuleDao().upsert(CustomSmsParserRuleEntity.fromDomain(rule))
            val archiveFile = exportEncryptedBackup(contentSelection = BackupContentSelection(includeFinance = true))

            // Seed local SMS in target DB: 1 legitimate custom-matched SMS, 1 TRAI -P promo, 1 OTP, 1 phishing
            targetDb.passbookDao().upsertSmsMessages(
                listOf(
                    smsMeta("sms:501", "AX-COOPBK-S", "Co-op A/c XX4321 settled 1,450.00 at Metro Mart.", baseNowMs),
                    smsMeta("sms:502", "AX-COOPBK-P", "Offer! Co-op A/c XX4321 settled 1,450.00 reward cashback!", baseNowMs + 1_000L),
                    smsMeta("sms:503", "AX-COOPBK-S", "Your OTP is 482910 for Co-op A/c XX4321 settled 1,450.00.", baseNowMs + 2_000L),
                    smsMeta(
                        "sms:504",
                        "AD-COOPBK-P",
                        "Pre-approved loan 50,000 settled offer today! Update KYC at http://bit.ly/fake-kyc-verify",
                        baseNowMs + 3_000L,
                    ),
                ),
            )

            val scopedInboxRepo = ScopedInboxRepository(database = targetDb)
            val restoreStore = createRestoreStore(targetDb, scopedInboxRepository = scopedInboxRepo)
            val completed = restoreArchive(archiveFile, restoreStore)

            assertEquals(1, completed.organizationCounts.customSmsParserRulesRestored)

            val transactions = targetDb.passbookDao().getTransactionsSnapshot()
            assertEquals(
                "Expected only sms:501 to be captured, got ${transactions.map { it.sourceSmsId }}",
                1,
                transactions.size,
            )
            assertEquals("sms:501", transactions.first().sourceSmsId)
            assertEquals(145_000L, transactions.first().amountPaise)
        }

    @Test
    fun postRestoreBackfillFailure_doesNotFailOverallRestoreResult() =
        runBlocking {
            val rule = sampleCoopRule(ruleId = "rule_backfill_err", enabled = true, updatedAt = baseNowMs)
            sourceDb.customSmsParserRuleDao().upsert(CustomSmsParserRuleEntity.fromDomain(rule))
            val archiveFile = exportEncryptedBackup(contentSelection = BackupContentSelection(includeFinance = true))

            val backfillCalls = AtomicInteger(0)
            val delegate = createRestoreStore(targetDb)
            val failingBackfillStore =
                object : SmsRestoreStore by delegate {
                    override suspend fun rebuildPassbookForRestoredCustomRules() {
                        backfillCalls.incrementAndGet()
                        error("Simulated backfill failure")
                    }
                }

            val completed = restoreArchive(archiveFile, failingBackfillStore)

            assertEquals(1, completed.organizationCounts.customSmsParserRulesRestored)
            assertEquals(1, backfillCalls.get())
            assertNotNull(targetDb.customSmsParserRuleDao().getById("rule_backfill_err"))
        }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    private fun createRestoreStore(
        db: PrivateSmsDatabase,
        scopedInboxRepository: ScopedInboxRepository? = null,
    ): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { db },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = null,
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = null,
            attachmentCrypto = null,
            externalPreferencesContributors = emptySet(),
            clockMillis = { baseNowMs + 50_000L },
            scopedInboxRepositoryProvider = scopedInboxRepository?.let { repo -> Provider { repo } },
        )

    private suspend fun exportEncryptedBackup(contentSelection: BackupContentSelection): File {
        val safRoot = tempFolder.newFolder("saf_n1141_${UUID.randomUUID()}")
        val treeUri = "content://test.saf/tree/${safRoot.name}"
        val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
        val safStorage = SafBackupStorage(gateway, PrivacySafeLogger())
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_n1141_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val payloadProvider =
            object : BackupPayloadProvider, StreamingBackupSourceProvider {
                override suspend fun collectPayload(nowEpochMs: Long): BackupPayload =
                    BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

                override suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource =
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = sourceDb,
                        providerGateway = null,
                        attachmentCrypto = null,
                        createdAtEpochMs = nowEpochMs,
                    )
            }
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
                registerErasureHook = false,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = "Documents/WaveN1141",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updateContentSelection(contentSelection)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = PrivacySafeLogger(),
                argon2Config = fastArgon2,
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            )
        orchestrator.runBackupNow(baseNowMs)

        val entry = safStorage.listBackups(treeUri).first()
        val archiveFile = tempFolder.newFile("wave_n1141_${UUID.randomUUID()}.psmsbak")
        safStorage.openBackupStream(treeUri, entry.uriString).use { input ->
            archiveFile.outputStream().use { output -> input.copyTo(output) }
        }
        return archiveFile
    }

    private suspend fun restoreArchive(
        archiveFile: File,
        restoreStore: SmsRestoreStore,
    ): RestoreOutcome.Completed {
        val restoreManager =
            BackupRestoreManager(
                store = restoreStore,
                logger = PrivacySafeLogger(),
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            )
        val outcome =
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { archiveFile.inputStream() },
                credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeFinance = true),
            )
        assertTrue("Expected RestoreOutcome.Completed but got $outcome", outcome is RestoreOutcome.Completed)
        return outcome as RestoreOutcome.Completed
    }

    private suspend fun computePassbookWatermarkHash(rules: List<CustomSmsParserRuleBackupRecord>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val dataSource =
            object : StreamingBackupDataSource {
                override val createdAtEpochMs: Long = baseNowMs

                override fun smsMessages() = flowOf<com.mysmsapp.privatesms.core.model.SmsMessageRecord>()

                override fun customSmsParserRules(): Flow<CustomSmsParserRuleBackupRecord> = flowOf(*rules.toTypedArray())
            }
        PassbookBackupWatermarkHasher.hashPassbookDatasets(
            digest = digest,
            dataSource = dataSource,
            json = Json { encodeDefaults = true },
        )
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sampleCoopRule(
        ruleId: String,
        enabled: Boolean,
        updatedAt: Long,
    ): CustomSmsParserRule =
        CustomSmsParserRule(
            ruleId = ruleId,
            senderPattern = "COOPBK",
            senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
            debitKeywords = listOf("settled"),
            creditKeywords = listOf("deposited"),
            customCurrencyTokens = emptyList(),
            amountTokenIndex = 0,
            accountKind = AccountKind.BANK_ACCOUNT,
            enabled = enabled,
            createdAtEpochMillis = baseNowMs - 1_000L,
            updatedAtEpochMillis = updatedAt,
        )

    private fun smsMeta(
        smsId: String,
        sender: String,
        body: String,
        timestampMs: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestampMs,
            simSlot = 0,
            category = "TRANSACTIONS",
            createdAt = timestampMs,
            updatedAt = timestampMs,
        )
}
