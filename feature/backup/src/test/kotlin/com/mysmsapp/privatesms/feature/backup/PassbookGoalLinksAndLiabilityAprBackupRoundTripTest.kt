package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalLinkEntity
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
import com.mysmsapp.privatesms.feature.backup.restore.sanitizeManualAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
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
class PassbookGoalLinksAndLiabilityAprBackupRoundTripTest {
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

    private val passphrase = "goal-links-debt-planner-pass!".toCharArray()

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
    fun `legacy backup JSON without links or APR fields decodes cleanly with null or empty defaults`() {
        val json = Json { ignoreUnknownKeys = true }
        val legacyGoalJson =
            """{"goalId":"g1","name":"Legacy Goal","targetAmountPaise":100000,"currencyCode":"INR","createdAtEpochMillis":1000,"updatedAtEpochMillis":1000}"""
        val decodedGoal = json.decodeFromString<PassbookSavingsGoalBackupRecord>(legacyGoalJson)
        assertTrue(decodedGoal.links.isEmpty())

        val legacyAccountJson =
            """{"accountId":"a1","name":"Legacy Loan","side":"LIABILITY","category":"LOAN","currentBalancePaise":500000,"currencyCode":"INR","createdAtEpochMillis":1000,"updatedAtEpochMillis":1000}"""
        val decodedAccount = json.decodeFromString<PassbookManualAccountBackupRecord>(legacyAccountJson)
        assertNull(decodedAccount.aprBps)
        assertNull(decodedAccount.minimumMonthlyPaymentPaise)
    }

    @Test
    fun `manual account sanitizer preserves valid liability terms and strips invalid or asset terms`() {
        val validLiability =
            sanitizeManualAccountBackupRecord(
                record =
                    PassbookManualAccountBackupRecord(
                        accountId = "l1",
                        name = "Car Loan",
                        side = "LIABILITY",
                        category = "CAR_LOAN",
                        currentBalancePaise = 4_000_000L,
                        aprBps = 1_150,
                        minimumMonthlyPaymentPaise = 250_000L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 2_000L,
                    ),
                existingById = emptyMap(),
            )
        assertEquals(1_150, validLiability?.aprBps)
        assertEquals(250_000L, validLiability?.minimumMonthlyPaymentPaise)

        val outOfRangeLiability =
            sanitizeManualAccountBackupRecord(
                record =
                    PassbookManualAccountBackupRecord(
                        accountId = "l2",
                        name = "Bad APR Loan",
                        side = "LIABILITY",
                        category = "PERSONAL_LOAN",
                        currentBalancePaise = 4_000_000L,
                        aprBps = 99_999,
                        minimumMonthlyPaymentPaise = -500L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 2_000L,
                    ),
                existingById = emptyMap(),
            )
        assertNull(outOfRangeLiability?.aprBps)
        assertNull(outOfRangeLiability?.minimumMonthlyPaymentPaise)

        val assetWithTerms =
            sanitizeManualAccountBackupRecord(
                record =
                    PassbookManualAccountBackupRecord(
                        accountId = "a1",
                        name = "Gold",
                        side = "ASSET",
                        category = "GOLD",
                        currentBalancePaise = 4_000_000L,
                        aprBps = 1_000,
                        minimumMonthlyPaymentPaise = 100_000L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 2_000L,
                    ),
                existingById = emptyMap(),
            )
        assertNull(assetWithTerms?.aprBps)
        assertNull(assetWithTerms?.minimumMonthlyPaymentPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun `encrypted backup and restore round-trips savings goal links and liability APR terms`() =
        runBlocking {
            val now = 1_796_500_000_000L
            sourceDb.passbookSavingsGoalDao().upsertGoalWithLinks(
                goal =
                    PassbookSavingsGoalEntity(
                        goalId = "goal-linked",
                        name = "Emergency Fund",
                        targetAmountPaise = 10_000_000L,
                        currencyCode = "INR",
                        createdAtEpochMillis = now - 5_000L,
                        updatedAtEpochMillis = now,
                    ),
                links =
                    listOf(
                        PassbookSavingsGoalLinkEntity(
                            linkId = "link-1",
                            goalId = "goal-linked",
                            linkType = "SMS_ACCOUNT",
                            targetId = "acct-hdfc",
                            allocationCapPaise = 5_000_000L,
                            allocationPercentBps = null,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                        PassbookSavingsGoalLinkEntity(
                            linkId = "link-2",
                            goalId = "goal-linked",
                            linkType = "MANUAL_ACCOUNT",
                            targetId = "man-ppf",
                            allocationCapPaise = null,
                            allocationPercentBps = 5_000,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                        PassbookSavingsGoalLinkEntity(
                            linkId = "link-3",
                            goalId = "goal-linked",
                            linkType = "TAG_RULE",
                            targetId = "emergency",
                            allocationCapPaise = null,
                            allocationPercentBps = null,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
            )
            sourceDb.passbookNetWorthDao().upsertManualAccount(
                PassbookManualAccountEntity(
                    accountId = "loan-1",
                    name = "Home Loan",
                    side = "LIABILITY",
                    category = "HOME_LOAN",
                    currentBalancePaise = 50_000_000L,
                    currencyCode = "INR",
                    aprBps = 875,
                    minimumMonthlyPaymentPaise = 450_000L,
                    createdAtEpochMillis = now - 5_000L,
                    updatedAtEpochMillis = now,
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
            val exportedGoals = mutableListOf<PassbookSavingsGoalBackupRecord>()
            val exportedAccounts = mutableListOf<PassbookManualAccountBackupRecord>()
            deviceSource.passbookSavingsGoals().collect { exportedGoals += it }
            deviceSource.passbookManualAccounts().collect { exportedAccounts += it }

            assertEquals(1, exportedGoals.size)
            assertEquals(3, exportedGoals.first().links.size)
            assertEquals(1, exportedAccounts.size)
            assertEquals(875, exportedAccounts.first().aprBps)
            assertEquals(450_000L, exportedAccounts.first().minimumMonthlyPaymentPaise)

            val archiveFile = tempFolder.newFile("goal_links_debt_planner.psmsbak")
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
                exportedGoals.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookSavingsGoal(it)) }
                exportedAccounts.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookManualAccount(it)) }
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
            val restoredLinks = targetDb.passbookSavingsGoalDao().getAllLinksSnapshot()
            assertEquals(3, restoredLinks.size)
            assertTrue(restoredLinks.any { it.linkType == "SMS_ACCOUNT" && it.allocationCapPaise == 5_000_000L })
            assertTrue(restoredLinks.any { it.linkType == "MANUAL_ACCOUNT" && it.allocationPercentBps == 5_000 })
            assertTrue(
                restoredLinks.any {
                    it.linkType == "TAG_RULE" &&
                        it.targetId == "emergency" &&
                        it.allocationCapPaise == null &&
                        it.allocationPercentBps == null
                },
            )

            val restoredAccounts = targetDb.passbookNetWorthDao().getAllManualAccountsSnapshot()
            assertEquals(1, restoredAccounts.size)
            assertEquals(875, restoredAccounts.first().aprBps)
            assertEquals(450_000L, restoredAccounts.first().minimumMonthlyPaymentPaise)
        }
}
