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
import org.junit.Assert.assertFalse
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
class WaveN646PassbookIouBackupRoundTripTest {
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

    private val passphrase = "wave-n646-iou-tracker-pass!".toCharArray()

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
    fun `encrypted backup and idempotent restore round-trips IOU entries and settlement links without duplicates`() =
        runBlocking {
            val now = 1_796_600_000_000L
            val sourceDao = sourceDb.passbookIouDao()
            sourceDao.upsertEntry(
                PassbookIouEntryEntity(
                    iouId = "iou-dinner",
                    counterpartyName = "Rahul 1234567890",
                    normalizedCounterpartyKey = "rahul",
                    direction = "LENT",
                    principalAmountPaise = 200_000L,
                    currencyCode = "INR",
                    sourceTransactionId = "SMS-801",
                    dueDateEpochMillis = 1_820_000_000_000L,
                    note = "Account 987654321012 split",
                    settlementStatus = "OPEN",
                    createdAtEpochMillis = now - 5_000L,
                    updatedAtEpochMillis = now,
                ),
            )
            sourceDao.upsertSettlementLinks(
                listOf(
                    PassbookIouSettlementLinkEntity(
                        settlementId = "settle-upi",
                        iouId = "iou-dinner",
                        repaymentTransactionId = "SMS-809",
                        amountPaise = 80_000L,
                        note = "UPI 555666777888 partial",
                        settledAtEpochMillis = now - 2_000L,
                        createdAtEpochMillis = now - 2_000L,
                        updatedAtEpochMillis = now - 2_000L,
                    ),
                    PassbookIouSettlementLinkEntity(
                        settlementId = "settle-cash",
                        iouId = "iou-dinner",
                        repaymentTransactionId = null,
                        amountPaise = 40_000L,
                        note = "Cash repayment",
                        settledAtEpochMillis = now - 1_000L,
                        createdAtEpochMillis = now - 1_000L,
                        updatedAtEpochMillis = now - 1_000L,
                    ),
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

            assertEquals(1, exportedEntries.size)
            assertEquals(2, exportedLinks.size)

            val archiveFile = tempFolder.newFile("wave_n646_iou.psmsbak")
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
                // Write settlement links BEFORE entries + an orphan link to verify FK resilience
                exportedLinks.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookIouSettlementLink(it)) }
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookIouSettlementLink(
                        PassbookIouSettlementLinkBackupRecord(
                            settlementId = "settle-orphan",
                            iouId = "iou-missing",
                            repaymentTransactionId = null,
                            amountPaise = 50_000L,
                            settledAtEpochMillis = now,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                )
                exportedEntries.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookIouEntry(it)) }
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

            // First restore
            val firstOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected Completed but got $firstOutcome", firstOutcome is RestoreOutcome.Completed)

            // Second restore (idempotency check — must produce zero duplicates)
            val secondOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected Completed on repeat restore but got $secondOutcome", secondOutcome is RestoreOutcome.Completed)

            val restoredEntries = targetDb.passbookIouDao().getAllEntriesSnapshot()
            val restoredLinks = targetDb.passbookIouDao().getAllSettlementLinksSnapshot()

            assertEquals(1, restoredEntries.size)
            val restoredEntry = restoredEntries.first()
            assertEquals("iou-dinner", restoredEntry.iouId)
            assertEquals("LENT", restoredEntry.direction)
            assertEquals(200_000L, restoredEntry.principalAmountPaise)
            assertEquals("SMS-801", restoredEntry.sourceTransactionId)
            assertFalse(restoredEntry.counterpartyName.contains("1234567890"))
            assertFalse(restoredEntry.note.orEmpty().contains("987654321012"))

            assertEquals(2, restoredLinks.size)
            assertEquals(120_000L, restoredLinks.sumOf { it.amountPaise })
            assertTrue(restoredLinks.none { it.settlementId == "settle-orphan" })
            assertTrue(restoredLinks.none { it.note.orEmpty().contains("555666777888") })
            assertEquals("SMS-809", restoredLinks.first { it.settlementId == "settle-upi" }.repaymentTransactionId)
        }
}
