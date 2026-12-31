package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.PassbookCategorySplitWireRecord
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookRefundLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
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
import com.mysmsapp.privatesms.feature.backup.worker.enrichDismissedDuplicatePairRecord
import com.mysmsapp.privatesms.feature.backup.worker.enrichMergedDuplicateLinkRecord
import com.mysmsapp.privatesms.feature.backup.worker.enrichRefundLinkRecord
import kotlinx.coroutines.CoroutineDispatcher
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
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class PassbookLocalMetadataBackupRestoreTest {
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
    fun ndjsonCodec_roundTripsManualCashExpensesAndTransactionAnnotations() {
        val expense =
            PassbookManualCashExpenseBackupRecord(
                id = "cash_coffee_1",
                merchantName = "Blue Tokai Coffee",
                amountPaise = 28500L,
                category = "FOOD",
                occurredAtEpochMillis = 1_765_000_000_000L,
                note = "Client meeting latte",
                tags = listOf("work", "reimbursable"),
                updatedAtEpochMillis = 1_765_000_050_000L,
                state = "POSTED_EXPENSE",
            )
        val annotation =
            PassbookTransactionAnnotationBackupRecord(
                transactionId = "txn_sms:101",
                note = "Split with Alex",
                tags = listOf("dinner", "split"),
                updatedAtEpochMillis = 1_765_000_100_000L,
                sourceMessageFingerprint = "fp-sms-101",
                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            )

        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(expense))
        writer.writeRecord(NdjsonArchiveRecord.PassbookTransactionAnnotation(annotation))
        writer.flush()

        val serialized = out.toString(StandardCharsets.UTF_8.name())
        assertTrue(serialized.contains("\"type\":\"passbook_manual_cash_expense\""))
        assertTrue(serialized.contains("\"type\":\"passbook_transaction_annotation\""))

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded.add(it) }

        assertEquals(2, decoded.size)
        assertEquals(NdjsonArchiveRecord.PassbookManualCashExpense(expense), decoded[0])
        assertEquals(NdjsonArchiveRecord.PassbookTransactionAnnotation(annotation), decoded[1])
    }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_roundTripsManualCashExpensesAndAnnotationsThroughRoomAppMetadata() =
        runBlocking {
            val now = 1_765_100_000_000L
            val expenses =
                listOf(
                    PassbookManualCashExpenseBackupRecord(
                        id = "cash_auto_1",
                        merchantName = "Auto Rickshaw",
                        amountPaise = 12000L,
                        category = "TRANSPORT",
                        occurredAtEpochMillis = now - 3_600_000L,
                        note = "Station drop",
                        tags = listOf("commute", "cash"),
                        updatedAtEpochMillis = now - 1_800_000L,
                        state = "POSTED_EXPENSE",
                    ),
                    PassbookManualCashExpenseBackupRecord(
                        id = "cash_lunch_2",
                        merchantName = "Corner Cafe",
                        amountPaise = 45000L,
                        category = "FOOD",
                        occurredAtEpochMillis = now,
                        note = "",
                        tags = emptyList(),
                        updatedAtEpochMillis = now,
                        state = "INTERNAL_TRANSFER",
                    ),
                )
            val annotations =
                listOf(
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "txn_sms:55",
                        note = "Monthly broadband bill",
                        tags = listOf("utilities", "home"),
                        updatedAtEpochMillis = now,
                    ),
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "cash_auto_1",
                        note = "Station drop",
                        tags = listOf("commute", "cash"),
                        updatedAtEpochMillis = now - 1_800_000L,
                    ),
                )

            seedPassbookLocalMetadata(sourceDb, expenses, annotations, now)

            val passphrase = "passbook-local-meta-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)

            assertEquals(2, outcome.organizationCounts.passbookManualCashExpensesRestored)
            assertEquals(2, outcome.organizationCounts.passbookTransactionAnnotationsRestored)

            val restoredExpenses =
                PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)?.metadataValue,
                )
            val restoredAnnotations =
                PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                )

            assertEquals(2, restoredExpenses.size)
            assertEquals("cash_lunch_2", restoredExpenses[0].id)
            assertEquals("INTERNAL_TRANSFER", restoredExpenses[0].state)
            assertEquals("cash_auto_1", restoredExpenses[1].id)
            assertEquals(listOf("commute", "cash"), restoredExpenses[1].tags)

            val byTxId = restoredAnnotations.associateBy { it.transactionId }
            assertEquals(2, byTxId.size)
            assertEquals("Monthly broadband bill", byTxId["txn_sms:55"]?.note)
            assertEquals(listOf("utilities", "home"), byTxId["txn_sms:55"]?.tags)
            assertEquals("Station drop", byTxId["cash_auto_1"]?.note)
        }

    @Test
    @Suppress("LongMethod")
    fun restore_isIdempotentAndPreservesNewerLocalEdits() =
        runBlocking {
            val now = 1_765_200_000_000L
            val backupExpenses =
                listOf(
                    PassbookManualCashExpenseBackupRecord(
                        id = "cash_1",
                        merchantName = "Old Local Bakery",
                        amountPaise = 15000L,
                        category = "FOOD",
                        occurredAtEpochMillis = now - 10_000L,
                        note = "Old note",
                        tags = listOf("bakery"),
                        updatedAtEpochMillis = now,
                    ),
                    PassbookManualCashExpenseBackupRecord(
                        id = "cash_2",
                        merchantName = "Newer Backup Cafe",
                        amountPaise = 22000L,
                        category = "FOOD",
                        occurredAtEpochMillis = now - 5_000L,
                        note = "Updated in backup",
                        tags = listOf("coffee"),
                        updatedAtEpochMillis = now + 50_000L,
                    ),
                )
            val backupAnnotations =
                listOf(
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "txn_sms:77",
                        note = "Older backup note",
                        tags = listOf("old"),
                        updatedAtEpochMillis = now,
                    ),
                )
            seedPassbookLocalMetadata(sourceDb, backupExpenses, backupAnnotations, now)

            val localNewerExpenses =
                listOf(
                    PassbookManualCashExpenseBackupRecord(
                        id = "cash_1",
                        merchantName = "Edited Locally Bakery",
                        amountPaise = 17500L,
                        category = "FOOD",
                        occurredAtEpochMillis = now - 10_000L,
                        note = "Newer local note",
                        tags = listOf("local"),
                        updatedAtEpochMillis = now + 100_000L,
                    ),
                    PassbookManualCashExpenseBackupRecord(
                        id = "cash_2",
                        merchantName = "Stale Local Cafe",
                        amountPaise = 20000L,
                        category = "FOOD",
                        occurredAtEpochMillis = now - 5_000L,
                        note = "Stale note",
                        tags = listOf("stale"),
                        updatedAtEpochMillis = now,
                    ),
                )
            val localNewerAnnotations =
                listOf(
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "txn_sms:77",
                        note = "Newer local annotation",
                        tags = listOf("keepme"),
                        updatedAtEpochMillis = now + 90_000L,
                    ),
                )
            seedPassbookLocalMetadata(targetDb, localNewerExpenses, localNewerAnnotations, now)

            val passphrase = "dedup-passbook-passphrase!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val firstOutcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(1, firstOutcome.organizationCounts.passbookManualCashExpensesRestored)
            assertEquals(0, firstOutcome.organizationCounts.passbookTransactionAnnotationsRestored)

            val restoredExpenses =
                PassbookLocalMetadataJsonCodec
                    .decodeManualCashExpenses(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)?.metadataValue,
                    ).associateBy { it.id }
            assertEquals("Edited Locally Bakery", restoredExpenses["cash_1"]?.merchantName)
            assertEquals(17500L, restoredExpenses["cash_1"]?.amountPaise)
            assertEquals("Newer Backup Cafe", restoredExpenses["cash_2"]?.merchantName)
            assertEquals(22000L, restoredExpenses["cash_2"]?.amountPaise)

            val restoredAnnotations =
                PassbookLocalMetadataJsonCodec
                    .decodeTransactionAnnotations(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                    ).associateBy { it.transactionId }
            assertEquals("Newer local annotation", restoredAnnotations["txn_sms:77"]?.note)

            // Re-restoring the exact same archive must be idempotent (0 newly restored)
            val secondOutcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(0, secondOutcome.organizationCounts.passbookManualCashExpensesRestored)
            assertEquals(0, secondOutcome.organizationCounts.passbookTransactionAnnotationsRestored)
        }

    @Test
    fun restore_relinksSmsAnnotationTransactionIdAcrossDevicesAndPreservesCashIds() =
        runBlocking {
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )

            val restoredCount =
                restoreStore.restorePassbookTransactionAnnotationsBatch(
                    annotations =
                        listOf(
                            PassbookTransactionAnnotationBackupRecord(
                                transactionId = "txn_sms:101",
                                note = "Flight booking",
                                tags = listOf("#travel", "Travel", "work"),
                                updatedAtEpochMillis = 1_765_300_000_000L,
                                sourceMessageFingerprint = "fp-sms-101",
                                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                            ),
                            PassbookTransactionAnnotationBackupRecord(
                                transactionId = "cash_taxi_9",
                                note = "Airport cab",
                                tags = listOf("travel"),
                                updatedAtEpochMillis = 1_765_300_000_500L,
                                sourceMessageFingerprint = null,
                                protocol = null,
                            ),
                        ),
                    resolveSmsProviderId = { fp -> if (fp == "fp-sms-101") 909L else null },
                )

            assertEquals(2, restoredCount)
            val restored =
                PassbookLocalMetadataJsonCodec
                    .decodeTransactionAnnotations(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                    ).associateBy { it.transactionId }

            assertNotNull(restored["txn_sms:909"])
            assertEquals("Flight booking", restored["txn_sms:909"]?.note)
            assertEquals(listOf("travel", "work"), restored["txn_sms:909"]?.tags)
            assertNotNull(restored["cash_taxi_9"])
            assertEquals("Airport cab", restored["cash_taxi_9"]?.note)
        }

    @Test
    @Suppress("LongMethod")
    fun restore_olderArchiveWithoutPassbookLocalMetadata_remainsBackwardCompatible() =
        runBlocking {
            val now = 1_765_400_000_000L
            val existingLocalExpense =
                PassbookManualCashExpenseBackupRecord(
                    id = "cash_existing",
                    merchantName = "Existing Cash",
                    amountPaise = 5000L,
                    occurredAtEpochMillis = now,
                    note = "Keep me",
                    tags = listOf("local"),
                    updatedAtEpochMillis = now,
                )
            seedPassbookLocalMetadata(targetDb, listOf(existingLocalExpense), emptyList(), now)
            seedPassbookRefundLinks(
                db = targetDb,
                refundLinks =
                    listOf(
                        PassbookRefundLinkWireRecord(
                            refundTransactionId = "txn_sms:existing_refund",
                            debitTransactionId = "manual_cash_existing",
                            appliedAmountPaise = 7500L,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                now = now,
            )

            val passphrase = "legacy-archive-passphrase!".toCharArray()
            val backupId = UUID.randomUUID()
            val archiveFile = tempFolder.newFile("legacy_no_local_passbook_meta.psmsbak")
            val artifactStore = fileArtifactStore(archiveFile)
            StreamingBackupEngine().createAndVerifyBackup(
                destinationStore = artifactStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = backupId.toString(),
                        createdAtEpochMs = now,
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.Sms(
                        record =
                            SmsMessageRecord(
                                address = "+15550001111",
                                body = "Legacy backup SMS",
                                timestampEpochMs = now,
                                smsType = 1,
                                isRead = true,
                                simSlot = 1,
                                isStarred = false,
                                category = "Personal",
                            ),
                    ),
                )
                writer.flush()
            }

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(0, outcome.organizationCounts.passbookManualCashExpensesRestored)
            assertEquals(0, outcome.organizationCounts.passbookTransactionAnnotationsRestored)
            assertEquals(0, outcome.organizationCounts.passbookRefundLinksRestored)

            val remainingExpenses =
                PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)?.metadataValue,
                )
            assertEquals(1, remainingExpenses.size)
            assertEquals("cash_existing", remainingExpenses.single().id)

            val remainingRefundLinks =
                PassbookLocalMetadataJsonCodec.decodeRefundLinks(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS)?.metadataValue,
                )
            assertEquals(1, remainingRefundLinks.size)
            assertEquals("txn_sms:existing_refund", remainingRefundLinks.single().refundTransactionId)
        }

    @Test
    fun ndjsonCodec_roundTripsHiddenAccountsAndAccountNicknames() {
        val hiddenAccount = PassbookHiddenAccountBackupRecord(accountId = "hdfc:1234")
        val nickname = PassbookAccountNicknameBackupRecord(accountId = "hdfc:1234", nickname = "Salary Account")

        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.PassbookHiddenAccount(hiddenAccount))
        writer.writeRecord(NdjsonArchiveRecord.PassbookAccountNickname(nickname))
        writer.flush()

        val serialized = out.toString(StandardCharsets.UTF_8.name())
        assertTrue(serialized.contains("\"type\":\"passbook_hidden_account\""))
        assertTrue(serialized.contains("\"type\":\"passbook_account_nickname\""))

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded.add(it) }

        assertEquals(2, decoded.size)
        assertEquals(NdjsonArchiveRecord.PassbookHiddenAccount(hiddenAccount), decoded[0])
        assertEquals(NdjsonArchiveRecord.PassbookAccountNickname(nickname), decoded[1])
    }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_roundTripsHiddenAccountsAndAccountNicknamesWithMergeOverwriteAndBackwardCompat() =
        runBlocking {
            val now = 1_765_500_000_000L
            seedPassbookAccountMetadata(
                db = sourceDb,
                hiddenAccountIds = setOf("hdfc:1111", "icici:2222"),
                accountNicknames =
                    mapOf(
                        "hdfc:1111" to "Backup Salary",
                        "sbi:3333" to "Backup Savings",
                    ),
                now = now,
            )

            // Seed targetDb with existing local hidden account and conflicting nickname
            seedPassbookAccountMetadata(
                db = targetDb,
                hiddenAccountIds = setOf("axis:9999"),
                accountNicknames =
                    mapOf(
                        "hdfc:1111" to "Local Salary",
                        "axis:9999" to "Local Axis",
                    ),
                now = now,
            )

            val passphrase = "passbook-accounts-meta-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            // 1. KEEP_EXISTING: merges hidden accounts (union), preserves existing nickname, adds missing nickname
            val keepOutcome =
                restoreArchiveToTargetDb(
                    archiveFile = archiveFile,
                    passphrase = passphrase,
                    db = targetDb,
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                )
            assertEquals(2, keepOutcome.organizationCounts.passbookHiddenAccountsRestored)
            assertEquals(1, keepOutcome.organizationCounts.passbookAccountNicknamesRestored)

            val hiddenAfterKeep =
                PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS)?.metadataValue,
                )
            val nicknamesAfterKeep =
                PassbookLocalMetadataJsonCodec.decodeAccountNicknames(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES)?.metadataValue,
                )
            assertEquals(setOf("axis:9999", "hdfc:1111", "icici:2222"), hiddenAfterKeep)
            assertEquals(
                mapOf(
                    "axis:9999" to "Local Axis",
                    "hdfc:1111" to "Local Salary",
                    "sbi:3333" to "Backup Savings",
                ),
                nicknamesAfterKeep,
            )

            // 2. Re-restoring with KEEP_EXISTING is idempotent (0 newly restored)
            val idempotentOutcome =
                restoreArchiveToTargetDb(
                    archiveFile = archiveFile,
                    passphrase = passphrase,
                    db = targetDb,
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                )
            assertEquals(0, idempotentOutcome.organizationCounts.passbookHiddenAccountsRestored)
            assertEquals(0, idempotentOutcome.organizationCounts.passbookAccountNicknamesRestored)

            // 3. OVERWRITE_CONFIRMED: overwrites conflicting nickname while preserving unrelated local nicknames
            val overwriteOutcome =
                restoreArchiveToTargetDb(
                    archiveFile = archiveFile,
                    passphrase = passphrase,
                    db = targetDb,
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                )
            assertEquals(0, overwriteOutcome.organizationCounts.passbookHiddenAccountsRestored)
            assertEquals(1, overwriteOutcome.organizationCounts.passbookAccountNicknamesRestored)

            val nicknamesAfterOverwrite =
                PassbookLocalMetadataJsonCodec.decodeAccountNicknames(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES)?.metadataValue,
                )
            assertEquals(
                mapOf(
                    "axis:9999" to "Local Axis",
                    "hdfc:1111" to "Backup Salary",
                    "sbi:3333" to "Backup Savings",
                ),
                nicknamesAfterOverwrite,
            )
        }

    @Test
    fun ndjsonCodec_roundTripsAnnotationSpendFieldsLegacyAnnotationsAndRefundLinks() {
        val spendAnnotation =
            PassbookTransactionAnnotationBackupRecord(
                transactionId = "txn_sms:201",
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = 1_765_600_000_000L,
                sourceMessageFingerprint = "fp-sms-201",
                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                excludedFromSpend = false,
                personalSharePaise = 42500L,
            )
        val refundLink =
            PassbookRefundLinkBackupRecord(
                refundTransactionId = "txn_sms:301",
                debitTransactionId = "txn_sms:201",
                appliedAmountPaise = 20000L,
                updatedAtEpochMillis = 1_765_600_100_000L,
                refundSourceMessageFingerprint = "fp-sms-301",
                refundProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                debitSourceMessageFingerprint = "fp-sms-201",
                debitProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            )

        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.PassbookTransactionAnnotation(spendAnnotation))
        writer.writeRecord(NdjsonArchiveRecord.PassbookRefundLink(refundLink))
        writer.flush()

        val serialized = out.toString(StandardCharsets.UTF_8.name())
        assertTrue(serialized.contains("\"type\":\"passbook_refund_link\""))
        assertTrue(serialized.contains("\"personalSharePaise\":42500"))

        val legacyAnnotationLine =
            """{"type":"passbook_transaction_annotation","record":{"transactionId":"txn_sms:99",""" +
                """"note":"Legacy note","tags":["food"],"updatedAtEpochMillis":1765600000000}}""" +
                "\n"
        val combinedBytes = out.toByteArray() + legacyAnnotationLine.toByteArray(StandardCharsets.UTF_8)

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(combinedBytes)) { decoded.add(it) }

        assertEquals(3, decoded.size)
        assertEquals(NdjsonArchiveRecord.PassbookTransactionAnnotation(spendAnnotation), decoded[0])
        assertEquals(NdjsonArchiveRecord.PassbookRefundLink(refundLink), decoded[1])

        val decodedLegacy = (decoded[2] as NdjsonArchiveRecord.PassbookTransactionAnnotation).record
        assertEquals("txn_sms:99", decodedLegacy.transactionId)
        assertEquals("Legacy note", decodedLegacy.note)
        assertFalse(decodedLegacy.excludedFromSpend)
        assertNull(decodedLegacy.personalSharePaise)
    }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_preservesExclusionOnlySplitOnlyAndMutualExclusionAnnotations() =
        runBlocking {
            val now = 1_765_700_000_000L
            val annotations =
                listOf(
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "txn_sms:11",
                        note = "",
                        tags = emptyList(),
                        updatedAtEpochMillis = now,
                        excludedFromSpend = true,
                        personalSharePaise = null,
                    ),
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "txn_sms:12",
                        note = "",
                        tags = emptyList(),
                        updatedAtEpochMillis = now + 1_000L,
                        excludedFromSpend = false,
                        personalSharePaise = 35000L,
                    ),
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = "txn_sms:13",
                        note = "Work lunch",
                        tags = listOf("office"),
                        updatedAtEpochMillis = now + 2_000L,
                        excludedFromSpend = false,
                        personalSharePaise = 12500L,
                    ),
                )
            seedPassbookLocalMetadata(sourceDb, emptyList(), annotations, now)

            val passphrase = "spend-fields-roundtrip!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(3, outcome.organizationCounts.passbookTransactionAnnotationsRestored)

            val restored =
                PassbookLocalMetadataJsonCodec
                    .decodeTransactionAnnotations(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                    ).associateBy { it.transactionId }

            assertEquals(3, restored.size)
            assertTrue(restored.getValue("txn_sms:11").excludedFromSpend)
            assertNull(restored.getValue("txn_sms:11").personalSharePaise)

            assertFalse(restored.getValue("txn_sms:12").excludedFromSpend)
            assertEquals(35000L, restored.getValue("txn_sms:12").personalSharePaise)

            assertFalse(restored.getValue("txn_sms:13").excludedFromSpend)
            assertEquals(12500L, restored.getValue("txn_sms:13").personalSharePaise)
            assertEquals("Work lunch", restored.getValue("txn_sms:13").note)

            // Mutual exclusion & non-positive share sanitization on direct restore
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val directRestored =
                restoreStore.restorePassbookTransactionAnnotationsBatch(
                    annotations =
                        listOf(
                            PassbookTransactionAnnotationBackupRecord(
                                transactionId = "txn_sms:14",
                                note = "",
                                tags = emptyList(),
                                updatedAtEpochMillis = now + 3_000L,
                                excludedFromSpend = true,
                                personalSharePaise = 50000L,
                            ),
                            PassbookTransactionAnnotationBackupRecord(
                                transactionId = "txn_sms:15",
                                note = "",
                                tags = emptyList(),
                                updatedAtEpochMillis = now + 4_000L,
                                excludedFromSpend = false,
                                personalSharePaise = 0L,
                            ),
                        ),
                )
            assertEquals(1, directRestored)
            val afterDirect =
                PassbookLocalMetadataJsonCodec
                    .decodeTransactionAnnotations(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                    ).associateBy { it.transactionId }
            assertTrue(afterDirect.getValue("txn_sms:14").excludedFromSpend)
            assertNull(afterDirect.getValue("txn_sms:14").personalSharePaise)
            assertNull(afterDirect["txn_sms:15"])
        }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_roundTripsCategorySplitsInEncryptedArchiveAndLegacyRecords() =
        runBlocking {
            val now = 1_765_750_000_000L
            val splitAnnotation =
                PassbookTransactionAnnotationBackupRecord(
                    transactionId = "txn_sms:88",
                    note = "Target run",
                    tags = listOf("weekly"),
                    updatedAtEpochMillis = now,
                    excludedFromSpend = false,
                    personalSharePaise = null,
                    categorySplits =
                        listOf(
                            PassbookCategorySplitBackupRecord(
                                categoryKey = "builtin:GROCERIES",
                                amountPaise = 65000L,
                                note = "Produce",
                            ),
                            PassbookCategorySplitBackupRecord(
                                categoryKey = "custom:household",
                                amountPaise = 35000L,
                                note = "Detergent",
                            ),
                        ),
                )
            val splitOnlyAnnotation =
                PassbookTransactionAnnotationBackupRecord(
                    transactionId = "txn_sms:89",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = now + 500L,
                    categorySplits =
                        listOf(
                            PassbookCategorySplitBackupRecord(
                                categoryKey = "builtin:FOOD",
                                amountPaise = 20000L,
                            ),
                            PassbookCategorySplitBackupRecord(
                                categoryKey = "builtin:ENTERTAINMENT",
                                amountPaise = 30000L,
                            ),
                        ),
                )
            seedPassbookLocalMetadata(sourceDb, emptyList(), listOf(splitAnnotation, splitOnlyAnnotation), now)

            val passphrase = "category-splits-roundtrip!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(2, outcome.organizationCounts.passbookTransactionAnnotationsRestored)

            val restored =
                PassbookLocalMetadataJsonCodec
                    .decodeTransactionAnnotations(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                    ).associateBy { it.transactionId }

            assertEquals(2, restored.size)
            val restored88 = restored.getValue("txn_sms:88")
            assertEquals("Target run", restored88.note)
            assertEquals(2, restored88.categorySplits.size)
            assertEquals("builtin:GROCERIES", restored88.categorySplits[0].categoryKey)
            assertEquals(65000L, restored88.categorySplits[0].amountPaise)
            assertEquals("Produce", restored88.categorySplits[0].note)
            assertEquals("custom:household", restored88.categorySplits[1].categoryKey)
            assertEquals(35000L, restored88.categorySplits[1].amountPaise)
            assertEquals("Detergent", restored88.categorySplits[1].note)

            val restored89 = restored.getValue("txn_sms:89")
            assertEquals(2, restored89.categorySplits.size)
            assertEquals(20000L, restored89.categorySplits[0].amountPaise)
            assertEquals(30000L, restored89.categorySplits[1].amountPaise)

            // Legacy NDJSON annotation line without categorySplits decodes with emptyList()
            val legacyLine =
                """{"type":"passbook_transaction_annotation","record":{"transactionId":"txn_sms:91",""" +
                    """"note":"Legacy","tags":[],"updatedAtEpochMillis":1765750000000}}""" + "\n"
            val decodedLegacy = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(
                ByteArrayInputStream(legacyLine.toByteArray(StandardCharsets.UTF_8)),
            ) { decodedLegacy.add(it) }
            val record = (decodedLegacy.single() as NdjsonArchiveRecord.PassbookTransactionAnnotation).record
            assertTrue(record.categorySplits.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_roundTripsRefundLinksWithLwwIdempotencyAndPreviewCounts() =
        runBlocking {
            val now = 1_765_800_000_000L
            val backupLinks =
                listOf(
                    PassbookRefundLinkWireRecord(
                        refundTransactionId = "txn_sms:501",
                        debitTransactionId = "txn_sms:401",
                        appliedAmountPaise = 15000L,
                        updatedAtEpochMillis = now,
                    ),
                    PassbookRefundLinkWireRecord(
                        refundTransactionId = "txn_sms:502",
                        debitTransactionId = "manual_cash_88",
                        appliedAmountPaise = 25000L,
                        updatedAtEpochMillis = now + 50_000L,
                    ),
                )
            seedPassbookRefundLinks(sourceDb, backupLinks, now)

            // Seed targetDb with one newer local link and one stale local link
            seedPassbookRefundLinks(
                db = targetDb,
                refundLinks =
                    listOf(
                        PassbookRefundLinkWireRecord(
                            refundTransactionId = "txn_sms:501",
                            debitTransactionId = "txn_sms:401",
                            appliedAmountPaise = 18000L,
                            updatedAtEpochMillis = now + 100_000L,
                        ),
                        PassbookRefundLinkWireRecord(
                            refundTransactionId = "txn_sms:502",
                            debitTransactionId = "manual_cash_88",
                            appliedAmountPaise = 10000L,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                now = now,
            )

            val passphrase = "refund-links-lww-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            // Verify Pass 1 preview counts refund links under financeCount
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val previewManager =
                BackupRestoreManager(
                    store =
                        PersistentSmsRestoreStore(
                            context = application,
                            databaseProvider = Provider { targetDb },
                            smsRoleController = AlwaysDefaultSmsRoleController,
                            logger = PrivacySafeLogger(),
                            dispatcherProvider = dispatcherProvider,
                        ),
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val previewOutcome =
                previewManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady
            assertEquals(2, previewOutcome.preview.financeCount)
            previewOutcome.pendingSession?.close()

            val firstOutcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(1, firstOutcome.organizationCounts.passbookRefundLinksRestored)
            assertEquals(1, firstOutcome.organizationCounts.totalItems)

            val restoredLinks =
                PassbookLocalMetadataJsonCodec
                    .decodeRefundLinks(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS)?.metadataValue,
                    ).associateBy { it.refundTransactionId }
            assertEquals(2, restoredLinks.size)
            // Newer local link wins
            assertEquals(18000L, restoredLinks.getValue("txn_sms:501").appliedAmountPaise)
            // Newer backup link wins
            assertEquals(25000L, restoredLinks.getValue("txn_sms:502").appliedAmountPaise)
            assertEquals("manual_cash_88", restoredLinks.getValue("txn_sms:502").debitTransactionId)

            // Re-restore is idempotent
            val secondOutcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(0, secondOutcome.organizationCounts.passbookRefundLinksRestored)
        }

    @Test
    @Suppress("LongMethod")
    fun enrichAndRestoreRefundLinks_relinksDualSmsEndpointsPreservesManualCashAndRejectsInvalid() =
        runBlocking {
            val smsFingerprints =
                mapOf(
                    101L to "fp-refund-sms-101",
                    202L to "fp-debit-sms-202",
                    103L to "fp-refund-sms-103",
                )
            val smsToSms =
                enrichRefundLinkRecord(
                    refundLink =
                        PassbookRefundLinkBackupRecord(
                            refundTransactionId = "txn_sms:101",
                            debitTransactionId = "txn_sms:202",
                            appliedAmountPaise = 49900L,
                            updatedAtEpochMillis = 1_765_900_000_000L,
                        ),
                    smsFingerprintsByProviderId = smsFingerprints,
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            assertEquals("fp-refund-sms-101", smsToSms.refundSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, smsToSms.refundProtocol)
            assertEquals("fp-debit-sms-202", smsToSms.debitSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, smsToSms.debitProtocol)

            val smsToManualCash =
                enrichRefundLinkRecord(
                    refundLink =
                        PassbookRefundLinkBackupRecord(
                            refundTransactionId = "txn_sms:103",
                            debitTransactionId = "manual_cash_42",
                            appliedAmountPaise = 12000L,
                            updatedAtEpochMillis = 1_765_900_001_000L,
                        ),
                    smsFingerprintsByProviderId = smsFingerprints,
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            assertEquals("fp-refund-sms-103", smsToManualCash.refundSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, smsToManualCash.refundProtocol)
            assertNull(smsToManualCash.debitSourceMessageFingerprint)
            assertNull(smsToManualCash.debitProtocol)

            val invalidLinks =
                listOf(
                    // Blank refund ID
                    PassbookRefundLinkBackupRecord("", "manual_cash_1", 1000L, 1_765_900_002_000L),
                    // Blank debit ID
                    PassbookRefundLinkBackupRecord("txn_sms:101", "   ", 1000L, 1_765_900_003_000L),
                    // Self-link
                    PassbookRefundLinkBackupRecord("txn_sms:101", "txn_sms:101", 1000L, 1_765_900_004_000L),
                    // Non-positive amount
                    PassbookRefundLinkBackupRecord("txn_sms:101", "manual_cash_1", 0L, 1_765_900_005_000L),
                    // Unresolved refund SMS endpoint
                    PassbookRefundLinkBackupRecord(
                        refundTransactionId = "txn_sms:777",
                        debitTransactionId = "manual_cash_1",
                        appliedAmountPaise = 5000L,
                        updatedAtEpochMillis = 1_765_900_006_000L,
                        refundSourceMessageFingerprint = "fp-missing-refund",
                        refundProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                    // Unresolved debit SMS endpoint
                    PassbookRefundLinkBackupRecord(
                        refundTransactionId = "txn_sms:101",
                        debitTransactionId = "txn_sms:888",
                        appliedAmountPaise = 5000L,
                        updatedAtEpochMillis = 1_765_900_007_000L,
                        refundSourceMessageFingerprint = "fp-refund-sms-101",
                        refundProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                        debitSourceMessageFingerprint = "fp-missing-debit",
                        debitProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                )

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val newDeviceLookup =
                mapOf(
                    "fp-refund-sms-101" to 901L,
                    "fp-debit-sms-202" to 902L,
                    "fp-refund-sms-103" to 903L,
                )
            val restoredCount =
                restoreStore.restorePassbookRefundLinksBatch(
                    refundLinks = listOf(smsToSms, smsToManualCash) + invalidLinks,
                    resolveSmsProviderId = { fp -> newDeviceLookup[fp] },
                )

            assertEquals(2, restoredCount)
            val restored =
                PassbookLocalMetadataJsonCodec
                    .decodeRefundLinks(
                        targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS)?.metadataValue,
                    ).associateBy { it.refundTransactionId }
            assertEquals(2, restored.size)
            assertEquals("txn_sms:902", restored.getValue("txn_sms:901").debitTransactionId)
            assertEquals(49900L, restored.getValue("txn_sms:901").appliedAmountPaise)
            assertEquals("manual_cash_42", restored.getValue("txn_sms:903").debitTransactionId)
            assertEquals(12000L, restored.getValue("txn_sms:903").appliedAmountPaise)
        }

    @Test
    fun restore_withIncludeFinanceFalse_skipsAnnotationSpendFieldsAndRefundLinks() =
        runBlocking {
            val now = 1_765_950_000_000L
            seedPassbookLocalMetadata(
                db = sourceDb,
                expenses = emptyList(),
                annotations =
                    listOf(
                        PassbookTransactionAnnotationBackupRecord(
                            transactionId = "txn_sms:601",
                            excludedFromSpend = true,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                now = now,
            )
            seedPassbookRefundLinks(
                db = sourceDb,
                refundLinks =
                    listOf(
                        PassbookRefundLinkWireRecord(
                            refundTransactionId = "txn_sms:602",
                            debitTransactionId = "manual_cash_99",
                            appliedAmountPaise = 9900L,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                now = now,
            )

            val passphrase = "skip-finance-gate-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome =
                restoreArchiveToTargetDb(
                    archiveFile = archiveFile,
                    passphrase = passphrase,
                    db = targetDb,
                    contentSelection = RestoreContentSelection(includeFinance = false),
                )
            assertEquals(0, outcome.organizationCounts.passbookTransactionAnnotationsRestored)
            assertEquals(0, outcome.organizationCounts.passbookRefundLinksRestored)
            assertNull(targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS))
            assertNull(targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS))
        }

    @Test
    fun ndjsonCodec_roundTripsMergedDuplicateLinksAndDismissedDuplicatePairs() {
        val mergedLink =
            PassbookMergedDuplicateLinkBackupRecord(
                keptTransactionId = "txn_sms:101",
                droppedTransactionId = "txn_sms:202",
                mergedAtEpochMillis = 1_765_900_000_000L,
                keptSourceMessageFingerprint = "fp-kept-101",
                keptProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                droppedSourceMessageFingerprint = "fp-dropped-202",
                droppedProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            )
        val dismissedPair =
            PassbookDismissedDuplicatePairBackupRecord(
                firstTransactionId = "manual_cash_12",
                secondTransactionId = "txn_sms:303",
                firstSourceMessageFingerprint = null,
                firstProtocol = null,
                secondSourceMessageFingerprint = "fp-dismissed-303",
                secondProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            )
        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.PassbookMergedDuplicateLink(mergedLink))
        writer.writeRecord(NdjsonArchiveRecord.PassbookDismissedDuplicatePair(dismissedPair))
        writer.flush()

        val serialized = out.toString(StandardCharsets.UTF_8.name())
        assertTrue(serialized.contains("\"type\":\"passbook_merged_duplicate_link\""))
        assertTrue(serialized.contains("\"type\":\"passbook_dismissed_duplicate_pair\""))

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { record ->
            decoded.add(record)
        }
        assertEquals(2, decoded.size)
        assertEquals(NdjsonArchiveRecord.PassbookMergedDuplicateLink(mergedLink), decoded[0])
        assertEquals(NdjsonArchiveRecord.PassbookDismissedDuplicatePair(dismissedPair), decoded[1])
    }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_roundTripsDuplicateMergesAndDismissedPairsWithTimestampMergeUnionAndPreviewCounts() =
        runBlocking {
            val now = 1_765_850_000_000L
            seedPassbookMergedDuplicateLinks(
                db = sourceDb,
                links =
                    listOf(
                        PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn_sms:501",
                            droppedTransactionId = "txn_sms:401",
                            mergedAtEpochMillis = now,
                        ),
                        PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn_sms:502",
                            droppedTransactionId = "manual_cash_88",
                            mergedAtEpochMillis = now + 50_000L,
                        ),
                    ),
                now = now,
            )
            seedPassbookDismissedDuplicatePairs(
                db = sourceDb,
                pairKeys =
                    setOf(
                        PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("txn_sms:701", "txn_sms:702"),
                        PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("manual_cash_11", "txn_sms:703"),
                    ),
                now = now,
            )

            // Target has one newer local merge for txn_sms:401, one older local merge for manual_cash_88,
            // and one overlapping + one distinct dismissed pair.
            seedPassbookMergedDuplicateLinks(
                db = targetDb,
                links =
                    listOf(
                        PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn_sms:999",
                            droppedTransactionId = "txn_sms:401",
                            mergedAtEpochMillis = now + 100_000L,
                        ),
                        PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn_sms:111",
                            droppedTransactionId = "manual_cash_88",
                            mergedAtEpochMillis = now,
                        ),
                    ),
                now = now,
            )
            seedPassbookDismissedDuplicatePairs(
                db = targetDb,
                pairKeys =
                    setOf(
                        PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("txn_sms:701", "txn_sms:702"),
                        PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("txn_sms:800", "txn_sms:801"),
                    ),
                now = now,
            )

            val passphrase = "dup-merge-roundtrip-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val previewManager =
                BackupRestoreManager(
                    store =
                        PersistentSmsRestoreStore(
                            context = application,
                            databaseProvider = Provider { targetDb },
                            smsRoleController = AlwaysDefaultSmsRoleController,
                            logger = PrivacySafeLogger(),
                            dispatcherProvider = dispatcherProvider,
                        ),
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val previewOutcome =
                previewManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady
            assertEquals(4, previewOutcome.preview.financeCount)
            previewOutcome.pendingSession?.close()

            val firstOutcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(1, firstOutcome.organizationCounts.passbookMergedDuplicateLinksRestored)
            assertEquals(1, firstOutcome.organizationCounts.passbookDismissedDuplicatePairsRestored)
            assertEquals(2, firstOutcome.organizationCounts.totalItems)

            val restoredLinks =
                PassbookLocalMetadataJsonCodec
                    .decodeMergedDuplicateLinks(
                        targetDb
                            .appMetadataDao()
                            .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS)
                            ?.metadataValue,
                    ).associateBy { it.droppedTransactionId }
            assertEquals(2, restoredLinks.size)
            // Newer local merge wins for txn_sms:401
            assertEquals("txn_sms:999", restoredLinks.getValue("txn_sms:401").keptTransactionId)
            // Newer backup merge wins for manual_cash_88
            assertEquals("txn_sms:502", restoredLinks.getValue("manual_cash_88").keptTransactionId)

            val restoredDismissed =
                PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(
                    targetDb
                        .appMetadataDao()
                        .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS)
                        ?.metadataValue,
                )
            assertEquals(
                setOf(
                    PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("txn_sms:701", "txn_sms:702"),
                    PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("manual_cash_11", "txn_sms:703"),
                    PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("txn_sms:800", "txn_sms:801"),
                ),
                restoredDismissed,
            )

            // Re-restore is idempotent
            val secondOutcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(0, secondOutcome.organizationCounts.passbookMergedDuplicateLinksRestored)
            assertEquals(0, secondOutcome.organizationCounts.passbookDismissedDuplicatePairsRestored)
        }

    @Test
    @Suppress("LongMethod")
    fun enrichAndRestoreDuplicateMetadata_relinksDualSmsEndpointsPreservesManualCashAndRejectsInvalid() =
        runBlocking {
            val smsFingerprints =
                mapOf(
                    101L to "fp-kept-sms-101",
                    202L to "fp-dropped-sms-202",
                    103L to "fp-kept-sms-103",
                    301L to "fp-dismiss-sms-301",
                    302L to "fp-dismiss-sms-302",
                )
            val smsToSmsMerge =
                enrichMergedDuplicateLinkRecord(
                    mergedLink =
                        PassbookMergedDuplicateLinkBackupRecord(
                            keptTransactionId = "txn_sms:101",
                            droppedTransactionId = "txn_sms:202",
                            mergedAtEpochMillis = 1_765_900_000_000L,
                        ),
                    smsFingerprintsByProviderId = smsFingerprints,
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            assertEquals("fp-kept-sms-101", smsToSmsMerge.keptSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, smsToSmsMerge.keptProtocol)
            assertEquals("fp-dropped-sms-202", smsToSmsMerge.droppedSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, smsToSmsMerge.droppedProtocol)

            val smsToManualCashMerge =
                enrichMergedDuplicateLinkRecord(
                    mergedLink =
                        PassbookMergedDuplicateLinkBackupRecord(
                            keptTransactionId = "txn_sms:103",
                            droppedTransactionId = "manual_cash_42",
                            mergedAtEpochMillis = 1_765_900_001_000L,
                        ),
                    smsFingerprintsByProviderId = smsFingerprints,
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            assertEquals("fp-kept-sms-103", smsToManualCashMerge.keptSourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, smsToManualCashMerge.keptProtocol)
            assertNull(smsToManualCashMerge.droppedSourceMessageFingerprint)
            assertNull(smsToManualCashMerge.droppedProtocol)

            val smsToSmsDismissed =
                enrichDismissedDuplicatePairRecord(
                    dismissedPair =
                        PassbookDismissedDuplicatePairBackupRecord(
                            firstTransactionId = "txn_sms:301",
                            secondTransactionId = "txn_sms:302",
                        ),
                    smsFingerprintsByProviderId = smsFingerprints,
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            val manualToSmsDismissed =
                enrichDismissedDuplicatePairRecord(
                    dismissedPair =
                        PassbookDismissedDuplicatePairBackupRecord(
                            firstTransactionId = "manual_cash_99",
                            secondTransactionId = "txn_sms:301",
                        ),
                    smsFingerprintsByProviderId = smsFingerprints,
                    mmsFingerprintsByProviderId = emptyMap(),
                )

            val invalidMerges =
                listOf(
                    PassbookMergedDuplicateLinkBackupRecord("", "manual_cash_1", 1_000L),
                    PassbookMergedDuplicateLinkBackupRecord("txn_sms:101", "   ", 1_000L),
                    PassbookMergedDuplicateLinkBackupRecord("txn_sms:101", "txn_sms:101", 1_000L),
                    PassbookMergedDuplicateLinkBackupRecord(
                        keptTransactionId = "txn_sms:777",
                        droppedTransactionId = "manual_cash_1",
                        mergedAtEpochMillis = 1_000L,
                        keptSourceMessageFingerprint = "fp-missing-kept",
                        keptProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                    PassbookMergedDuplicateLinkBackupRecord(
                        keptTransactionId = "txn_sms:101",
                        droppedTransactionId = "txn_sms:888",
                        mergedAtEpochMillis = 1_000L,
                        keptSourceMessageFingerprint = "fp-kept-sms-101",
                        keptProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                        droppedSourceMessageFingerprint = "fp-missing-dropped",
                        droppedProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                )
            val invalidDismissed =
                listOf(
                    PassbookDismissedDuplicatePairBackupRecord("", "manual_cash_1"),
                    PassbookDismissedDuplicatePairBackupRecord("txn_sms:301", "txn_sms:301"),
                    PassbookDismissedDuplicatePairBackupRecord(
                        firstTransactionId = "txn_sms:301",
                        secondTransactionId = "txn_sms:999",
                        firstSourceMessageFingerprint = "fp-dismiss-sms-301",
                        firstProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                        secondSourceMessageFingerprint = "fp-missing-second",
                        secondProtocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                )

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val newDeviceLookup =
                mapOf(
                    "fp-kept-sms-101" to 901L,
                    "fp-dropped-sms-202" to 902L,
                    "fp-kept-sms-103" to 903L,
                    // Intentionally reverse ordering on new device so canonical a|b recomputation is exercised
                    "fp-dismiss-sms-301" to 950L,
                    "fp-dismiss-sms-302" to 910L,
                )

            val restoredMergesCount =
                restoreStore.restorePassbookMergedDuplicateLinksBatch(
                    mergedLinks = listOf(smsToSmsMerge, smsToManualCashMerge) + invalidMerges,
                    resolveSmsProviderId = { fp -> newDeviceLookup[fp] },
                )
            val restoredDismissedCount =
                restoreStore.restorePassbookDismissedDuplicatePairsBatch(
                    dismissedPairs = listOf(smsToSmsDismissed, manualToSmsDismissed) + invalidDismissed,
                    resolveSmsProviderId = { fp -> newDeviceLookup[fp] },
                )

            assertEquals(2, restoredMergesCount)
            assertEquals(2, restoredDismissedCount)

            val restoredMerges =
                PassbookLocalMetadataJsonCodec
                    .decodeMergedDuplicateLinks(
                        targetDb
                            .appMetadataDao()
                            .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS)
                            ?.metadataValue,
                    ).associateBy { it.droppedTransactionId }
            assertEquals(2, restoredMerges.size)
            assertEquals("txn_sms:901", restoredMerges.getValue("txn_sms:902").keptTransactionId)
            assertEquals("txn_sms:903", restoredMerges.getValue("manual_cash_42").keptTransactionId)

            val restoredDismissed =
                PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(
                    targetDb
                        .appMetadataDao()
                        .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS)
                        ?.metadataValue,
                )
            assertEquals(
                setOf("txn_sms:910|txn_sms:950", "manual_cash_99|txn_sms:950"),
                restoredDismissed,
            )
        }

    @Test
    fun restore_legacyPsmsbk01ArchiveWithoutDuplicateRecords_preservesExistingLocalDuplicateState() =
        runBlocking {
            val now = 1_765_960_000_000L
            // Pre-seed target device with existing duplicate state
            seedPassbookMergedDuplicateLinks(
                db = targetDb,
                links =
                    listOf(
                        PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn_sms:10",
                            droppedTransactionId = "txn_sms:11",
                            mergedAtEpochMillis = now,
                        ),
                    ),
                now = now,
            )
            seedPassbookDismissedDuplicatePairs(
                db = targetDb,
                pairKeys = setOf("txn_sms:20|txn_sms:21"),
                now = now,
            )

            // Create a legacy PSMSBK01 archive with no duplicate merge or dismissed pair records
            val passphrase = "legacy-psmsbk01-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(0, outcome.organizationCounts.passbookMergedDuplicateLinksRestored)
            assertEquals(0, outcome.organizationCounts.passbookDismissedDuplicatePairsRestored)

            val remainingMerges =
                PassbookLocalMetadataJsonCodec.decodeMergedDuplicateLinks(
                    targetDb
                        .appMetadataDao()
                        .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS)
                        ?.metadataValue,
                )
            assertEquals(1, remainingMerges.size)
            assertEquals("txn_sms:11", remainingMerges.single().droppedTransactionId)

            val remainingDismissed =
                PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(
                    targetDb
                        .appMetadataDao()
                        .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS)
                        ?.metadataValue,
                )
            assertEquals(setOf("txn_sms:20|txn_sms:21"), remainingDismissed)
        }

    @Test
    @Suppress("LongMethod")
    fun budgetAlertNotificationsEnabled_normalizesBooleansGatesByFinanceAndRoundTripsOptOut() =
        runBlocking {
            val key = BackupSettingsAllowlist.PASSBOOK_BUDGET_ALERT_NOTIFICATIONS_ENABLED_KEY
            assertEquals("passbook_budget_alert_notifications_enabled", key)
            assertTrue(key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)
            assertTrue(BackupSettingsAllowlist.isAllowedKey(key))

            assertEquals(mapOf(key to "false"), BackupSettingsAllowlist.filterAllowed(mapOf(key to "false")))
            assertEquals(mapOf(key to "false"), BackupSettingsAllowlist.filterAllowed(mapOf(key to " FALSE ")))
            assertEquals(mapOf(key to "true"), BackupSettingsAllowlist.filterAllowed(mapOf(key to " True ")))
            for (invalid in listOf("", "   ", "yes", "no", "1", "0", "maybe")) {
                assertTrue(
                    "Expected '$invalid' to be rejected",
                    BackupSettingsAllowlist.filterAllowed(mapOf(key to invalid)).isEmpty(),
                )
            }

            val now = 1_765_960_000_000L
            val passphrase = "budget-alert-optout-pass!".toCharArray()
            sourceDb.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity(key, " FALSE ", now, now),
                    AppMetadataEntity(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY, "true", now, now),
                ),
            )

            // Full backup + restore with includeFinance = true preserves the normalized "false" opt-out.
            val fullArchive =
                runOrchestratorBackupFromSourceDb(
                    db = sourceDb,
                    passphrase = passphrase,
                    contentSelection = BackupContentSelection(includeFinance = true, includeSettings = true),
                    now = now,
                )
            val fullOutcome =
                restoreArchiveToTargetDb(
                    archiveFile = fullArchive,
                    passphrase = passphrase,
                    db = targetDb,
                    contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                )
            assertEquals(2, fullOutcome.organizationCounts.settingsRestored)
            assertEquals("false", targetDb.appMetadataDao().getByKey(key)?.metadataValue)
            assertEquals(
                "true",
                targetDb.appMetadataDao().getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY)?.metadataValue,
            )

            // Export with includeFinance = false omits the budget alert toggle while keeping general settings.
            val noFinanceArchive =
                runOrchestratorBackupFromSourceDb(
                    db = sourceDb,
                    passphrase = passphrase,
                    contentSelection = BackupContentSelection(includeFinance = false, includeSettings = true),
                    now = now + 1_000L,
                )
            val noFinanceTargetDb = buildInMemoryDb()
            try {
                val noFinanceOutcome =
                    restoreArchiveToTargetDb(
                        archiveFile = noFinanceArchive,
                        passphrase = passphrase,
                        db = noFinanceTargetDb,
                        contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                    )
                assertEquals(1, noFinanceOutcome.organizationCounts.settingsRestored)
                assertNull(noFinanceTargetDb.appMetadataDao().getByKey(key))
                assertEquals(
                    "true",
                    noFinanceTargetDb
                        .appMetadataDao()
                        .getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY)
                        ?.metadataValue,
                )
            } finally {
                noFinanceTargetDb.close()
            }

            // Restore with includeFinance = false skips the budget alert toggle even when present in the archive.
            val skipFinanceRestoreDb = buildInMemoryDb()
            try {
                val skipFinanceOutcome =
                    restoreArchiveToTargetDb(
                        archiveFile = fullArchive,
                        passphrase = passphrase,
                        db = skipFinanceRestoreDb,
                        contentSelection = RestoreContentSelection(includeFinance = false, includeSettings = true),
                    )
                assertEquals(1, skipFinanceOutcome.organizationCounts.settingsRestored)
                assertNull(skipFinanceRestoreDb.appMetadataDao().getByKey(key))
            } finally {
                skipFinanceRestoreDb.close()
            }

            // Invalid persisted non-boolean value is safely ignored during backup and restore.
            val invalidSourceDb = buildInMemoryDb()
            val invalidTargetDb = buildInMemoryDb()
            try {
                invalidSourceDb.appMetadataDao().upsert(AppMetadataEntity(key, "not_a_boolean", now, now))
                val invalidArchive =
                    runOrchestratorBackupFromSourceDb(
                        db = invalidSourceDb,
                        passphrase = passphrase,
                        contentSelection = BackupContentSelection(includeFinance = true, includeSettings = true),
                        now = now + 2_000L,
                    )
                val invalidOutcome =
                    restoreArchiveToTargetDb(
                        archiveFile = invalidArchive,
                        passphrase = passphrase,
                        db = invalidTargetDb,
                        contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                    )
                assertEquals(0, invalidOutcome.organizationCounts.settingsRestored)
                assertNull(invalidTargetDb.appMetadataDao().getByKey(key))
            } finally {
                invalidSourceDb.close()
                invalidTargetDb.close()
            }
        }

    @Test
    fun budgetWarningThresholds_normalizesValidEntriesAndCanonicalizesScopes() {
        val key = BackupSettingsAllowlist.PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY
        assertEquals("passbook_budget_warning_thresholds_v1", key)
        assertTrue(key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)
        assertTrue(key in BackupSettingsAllowlist.ALLOWED_KEYS)
        assertTrue(BackupSettingsAllowlist.isAllowedKey(key))

        val mixedPayload =
            """
            {
              "OVERALL": 70,
              "MERCHANT:swiggy instamart": 90,
              "CATEGORY:FOOD": 10,
              "CATEGORY:TRAVEL": 99,
              "CATEGORY:DEFAULT_80": 80,
              "CATEGORY:TOO_LOW": 9,
              "CATEGORY:TOO_HIGH": 100,
              "CATEGORY:NEGATIVE": -5,
              "CATEGORY:STRING_NUM": "70",
              "CATEGORY:FLOAT_NUM": 75.5,
              "CATEGORY:FLOAT_WHOLE": 75.0,
              "CATEGORY:BOOL_TRUE": true,
              "CATEGORY:BOOL_FALSE": false,
              "CATEGORY:NULL_VAL": null,
              "CATEGORY:ARRAY_VAL": [70],
              "CATEGORY:OBJ_VAL": {"percent": 70},
              "": 65,
              "   ": 65
            }
            """.trimIndent()
        val expectedNormalized =
            """{"CATEGORY:FOOD":10,"CATEGORY:TRAVEL":99,"MERCHANT:swiggyinstamart":90,"OVERALL":70}"""
        assertEquals(
            mapOf(key to expectedNormalized),
            BackupSettingsAllowlist.filterAllowed(mapOf(key to mixedPayload)),
        )

        // Determinism: different key ordering produces identical sorted-key JSON output.
        val reorderedPayload =
            """{"OVERALL":70,"CATEGORY:TRAVEL":99,"CATEGORY:FOOD":10,"MERCHANT:Swiggy  Instamart":90}"""
        assertEquals(
            expectedNormalized,
            BackupSettingsAllowlist.normalizeAllowedValue(key, reorderedPayload),
        )
    }

    @Test
    fun budgetWarningThresholds_rejectsMalformedAndDefaultOnlyPayloads() {
        val key = BackupSettingsAllowlist.PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY
        val malformedPayloads =
            listOf(
                "",
                "   ",
                "not-json",
                "{broken",
                "[70, 90]",
                "70",
                "\"70\"",
                "true",
                "null",
                "{}",
                """{"OVERALL":80}""",
                """{"OVERALL":9,"CATEGORY:FOOD":100,"MERCHANT:uber":"70","CATEGORY:BILLS":75.5,"CATEGORY:OTHER":true}""",
                """{"   ":70,"":90}""",
            )
        for (invalid in malformedPayloads) {
            assertNull(
                "Expected '$invalid' to normalize to null",
                BackupSettingsAllowlist.normalizeAllowedValue(key, invalid),
            )
            assertTrue(
                "Expected '$invalid' to be excluded by filterAllowed",
                BackupSettingsAllowlist.filterAllowed(mapOf(key to invalid)).isEmpty(),
            )
        }
    }

    @Test
    @Suppress("LongMethod")
    fun budgetWarningThresholds_gatesByIncludeFinanceAndRoundTripsEncryptedBackup() =
        runBlocking {
            val key = BackupSettingsAllowlist.PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY
            val now = 1_765_965_000_000L
            val passphrase = "budget-warning-thresholds-pass!".toCharArray()
            val rawThresholds =
                """{"OVERALL":70,"MERCHANT:swiggy instamart":90,"CATEGORY:FOOD":80,"CATEGORY:BILLS":65}"""
            val expectedNormalized =
                """{"CATEGORY:BILLS":65,"MERCHANT:swiggyinstamart":90,"OVERALL":70}"""

            sourceDb.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity(key, rawThresholds, now, now),
                    AppMetadataEntity(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY, "true", now, now),
                ),
            )

            // Full backup + restore with includeFinance = true preserves normalized custom warning thresholds.
            val fullArchive =
                runOrchestratorBackupFromSourceDb(
                    db = sourceDb,
                    passphrase = passphrase,
                    contentSelection = BackupContentSelection(includeFinance = true, includeSettings = true),
                    now = now,
                )
            val fullOutcome =
                restoreArchiveToTargetDb(
                    archiveFile = fullArchive,
                    passphrase = passphrase,
                    db = targetDb,
                    contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                )
            assertEquals(2, fullOutcome.organizationCounts.settingsRestored)
            assertEquals(expectedNormalized, targetDb.appMetadataDao().getByKey(key)?.metadataValue)
            assertEquals(
                "true",
                targetDb.appMetadataDao().getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY)?.metadataValue,
            )

            // Export with includeFinance = false omits budget warning thresholds while keeping general settings.
            val noFinanceArchive =
                runOrchestratorBackupFromSourceDb(
                    db = sourceDb,
                    passphrase = passphrase,
                    contentSelection = BackupContentSelection(includeFinance = false, includeSettings = true),
                    now = now + 1_000L,
                )
            val noFinanceTargetDb = buildInMemoryDb()
            try {
                val noFinanceOutcome =
                    restoreArchiveToTargetDb(
                        archiveFile = noFinanceArchive,
                        passphrase = passphrase,
                        db = noFinanceTargetDb,
                        contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                    )
                assertEquals(1, noFinanceOutcome.organizationCounts.settingsRestored)
                assertNull(noFinanceTargetDb.appMetadataDao().getByKey(key))
                assertEquals(
                    "true",
                    noFinanceTargetDb
                        .appMetadataDao()
                        .getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY)
                        ?.metadataValue,
                )
            } finally {
                noFinanceTargetDb.close()
            }

            // Restore with includeFinance = false skips budget warning thresholds even when present in archive.
            val skipFinanceRestoreDb = buildInMemoryDb()
            try {
                val skipFinanceOutcome =
                    restoreArchiveToTargetDb(
                        archiveFile = fullArchive,
                        passphrase = passphrase,
                        db = skipFinanceRestoreDb,
                        contentSelection = RestoreContentSelection(includeFinance = false, includeSettings = true),
                    )
                assertEquals(1, skipFinanceOutcome.organizationCounts.settingsRestored)
                assertNull(skipFinanceRestoreDb.appMetadataDao().getByKey(key))
            } finally {
                skipFinanceRestoreDb.close()
            }

            // Malformed or default-only persisted payload is safely ignored during backup and restore.
            val invalidSourceDb = buildInMemoryDb()
            val invalidTargetDb = buildInMemoryDb()
            try {
                invalidSourceDb.appMetadataDao().upsert(AppMetadataEntity(key, """{"OVERALL":80}""", now, now))
                val invalidArchive =
                    runOrchestratorBackupFromSourceDb(
                        db = invalidSourceDb,
                        passphrase = passphrase,
                        contentSelection = BackupContentSelection(includeFinance = true, includeSettings = true),
                        now = now + 2_000L,
                    )
                val invalidOutcome =
                    restoreArchiveToTargetDb(
                        archiveFile = invalidArchive,
                        passphrase = passphrase,
                        db = invalidTargetDb,
                        contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                    )
                assertEquals(0, invalidOutcome.organizationCounts.settingsRestored)
                assertNull(invalidTargetDb.appMetadataDao().getByKey(key))
            } finally {
                invalidSourceDb.close()
                invalidTargetDb.close()
            }
        }

    @Test
    fun restorePassbookMetadataBatches_emptyInputs_returnZeroWithoutEnteringIoOrQueryingRoom() =
        runBlocking {
            var dbAccessed = false
            var ioDispatched = false
            val guardedIoDispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        ioDispatched = true
                        block.run()
                    }
                }
            val guardedDispatchers =
                object : DispatcherProvider {
                    override val io = guardedIoDispatcher
                    override val default = UnconfinedTestDispatcher()
                    override val main = UnconfinedTestDispatcher()
                }
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider =
                        Provider {
                            dbAccessed = true
                            targetDb
                        },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = guardedDispatchers,
                )

            assertEquals(0, restoreStore.restorePassbookManualCashExpensesBatch(emptyList()))
            assertEquals(0, restoreStore.restorePassbookTransactionAnnotationsBatch(emptyList()))
            assertEquals(0, restoreStore.restorePassbookHiddenAccountsBatch(emptyList()))
            assertEquals(0, restoreStore.restorePassbookAccountNicknamesBatch(emptyList(), overwriteExisting = true))
            assertEquals(0, restoreStore.restorePassbookRefundLinksBatch(emptyList()))
            assertFalse(ioDispatched)
            assertFalse(dbAccessed)
        }

    @Test
    @Suppress("LongMethod")
    fun restorePassbookMetadataBatches_noOpRecords_skipUpsertAndKeepUpdatedAtUnchanged() =
        runBlocking {
            val createdAt = 1_700_000_000_000L
            val initialUpdatedAt = 1_700_000_500_000L
            seedAllPassbookMetadataRows(createdAt = createdAt, updatedAt = initialUpdatedAt)

            val restoreStore = newTargetRestoreStore()

            val expensesRestored =
                restoreStore.restorePassbookManualCashExpensesBatch(
                    listOf(
                        // Invalid (blank merchant)
                        PassbookManualCashExpenseBackupRecord("cash_bad", " ", 1000L, occurredAtEpochMillis = initialUpdatedAt),
                        // Older than existing
                        PassbookManualCashExpenseBackupRecord(
                            id = "cash_seed",
                            merchantName = "Older Cafe",
                            amountPaise = 9000L,
                            occurredAtEpochMillis = createdAt,
                            updatedAtEpochMillis = createdAt,
                        ),
                        // Identical to existing
                        PassbookManualCashExpenseBackupRecord(
                            id = "cash_seed",
                            merchantName = "Seed Cafe",
                            amountPaise = 12000L,
                            occurredAtEpochMillis = createdAt,
                            updatedAtEpochMillis = initialUpdatedAt,
                        ),
                    ),
                )
            val annotationsRestored =
                restoreStore.restorePassbookTransactionAnnotationsBatch(
                    listOf(
                        // Invalid (empty content)
                        PassbookTransactionAnnotationBackupRecord("txn_sms:bad", updatedAtEpochMillis = initialUpdatedAt + 1_000L),
                        // Older than existing
                        PassbookTransactionAnnotationBackupRecord("txn_sms:seed", note = "Old", updatedAtEpochMillis = createdAt),
                        // Identical to existing
                        PassbookTransactionAnnotationBackupRecord(
                            "txn_sms:seed",
                            note = "Seed note",
                            updatedAtEpochMillis = initialUpdatedAt,
                        ),
                    ),
                )
            val hiddenRestored =
                restoreStore.restorePassbookHiddenAccountsBatch(
                    listOf(
                        PassbookHiddenAccountBackupRecord("   "),
                        PassbookHiddenAccountBackupRecord("hdfc:seed"),
                    ),
                )
            val nicknamesRestored =
                restoreStore.restorePassbookAccountNicknamesBatch(
                    nicknames =
                        listOf(
                            PassbookAccountNicknameBackupRecord(" ", "Blank Id"),
                            PassbookAccountNicknameBackupRecord("hdfc:seed", "Seed Salary"),
                            PassbookAccountNicknameBackupRecord("hdfc:seed", "Different Name"),
                        ),
                    overwriteExisting = false,
                )
            val refundLinksRestored =
                restoreStore.restorePassbookRefundLinksBatch(
                    listOf(
                        // Invalid (self-link)
                        PassbookRefundLinkBackupRecord("txn_sms:r1", "txn_sms:r1", 5000L, initialUpdatedAt + 1_000L),
                        // Older than existing
                        PassbookRefundLinkBackupRecord("txn_sms:ref_seed", "txn_sms:deb_seed", 4000L, createdAt),
                        // Identical to existing
                        PassbookRefundLinkBackupRecord("txn_sms:ref_seed", "txn_sms:deb_seed", 5000L, initialUpdatedAt),
                    ),
                )

            assertEquals(0, expensesRestored)
            assertEquals(0, annotationsRestored)
            assertEquals(0, hiddenRestored)
            assertEquals(0, nicknamesRestored)
            assertEquals(0, refundLinksRestored)

            for (key in allPassbookMetadataKeys()) {
                val row = targetDb.appMetadataDao().getByKey(key)
                assertNotNull("Expected metadata row for $key", row)
                assertEquals("createdAtEpochMillis changed for $key", createdAt, row?.createdAtEpochMillis)
                assertEquals("updatedAtEpochMillis changed on no-op batch for $key", initialUpdatedAt, row?.updatedAtEpochMillis)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun restorePassbookMetadataBatches_updatingExistingRows_preservesCreatedAtAndAdvancesUpdatedAt() =
        runBlocking {
            val createdAt = 1_700_000_000_000L
            val initialUpdatedAt = 1_700_000_500_000L
            seedAllPassbookMetadataRows(createdAt = createdAt, updatedAt = initialUpdatedAt)

            val restoreStore = newTargetRestoreStore()

            assertEquals(
                1,
                restoreStore.restorePassbookManualCashExpensesBatch(
                    listOf(
                        PassbookManualCashExpenseBackupRecord(
                            id = "cash_new",
                            merchantName = "New Bakery",
                            amountPaise = 18000L,
                            occurredAtEpochMillis = initialUpdatedAt + 1_000L,
                            updatedAtEpochMillis = initialUpdatedAt + 1_000L,
                        ),
                    ),
                ),
            )
            assertEquals(
                1,
                restoreStore.restorePassbookTransactionAnnotationsBatch(
                    listOf(
                        PassbookTransactionAnnotationBackupRecord(
                            transactionId = "txn_sms:seed",
                            note = "Updated note",
                            updatedAtEpochMillis = initialUpdatedAt + 1_000L,
                        ),
                    ),
                ),
            )
            assertEquals(
                1,
                restoreStore.restorePassbookHiddenAccountsBatch(
                    listOf(PassbookHiddenAccountBackupRecord("icici:new")),
                ),
            )
            assertEquals(
                1,
                restoreStore.restorePassbookAccountNicknamesBatch(
                    nicknames = listOf(PassbookAccountNicknameBackupRecord("hdfc:seed", "Updated Salary")),
                    overwriteExisting = true,
                ),
            )
            assertEquals(
                1,
                restoreStore.restorePassbookRefundLinksBatch(
                    listOf(
                        PassbookRefundLinkBackupRecord(
                            refundTransactionId = "txn_sms:ref_seed",
                            debitTransactionId = "txn_sms:deb_seed",
                            appliedAmountPaise = 7500L,
                            updatedAtEpochMillis = initialUpdatedAt + 1_000L,
                        ),
                    ),
                ),
            )

            for (key in allPassbookMetadataKeys()) {
                val row = targetDb.appMetadataDao().getByKey(key)
                assertNotNull("Expected metadata row for $key", row)
                assertEquals("createdAtEpochMillis must be preserved for $key", createdAt, row?.createdAtEpochMillis)
                assertTrue(
                    "updatedAtEpochMillis must advance for $key",
                    (row?.updatedAtEpochMillis ?: 0L) > initialUpdatedAt,
                )
            }
        }

    private fun newTargetRestoreStore(): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { targetDb },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
        )

    private fun allPassbookMetadataKeys(): List<String> =
        listOf(
            PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
            PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
            PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
            PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES,
            PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS,
        )

    private suspend fun seedAllPassbookMetadataRows(
        createdAt: Long,
        updatedAt: Long,
    ) {
        fun row(
            key: String,
            value: String,
        ) = AppMetadataEntity(
            metadataKey = key,
            metadataValue = value,
            createdAtEpochMillis = createdAt,
            updatedAtEpochMillis = updatedAt,
        )
        val expense =
            PassbookManualCashExpenseWireRecord(
                id = "cash_seed",
                merchantName = "Seed Cafe",
                amountPaise = 12000L,
                occurredAtEpochMillis = createdAt,
                updatedAtEpochMillis = updatedAt,
            )
        val annotation =
            PassbookTransactionAnnotationWireRecord(
                transactionId = "txn_sms:seed",
                note = "Seed note",
                updatedAtEpochMillis = updatedAt,
            )
        val refundLink =
            PassbookRefundLinkWireRecord(
                refundTransactionId = "txn_sms:ref_seed",
                debitTransactionId = "txn_sms:deb_seed",
                appliedAmountPaise = 5000L,
                updatedAtEpochMillis = updatedAt,
            )
        targetDb.appMetadataDao().upsertAll(
            listOf(
                row(
                    PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                    PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(listOf(expense)),
                ),
                row(
                    PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                    PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(listOf(annotation)),
                ),
                row(
                    PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
                    PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(setOf("hdfc:seed")),
                ),
                row(
                    PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES,
                    PassbookLocalMetadataJsonCodec.encodeAccountNicknames(mapOf("hdfc:seed" to "Seed Salary")),
                ),
                row(
                    PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS,
                    PassbookLocalMetadataJsonCodec.encodeRefundLinks(listOf(refundLink)),
                ),
            ),
        )
    }

    private suspend fun seedPassbookRefundLinks(
        db: PrivateSmsDatabase,
        refundLinks: List<PassbookRefundLinkWireRecord>,
        now: Long,
    ) {
        db.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS,
                metadataValue = PassbookLocalMetadataJsonCodec.encodeRefundLinks(refundLinks),
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    private suspend fun seedPassbookMergedDuplicateLinks(
        db: PrivateSmsDatabase,
        links: List<PassbookMergedDuplicateLinkWireRecord>,
        now: Long,
    ) {
        db.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS,
                metadataValue = PassbookLocalMetadataJsonCodec.encodeMergedDuplicateLinks(links),
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    private suspend fun seedPassbookDismissedDuplicatePairs(
        db: PrivateSmsDatabase,
        pairKeys: Set<String>,
        now: Long,
    ) {
        db.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS,
                metadataValue = PassbookLocalMetadataJsonCodec.encodeDismissedDuplicatePairKeys(pairKeys),
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    private suspend fun seedPassbookAccountMetadata(
        db: PrivateSmsDatabase,
        hiddenAccountIds: Set<String>,
        accountNicknames: Map<String, String>,
        now: Long,
    ) {
        db.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(hiddenAccountIds),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeAccountNicknames(accountNicknames),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
    }

    private suspend fun seedPassbookLocalMetadata(
        db: PrivateSmsDatabase,
        expenses: List<PassbookManualCashExpenseBackupRecord>,
        annotations: List<PassbookTransactionAnnotationBackupRecord>,
        now: Long,
    ) {
        val wireExpenses =
            expenses.map { item ->
                PassbookManualCashExpenseWireRecord(
                    id = item.id,
                    merchantName = item.merchantName,
                    amountPaise = item.amountPaise,
                    category = item.category,
                    occurredAtEpochMillis = item.occurredAtEpochMillis,
                    note = item.note,
                    tags = item.tags,
                    updatedAtEpochMillis = item.updatedAtEpochMillis,
                    state = item.state,
                )
            }
        val wireAnnotations =
            annotations.map { item ->
                PassbookTransactionAnnotationWireRecord(
                    transactionId = item.transactionId,
                    note = item.note,
                    tags = item.tags,
                    updatedAtEpochMillis = item.updatedAtEpochMillis,
                    excludedFromSpend = item.excludedFromSpend,
                    personalSharePaise = item.personalSharePaise,
                    categorySplits =
                        item.categorySplits.map { split ->
                            PassbookCategorySplitWireRecord(
                                categoryKey = split.categoryKey,
                                amountPaise = split.amountPaise,
                                note = split.note,
                            )
                        },
                )
            }
        db.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(wireExpenses),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(wireAnnotations),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
    }

    private suspend fun writeArchiveFromSourceDb(
        db: PrivateSmsDatabase,
        passphrase: CharArray,
        now: Long,
    ): File {
        val backupId = UUID.randomUUID()
        val archiveFile = tempFolder.newFile("passbook_local_meta_${UUID.randomUUID()}.psmsbak")
        val artifactStore = fileArtifactStore(archiveFile)
        val dataSource =
            StreamingDeviceBackupDataSource(
                context = application,
                database = db,
                providerGateway = null,
                attachmentCrypto = null,
                createdAtEpochMs = now,
            )
        dataSource.use { ds ->
            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = artifactStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = backupId.toString(),
                        createdAtEpochMs = now,
                    ),
                )
                ds.passbookManualCashExpenses().collect { expense ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(expense))
                }
                ds.passbookTransactionAnnotations().collect { annotation ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookTransactionAnnotation(annotation))
                }
                ds.passbookHiddenAccounts().collect { hidden ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookHiddenAccount(hidden))
                }
                ds.passbookAccountNicknames().collect { nickname ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookAccountNickname(nickname))
                }
                ds.passbookRefundLinks().collect { refundLink ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookRefundLink(refundLink))
                }
                ds.passbookMergedDuplicateLinks().collect { mergedLink ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookMergedDuplicateLink(mergedLink))
                }
                ds.passbookDismissedDuplicatePairs().collect { dismissedPair ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookDismissedDuplicatePair(dismissedPair))
                }
                writer.flush()
            }
        }
        return archiveFile
    }

    private suspend fun runOrchestratorBackupFromSourceDb(
        db: PrivateSmsDatabase,
        passphrase: CharArray,
        contentSelection: BackupContentSelection,
        now: Long,
    ): File {
        val safDir = tempFolder.newFolder("saf_meta_${UUID.randomUUID()}")
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3A${safDir.name}"
        val logger = PrivacySafeLogger()
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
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

                override suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource =
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = db,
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
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
                argon2Config = fastArgon2,
            )
        orchestrator.runBackupNow(nowEpochMs = now)
        val entry = safStorage.listBackups(treeUri).first()
        val outFile = tempFolder.newFile("orchestrator_meta_${UUID.randomUUID()}.psmsbak")
        safStorage.openBackupStream(treeUri, entry.uriString).use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        }
        return outFile
    }

    private suspend fun restoreArchiveToTargetDb(
        archiveFile: File,
        passphrase: CharArray,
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
            credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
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

    @Test
    fun backupSettingsAllowlist_validatesAndNormalizesPassbookRecurringRenewalAlertKeys() {
        val enabledKey = BackupSettingsAllowlist.PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY
        val leadDaysKey = BackupSettingsAllowlist.PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY

        assertTrue(enabledKey in BackupSettingsAllowlist.ALLOWED_KEYS)
        assertTrue(leadDaysKey in BackupSettingsAllowlist.ALLOWED_KEYS)

        assertEquals("false", BackupSettingsAllowlist.normalizeAllowedValue(enabledKey, " FALSE "))
        assertEquals("true", BackupSettingsAllowlist.normalizeAllowedValue(enabledKey, "true"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(enabledKey, "maybe"))

        assertEquals("0", BackupSettingsAllowlist.normalizeAllowedValue(leadDaysKey, " 0 "))
        assertEquals("7", BackupSettingsAllowlist.normalizeAllowedValue(leadDaysKey, "7"))
        assertEquals("30", BackupSettingsAllowlist.normalizeAllowedValue(leadDaysKey, "30"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(leadDaysKey, "-1"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(leadDaysKey, "31"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(leadDaysKey, "abc"))
    }

    @Test
    fun exportAndRestore_roundTripsGlobalPassbookRecurringRenewalAlertSettings() =
        runBlocking {
            val now = 1_765_900_000_000L
            sourceDb.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity(
                        metadataKey = BackupSettingsAllowlist.PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY,
                        metadataValue = "false",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                    AppMetadataEntity(
                        metadataKey = BackupSettingsAllowlist.PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY,
                        metadataValue = "7",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
            )

            val passphrase = "renewal-settings-roundtrip!".toCharArray()
            val archiveFile =
                runOrchestratorBackupFromSourceDb(
                    db = sourceDb,
                    passphrase = passphrase,
                    contentSelection = BackupContentSelection(),
                    now = now,
                )
            restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)

            assertEquals(
                "false",
                targetDb
                    .appMetadataDao()
                    .getByKey(BackupSettingsAllowlist.PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY)
                    ?.metadataValue,
            )
            assertEquals(
                "7",
                targetDb
                    .appMetadataDao()
                    .getByKey(BackupSettingsAllowlist.PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY)
                    ?.metadataValue,
            )
        }
}
