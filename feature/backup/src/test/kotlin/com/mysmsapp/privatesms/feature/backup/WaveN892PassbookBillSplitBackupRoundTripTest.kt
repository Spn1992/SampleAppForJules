package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookIouEntryEntity
import com.mysmsapp.privatesms.core.database.PassbookIouSettlementLinkEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN892PassbookBillSplitBackupRoundTripTest {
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

    private val passphrase = "wave-n892-bill-split-backup!".toCharArray()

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

    private fun fileArtifactStore(archiveFile: File): BackupArtifactStore =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = archiveFile.outputStream()

            override fun openInputStream(): InputStream = archiveFile.inputStream()
        }

    @Test
    @Suppress("LongMethod")
    fun `encrypted backup round-trips multi-person split batches alongside legacy single IOUs`() =
        runBlocking {
            val now = 1_797_600_000_000L
            val sourceDao = sourceDb.passbookIouDao()
            sourceDao.upsertEntries(
                listOf(
                    // Legacy single-counterparty IOU (null split metadata)
                    PassbookIouEntryEntity(
                        iouId = "iou-legacy-single",
                        counterpartyName = "Asha",
                        normalizedCounterpartyKey = "asha",
                        direction = "LENT",
                        principalAmountPaise = 90_000L,
                        currencyCode = "INR",
                        sourceTransactionId = "SMS-700",
                        note = "Cab fare",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 5_000L,
                        splitGroupId = null,
                        splitMode = null,
                    ),
                    // Multi-person split batch (3 participants sharing SMS-901 and split-dinner-1)
                    PassbookIouEntryEntity(
                        iouId = "iou-split-priya",
                        counterpartyName = "Priya",
                        normalizedCounterpartyKey = "priya",
                        direction = "LENT",
                        principalAmountPaise = 50_000L,
                        currencyCode = "INR",
                        sourceTransactionId = "SMS-901",
                        note = "Team dinner",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = now - 3_000L,
                        updatedAtEpochMillis = now,
                        splitGroupId = "split-dinner-1",
                        splitMode = "EQUAL",
                    ),
                    PassbookIouEntryEntity(
                        iouId = "iou-split-rohan",
                        counterpartyName = "Rohan",
                        normalizedCounterpartyKey = "rohan",
                        direction = "LENT",
                        principalAmountPaise = 50_000L,
                        currencyCode = "INR",
                        sourceTransactionId = "SMS-901",
                        note = "Team dinner",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = now - 3_000L,
                        updatedAtEpochMillis = now,
                        splitGroupId = "split-dinner-1",
                        splitMode = "EQUAL",
                    ),
                    PassbookIouEntryEntity(
                        iouId = "iou-split-meera",
                        counterpartyName = "Meera",
                        normalizedCounterpartyKey = "meera",
                        direction = "LENT",
                        principalAmountPaise = 50_000L,
                        currencyCode = "INR",
                        sourceTransactionId = "SMS-901",
                        note = "Team dinner",
                        settlementStatus = "SETTLED",
                        createdAtEpochMillis = now - 3_000L,
                        updatedAtEpochMillis = now,
                        splitGroupId = "split-dinner-1",
                        splitMode = "EQUAL",
                    ),
                ),
            )
            sourceDao.upsertSettlementLink(
                PassbookIouSettlementLinkEntity(
                    settlementId = "settle-meera-full",
                    iouId = "iou-split-meera",
                    repaymentTransactionId = "SMS-905",
                    amountPaise = 50_000L,
                    note = "UPI repaid",
                    settledAtEpochMillis = now - 500L,
                    createdAtEpochMillis = now - 500L,
                    updatedAtEpochMillis = now - 500L,
                ),
            )

            val deviceSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            val exportedEntries = mutableListOf<PassbookIouEntryBackupRecord>()
            val exportedLinks = mutableListOf<PassbookIouSettlementLinkBackupRecord>()
            deviceSource.passbookIouEntries().collect { exportedEntries += it }
            deviceSource.passbookIouSettlementLinks().collect { exportedLinks += it }

            assertEquals(4, exportedEntries.size)
            assertEquals(1, exportedLinks.size)

            val archiveFile = tempFolder.newFile("wave_n892_bill_split.psmsbak")
            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = fileArtifactStore(archiveFile),
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = now,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                        backupId = UUID.randomUUID().toString(),
                        createdAtEpochMs = now,
                    ),
                )
                exportedEntries.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookIouEntry(it)) }
                exportedLinks.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookIouSettlementLink(it)) }
                writer.flush()
            }

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val logger = PrivacySafeLogger()
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)

            val restoredById = targetDb.passbookIouDao().getAllEntriesSnapshot().associateBy { it.iouId }
            assertEquals(4, restoredById.size)

            val restoredLegacy = restoredById.getValue("iou-legacy-single")
            assertNull(restoredLegacy.splitGroupId)
            assertNull(restoredLegacy.splitMode)
            assertEquals("SMS-700", restoredLegacy.sourceTransactionId)

            val splitBatch = restoredById.values.filter { it.sourceTransactionId == "SMS-901" }
            assertEquals(3, splitBatch.size)
            assertTrue(splitBatch.all { it.splitGroupId == "split-dinner-1" && it.splitMode == "EQUAL" })

            val restoredLinks = targetDb.passbookIouDao().getAllSettlementLinksSnapshot()
            assertEquals(listOf("settle-meera-full"), restoredLinks.map { it.settlementId })
        }

    @Test
    fun `legacy backup payload without splitGroupId and splitMode JSON keys restores cleanly with null defaults`() =
        runBlocking {
            val now = 1_797_650_000_000L
            val archiveFile = tempFolder.newFile("wave_n892_legacy_iou.psmsbak")
            val legacyHeaderJson =
                """{"type":"header","schemaVersion":${BackupPayload.CURRENT_SCHEMA_VERSION},"backupId":"${UUID.randomUUID()}","createdAtEpochMs":$now}"""
            val legacyIouJson =
                """{"type":"passbook_iou_entry","record":{"iouId":"iou-old-v62","counterpartyName":"Vikram","normalizedCounterpartyKey":"vikram","direction":"LENT","principalAmountPaise":75000,"currencyCode":"INR","sourceTransactionId":"SMS-501","settlementStatus":"OPEN","createdAtEpochMillis":$now,"updatedAtEpochMillis":$now}}"""

            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = fileArtifactStore(archiveFile),
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = now,
            ) { sink ->
                sink.write("$legacyHeaderJson\n$legacyIouJson\n".toByteArray(Charsets.UTF_8))
                sink.flush()
            }

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val logger = PrivacySafeLogger()
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)

            val restored = targetDb.passbookIouDao().getAllEntriesSnapshot()
            assertEquals(1, restored.size)
            assertEquals("iou-old-v62", restored.single().iouId)
            assertNull(restored.single().splitGroupId)
            assertNull(restored.single().splitMode)
        }
}
