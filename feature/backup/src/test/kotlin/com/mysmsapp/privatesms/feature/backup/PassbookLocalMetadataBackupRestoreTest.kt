package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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

            val remainingExpenses =
                PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)?.metadataValue,
                )
            assertEquals(1, remainingExpenses.size)
            assertEquals("cash_existing", remainingExpenses.single().id)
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
                writer.flush()
            }
        }
        return archiveFile
    }

    private suspend fun restoreArchiveToTargetDb(
        archiveFile: File,
        passphrase: CharArray,
        db: PrivateSmsDatabase,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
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
        ) as RestoreOutcome.Completed
    }

    private fun fileArtifactStore(archiveFile: File): BackupArtifactStore =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = archiveFile.outputStream()

            override fun openInputStream(): InputStream = archiveFile.inputStream()
        }
}
