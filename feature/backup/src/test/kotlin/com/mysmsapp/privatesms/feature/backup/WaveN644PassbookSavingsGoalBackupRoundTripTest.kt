package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalContributionEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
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
class WaveN644PassbookSavingsGoalBackupRoundTripTest {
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

    private val passphrase = "wave-n644-savings-goals-pass!".toCharArray()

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
    fun `encrypted backup and restore round-trips savings goals and contributions with redaction and FK ordering`() =
        runBlocking {
            val now = 1_796_500_000_000L
            val sourceDao = sourceDb.passbookSavingsGoalDao()
            sourceDao.upsertGoal(
                PassbookSavingsGoalEntity(
                    goalId = "goal-emergency",
                    name = "Emergency Fund 1234567890",
                    targetAmountPaise = 10_000_000L,
                    currencyCode = "INR",
                    targetDateEpochMillis = 1_820_000_000_000L,
                    note = "Account 987654321012 buffer",
                    isArchived = false,
                    createdAtEpochMillis = now - 5_000L,
                    updatedAtEpochMillis = now,
                ),
            )
            sourceDao.upsertContributions(
                listOf(
                    PassbookSavingsGoalContributionEntity(
                        contributionId = "contrib-dep",
                        goalId = "goal-emergency",
                        amountPaise = 3_000_000L,
                        note = "Salary transfer 555666777888",
                        occurredAtEpochMillis = now - 2_000L,
                        createdAtEpochMillis = now - 2_000L,
                        updatedAtEpochMillis = now - 2_000L,
                    ),
                    PassbookSavingsGoalContributionEntity(
                        contributionId = "contrib-wd",
                        goalId = "goal-emergency",
                        amountPaise = -500_000L,
                        note = "Medical bill",
                        occurredAtEpochMillis = now - 1_000L,
                        createdAtEpochMillis = now - 1_000L,
                        updatedAtEpochMillis = now - 1_000L,
                    ),
                ),
            )

            // Stream from sourceDb into an encrypted PSMSBK01 archive
            val deviceSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            val goals = mutableListOf<PassbookSavingsGoalBackupRecord>()
            val contributions = mutableListOf<PassbookSavingsGoalContributionBackupRecord>()
            deviceSource.passbookSavingsGoals().collect { goals += it }
            deviceSource.passbookSavingsGoalContributions().collect { contributions += it }

            assertEquals(1, goals.size)
            assertEquals(2, contributions.size)

            val archiveFile = tempFolder.newFile("wave_n644_goals.psmsbak")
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
                // Deliberately write contributions BEFORE goals + an orphan contribution to verify FK resilience
                contributions.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookSavingsGoalContribution(it)) }
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookSavingsGoalContribution(
                        PassbookSavingsGoalContributionBackupRecord(
                            contributionId = "contrib-orphan",
                            goalId = "goal-missing",
                            amountPaise = 100_000L,
                            occurredAtEpochMillis = now,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                )
                goals.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookSavingsGoal(it)) }
                writer.flush()
            }

            // Restore into clean targetDb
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
            val restoredGoals = targetDb.passbookSavingsGoalDao().getAllGoalsSnapshot()
            val restoredContributions = targetDb.passbookSavingsGoalDao().getAllContributionsSnapshot()

            assertEquals(1, restoredGoals.size)
            assertEquals("goal-emergency", restoredGoals.first().goalId)
            assertEquals(10_000_000L, restoredGoals.first().targetAmountPaise)
            assertFalse(restoredGoals.first().name.contains("1234567890"))
            assertFalse(
                restoredGoals
                    .first()
                    .note
                    .orEmpty()
                    .contains("987654321012"),
            )

            assertEquals(2, restoredContributions.size)
            assertEquals(2_500_000L, restoredContributions.sumOf { it.amountPaise })
            assertTrue(restoredContributions.none { it.contributionId == "contrib-orphan" })
            assertTrue(restoredContributions.none { it.note.orEmpty().contains("555666777888") })
        }
}
