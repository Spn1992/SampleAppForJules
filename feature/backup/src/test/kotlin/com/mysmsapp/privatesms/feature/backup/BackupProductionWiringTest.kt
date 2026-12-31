package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.OperationApplicationException
import android.content.SharedPreferences
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.DatabaseMigrations
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestoreStagingDirectoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupProductionWiringTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: InMemoryTelephonySmsProvider
    private lateinit var database: PrivateSmsDatabase

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private fun encryptPayloadToPsmsbk01Bytes(
        payload: BackupPayload,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): ByteArray {
        val backupId = java.util.UUID.randomUUID()
        val archiveFile = java.io.File(tempFolder.root, "test-$backupId.psmsbak")
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): java.io.OutputStream = archiveFile.outputStream()

                override fun openInputStream(): java.io.InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
            backupId = backupId,
            createdAtEpochMillis = payload.createdAtEpochMs,
        ) { plaintextSink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextSink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = payload.schemaVersion,
                    backupId = backupId.toString(),
                    createdAtEpochMs = payload.createdAtEpochMs,
                    appVersion = payload.appVersion,
                    settings = payload.settings,
                ),
            )
            payload.messages.forEach { writer.writeRecord(NdjsonArchiveRecord.Sms(it)) }
            payload.mmsMessages.forEach { writer.writeRecord(NdjsonArchiveRecord.Mms(it)) }
            payload.senderRules.forEach { writer.writeRecord(NdjsonArchiveRecord.Rule(it)) }
            payload.reminders.forEach { writer.writeRecord(NdjsonArchiveRecord.Reminder(it)) }
            payload.financeTransactions.forEach { writer.writeRecord(NdjsonArchiveRecord.Finance(it)) }
            writer.flush()
        }
        return archiveFile.readBytes()
    }

    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        application = ApplicationProvider.getApplicationContext()
        smsProvider =
            Robolectric.setupContentProvider(
                InMemoryTelephonySmsProvider::class.java,
                Telephony.Sms.CONTENT_URI.authority,
            )
        database = PrivateSmsDatabase.buildInMemoryForTest(application)
    }

    @After
    fun tearDown() {
        try {
            viewModelStore.clear()
        } finally {
            database.close()
        }
    }

    @Test
    fun legacyPlaintextSecrets_areMigratedToEncryptedStoreAndRemovedFromSharedPreferences() {
        val prefs =
            application.getSharedPreferences(
                SharedPrefsBackupConfigRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            )
        prefs
            .edit()
            .putString(SharedPrefsBackupConfigRepository.KEY_DEFAULT_PASSPHRASE, "legacy-passphrase-123")
            .putString(SharedPrefsBackupConfigRepository.KEY_RECOVERY_KEY, "ABCD-EFGH-JKLM-NPQR")
            .putString(SharedPrefsBackupConfigRepository.KEY_OAUTH_ACCESS_TOKEN, "ya29.legacy_oauth_token")
            .commit()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val encryptedStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("no_backup_secrets"),
                wrappingKeyProvider = { wrappingKey },
            )
        val repo =
            SharedPrefsBackupConfigRepository(
                context = application,
                prefs = prefs,
                credentialStore = encryptedStore,
            )

        // First read triggers migration and immediate plaintext deletion.
        assertEquals("legacy-passphrase-123", String(repo.getPassphraseChars()))
        assertEquals("ABCD-EFGH-JKLM-NPQR", repo.getPrintableRecoveryKey())
        assertEquals("ya29.legacy_oauth_token", repo.getDriveAccessToken())

        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.KEY_DEFAULT_PASSPHRASE))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.KEY_RECOVERY_KEY))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.KEY_OAUTH_ACCESS_TOKEN))

        // Subsequent updates must never write plaintext secrets back to SharedPreferences.
        repo.updatePassphraseChars("rotated-passphrase-456".toCharArray())
        repo.updateDriveAccessToken("ya29.rotated_token")
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.KEY_DEFAULT_PASSPHRASE))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.KEY_RECOVERY_KEY))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.KEY_OAUTH_ACCESS_TOKEN))
        assertEquals("rotated-passphrase-456", String(repo.getPassphraseChars()))
        assertEquals("ya29.rotated_token", repo.getDriveAccessToken())
    }

    @Test
    fun manualBackupAndPersistentRestore_roundTripSmsRulesAndFinanceWithoutDuplicates() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)

                // Populate Telephony.Sms rows.
                smsProvider.seedRow(
                    address = "AX-HDFCBK-S",
                    body = "HDFC Bank Card XX4821 spent INR 2,499.00 at SWIGGY",
                    date = 1_764_900_001_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
                smsProvider.seedRow(
                    address = "+919876543210",
                    body = "See you at 7 PM!",
                    date = 1_764_900_002_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_SENT,
                )

                // Populate SQLCipher/Room PrivateSmsDatabase rows.
                runBlocking {
                    database.scopedMoveRuleDao().upsertRule(
                        ScopedMoveRuleEntity(
                            ruleId = "rule-1",
                            normalizedSender = "HDFCBK",
                            displaySender = "AX-HDFCBK-S",
                            scope = RuleScope.ALL_NON_OTP.name,
                            targetCategory = SmsCategory.TRANSACTIONS.name,
                            customFolderName = null,
                            normalizedTemplateHash = "",
                            scopedCompositeKey = "ALL_NON_OTP:HDFCBK",
                            intentLabelsCsv = "",
                            createdAtEpochMs = 1_764_900_000_000L,
                            updatedAtEpochMs = 1_764_900_005_000L,
                        ),
                    )
                    database.passbookDao().upsertSmsMessages(
                        listOf(
                            SmsMessageMetaEntity(
                                smsId = "msg-1",
                                senderAddress = "AX-HDFCBK-S",
                                previewBody = "HDFC Bank Card XX4821 spent INR 2,499.00 at SWIGGY",
                                timestampEpochMillis = 1_764_900_001_000L,
                                simSlot = 1,
                                category = SmsCategory.TRANSACTIONS.name,
                                createdAt = 1_764_900_001_000L,
                                updatedAt = 1_764_900_001_000L,
                            ),
                        ),
                    )
                    database.passbookDao().upsertTransactions(
                        listOf(
                            FinancialTransactionEntity(
                                id = "pb-1",
                                sourceSmsId = "msg-1",
                                pairedSourceSmsId = null,
                                accountId = "hdfc_4821",
                                counterpartyAccountId = null,
                                institution = "AX-HDFCBK-S",
                                accountKind = AccountKind.BANK_ACCOUNT,
                                last4 = "4821",
                                counterpartyLast4 = null,
                                state = FinancialTransactionState.POSTED_EXPENSE,
                                mandateStatus = MandateLifecycleStatus.NONE,
                                supersededByTransactionId = null,
                                matchedMandateId = null,
                                umnOrMandateRef = null,
                                rrn = null,
                                merchantRaw = "SWIGGY",
                                merchantNormalized = "swiggy",
                                merchantDisplayName = "SWIGGY",
                                amountPaise = 249_900L,
                                maxMandateCapPaise = null,
                                scheduledDebitEpochMillis = null,
                                occurredAtEpochMillis = 1_764_900_001_000L,
                                paymentRail = PaymentRail.CARD,
                                direction = TransactionDirection.DEBIT,
                                reportedBalanceAfterPaise = null,
                                availableLimitAfterPaise = null,
                                confidence = 0.98f,
                                userOverridden = false,
                                createdAt = 1_764_900_001_000L,
                                updatedAt = 1_764_900_001_000L,
                            ),
                        ),
                    )
                }

                val safDir = tempFolder.newFolder("saf_manual_backup")
                val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
                val safGateway =
                    DirectoryBackedSafTreeGateway(safDir).apply {
                        grantPersistablePermission(safUri)
                    }
                val logger = PrivacySafeLogger()
                val safStorage = SafBackupStorage(safGateway, logger)

                val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val credentialStore =
                    KeystoreBackupCredentialStore(
                        noBackupDir = tempFolder.newFolder("no_backup_manual"),
                        wrappingKeyProvider = { wrappingKey },
                    )
                val testIoDispatcher = UnconfinedTestDispatcher(testScheduler)
                val testDispatchers =
                    object : DispatcherProvider {
                        override val io = testIoDispatcher
                        override val default = testIoDispatcher
                        override val main = mainDispatcher
                    }
                val payloadProvider =
                    DeviceBackupPayloadProvider(
                        context = application,
                        databaseProvider = Provider { database },
                        dispatcherProvider = testDispatchers,
                    )
                val prefs = application.getSharedPreferences("manual_backup_test_prefs", Context.MODE_PRIVATE)
                val configRepo =
                    SharedPrefsBackupConfigRepository(
                        context = application,
                        prefs = prefs,
                        credentialStore = credentialStore,
                        payloadProvider = payloadProvider,
                    )
                configRepo.updateSafFolderConfig(
                    SafFolderConfig(
                        treeUri = safUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                )

                val orchestrator =
                    BackupOrchestrator(
                        configRepository = configRepo,
                        safStorage = safStorage,
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config = testArgon2Config,
                        dispatcherProvider = testDispatchers,
                    )
                val viewModel =
                    registerBackupViewModelInStore(
                        viewModelStore,
                        BackupSettingsViewModel(
                            configRepository = configRepo,
                            orchestrator = orchestrator,
                            restoreManager =
                                BackupRestoreManager(
                                    store =
                                        PersistentSmsRestoreStore(
                                            context = application,
                                            databaseProvider = Provider { database },
                                            smsRoleController = FakeSmsRoleController(held = true),
                                            logger = logger,
                                            dispatcherProvider = testDispatchers,
                                        ),
                                    logger = logger,
                                    dispatcherProvider = testDispatchers,
                                ),
                            dispatcherProvider = testDispatchers,
                            options =
                                com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                                    clockEpochMs = { 1_764_910_000_000L },
                                ),
                        ),
                    )

                viewModel.onTriggerBackupNow()
                advanceUntilIdle()

                val status = viewModel.uiState.value.statusMessage
                assertNotNull(status)
                assertTrue("Expected message count in status text, got: $status", status!!.contains("2 messages"))

                val archives = safStorage.listBackups(safUri)
                assertEquals(1, archives.size)
                val archiveBytes = safStorage.openBackupStream(safUri, archives.first().uriString).use { it.readBytes() }
                var smsCount = 0
                var ruleCount = 0
                var financeCount = 0
                StreamingBackupEngine().readAuthenticatedStream(
                    encryptedInputStream = archiveBytes.inputStream(),
                    credential =
                        com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential.Passphrase(
                            configRepo.getPassphraseChars(),
                        ),
                ) { plaintext, _ ->
                    BackupArchiveNdjsonCodec.forEachRecord(plaintext) { record ->
                        when (record) {
                            is NdjsonArchiveRecord.Sms -> smsCount++
                            is NdjsonArchiveRecord.Rule -> ruleCount++
                            is NdjsonArchiveRecord.Finance -> financeCount++
                            else -> Unit
                        }
                    }
                }
                assertEquals(2, smsCount)
                assertEquals(1, ruleCount)
                assertEquals(1, financeCount)

                // Simulate a clean device restore into an empty SMS provider & empty Room database.
                smsProvider.clearAll()
                val restoredDb = PrivateSmsDatabase.buildInMemoryForTest(application)
                try {
                    val persistentStore =
                        PersistentSmsRestoreStore(
                            context = application,
                            databaseProvider = Provider { restoredDb },
                            smsRoleController = FakeSmsRoleController(held = true),
                            logger = logger,
                        )
                    val restoreManager = BackupRestoreManager(persistentStore, logger)

                    val firstRestore =
                        restoreManager.restoreFromArchiveStream(
                            openArchiveStream = { archiveBytes.inputStream() },
                            credential = BackupUnlockCredential.RecoveryKey(configRepo.getPrintableRecoveryKey()),
                        ) as RestoreOutcome.Completed
                    assertEquals(2, firstRestore.summary.messagesInserted)
                    assertEquals(1, firstRestore.summary.rulesMerged)
                    assertEquals(1, firstRestore.summary.financeRecordsMerged)
                    assertEquals(2, smsProvider.rowCount())
                    assertEquals(1, runBlocking { restoredDb.scopedMoveRuleDao().getAllRules().size })
                    assertEquals(1, runBlocking { restoredDb.passbookDao().getTransactionsSnapshot().size })

                    // Simulate app restart & re-restore of the same archive: zero duplicates.
                    val secondStore =
                        PersistentSmsRestoreStore(
                            context = application,
                            databaseProvider = Provider { restoredDb },
                            smsRoleController = FakeSmsRoleController(held = true),
                            logger = logger,
                        )
                    val secondRestore =
                        BackupRestoreManager(secondStore, logger).restoreFromArchiveStream(
                            openArchiveStream = { archiveBytes.inputStream() },
                            credential = BackupUnlockCredential.RecoveryKey(configRepo.getPrintableRecoveryKey()),
                        ) as RestoreOutcome.Completed
                    assertEquals(0, secondRestore.summary.messagesInserted)
                    assertEquals(2, secondRestore.summary.duplicatesSkipped)
                    assertEquals(2, smsProvider.rowCount())
                    assertEquals(1, runBlocking { restoredDb.scopedMoveRuleDao().getAllRules().size })
                    assertEquals(1, runBlocking { restoredDb.passbookDao().getTransactionsSnapshot().size })
                } finally {
                    restoredDb.close()
                }
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun backupWithoutReadSmsPermission_failsWithActionableErrorInsteadOfZeroMessageSuccess() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                Shadows.shadowOf(application).denyPermissions(Manifest.permission.READ_SMS)

                val safDir = tempFolder.newFolder("saf_no_permission")
                val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
                val safGateway =
                    DirectoryBackedSafTreeGateway(safDir).apply {
                        grantPersistablePermission(safUri)
                    }
                val logger = PrivacySafeLogger()
                val safStorage = SafBackupStorage(safGateway, logger)

                val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val credentialStore =
                    KeystoreBackupCredentialStore(
                        noBackupDir = tempFolder.newFolder("no_backup_no_perm"),
                        wrappingKeyProvider = { wrappingKey },
                    )
                val testIoDispatcher = UnconfinedTestDispatcher(testScheduler)
                val testDispatchers =
                    object : DispatcherProvider {
                        override val io = testIoDispatcher
                        override val default = testIoDispatcher
                        override val main = mainDispatcher
                    }
                val payloadProvider =
                    DeviceBackupPayloadProvider(
                        context = application,
                        databaseProvider = Provider { database },
                        dispatcherProvider = testDispatchers,
                    )
                val prefs = application.getSharedPreferences("no_perm_backup_prefs", Context.MODE_PRIVATE)
                val configRepo =
                    SharedPrefsBackupConfigRepository(
                        context = application,
                        prefs = prefs,
                        credentialStore = credentialStore,
                        payloadProvider = payloadProvider,
                    )
                configRepo.updateSafFolderConfig(
                    SafFolderConfig(
                        treeUri = safUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                )

                val orchestrator =
                    BackupOrchestrator(
                        configRepository = configRepo,
                        safStorage = safStorage,
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config = testArgon2Config,
                        dispatcherProvider = testDispatchers,
                    )

                assertThrows(SecurityException::class.java) {
                    runBlocking { orchestrator.runBackupNow(1_764_920_000_000L) }
                }

                val viewModel =
                    registerBackupViewModelInStore(
                        viewModelStore,
                        BackupSettingsViewModel(
                            configRepository = configRepo,
                            orchestrator = orchestrator,
                            restoreManager =
                                BackupRestoreManager(
                                    store =
                                        PersistentSmsRestoreStore(
                                            context = application,
                                            databaseProvider = Provider { database },
                                            smsRoleController = FakeSmsRoleController(held = false),
                                            logger = logger,
                                            dispatcherProvider = testDispatchers,
                                        ),
                                    logger = logger,
                                    dispatcherProvider = testDispatchers,
                                ),
                            dispatcherProvider = testDispatchers,
                        ),
                    )
                viewModel.onTriggerBackupNow()
                advanceUntilIdle()

                val status =
                    viewModel.uiState.value.statusMessage
                        .orEmpty()
                assertTrue("Expected actionable READ_SMS error, got: $status", status.contains("READ_SMS"))
                assertFalse("Must not claim backup verified", status.contains("verified", ignoreCase = true))
                assertTrue("Must not write an empty archive", safStorage.listBackups(safUri).isEmpty())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun crossDeviceRestore_withOverlappingProviderIds_insertsAll50WithoutOverwritesOrFalseConflicts_andReRestoreSkips100Percent() {
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        val logger = PrivacySafeLogger()
        val passphrase = "cross-device-50-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // Device A: 50 SMS messages with local _id 1..50.
        smsProvider.clearAll()
        smsProvider.resetSequence(1L)
        for (i in 1..50) {
            smsProvider.seedRow(
                address = "+91980000${"%04d".format(i)}",
                body = "Device A archived message #$i",
                date = 1_764_800_000_000L + i * 1_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        }
        assertEquals(50, smsProvider.rowCount())

        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
            )
        val deviceAPayload = runBlocking { payloadProvider.collectPayload(1_764_850_000_000L) }
        assertEquals(50, deviceAPayload.messages.size)

        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload = deviceAPayload,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        // Device B: 50 DIFFERENT messages that ALSO have local _id 1..50.
        smsProvider.clearAll()
        smsProvider.resetSequence(1L)
        val deviceBOriginalBodies = mutableListOf<String>()
        for (i in 1..50) {
            val body = "Device B existing local message #$i"
            deviceBOriginalBodies += body
            smsProvider.seedRow(
                address = "+91970000${"%04d".format(i)}",
                body = body,
                date = 1_764_900_000_000L + i * 1_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        }
        assertEquals(50, smsProvider.rowCount())
        smsProvider.resetUpdateCallCount()

        val deviceBDb = PrivateSmsDatabase.buildInMemoryForTest(application)
        try {
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { deviceBDb },
                    smsRoleController = FakeSmsRoleController(held = true),
                    logger = logger,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger)

            // Restore with REQUIRE_USER_CONFIRMATION -> zero false conflict prompts, inserts all 50!
            val firstOutcome =
                runBlocking {
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = { archiveBytes.inputStream() },
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    )
                }
            assertTrue("Expected Completed without false conflicts, got $firstOutcome", firstOutcome is RestoreOutcome.Completed)
            val firstSummary = (firstOutcome as RestoreOutcome.Completed).summary
            assertEquals(50, firstSummary.messagesInserted)
            assertEquals(0, firstSummary.duplicatesSkipped)
            assertEquals(0, firstSummary.conflictsPreserved)
            assertEquals(0, firstSummary.conflictsOverwritten)
            assertEquals(100, smsProvider.rowCount())
            assertEquals(0, smsProvider.updateCallCount())

            // Verify every single original Device B message is untouched.
            val currentBodies = smsProvider.allRows().map { it.body }.toSet()
            for (originalBody in deviceBOriginalBodies) {
                assertTrue("Original Device B message was lost/overwritten: $originalBody", originalBody in currentBodies)
            }

            // Re-restoring the same archive on Device B skips 100% as duplicates and keeps total count unchanged.
            val secondOutcome =
                runBlocking {
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = { archiveBytes.inputStream() },
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    )
                }
            assertTrue("Expected Completed on re-restore, got $secondOutcome", secondOutcome is RestoreOutcome.Completed)
            val secondSummary = (secondOutcome as RestoreOutcome.Completed).summary
            assertEquals(0, secondSummary.messagesInserted)
            assertEquals(50, secondSummary.duplicatesSkipped)
            assertEquals(100, smsProvider.rowCount())
            assertEquals(0, smsProvider.updateCallCount())
        } finally {
            deviceBDb.close()
        }
    }

    @Test
    fun restoreWithoutDefaultSmsRole_returnsRoleRequired_writesZeroRows_andShowsRecoveryPromptInViewModel() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
                val logger = PrivacySafeLogger()
                val passphrase = "role-gate-passphrase".toCharArray()
                val recoveryKey = RecoveryKey.generate()

                smsProvider.clearAll()
                smsProvider.seedRow(
                    address = "+919876543210",
                    body = "Important message that must not silently disappear",
                    date = 1_764_900_001_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
                val payload =
                    DeviceBackupPayloadProvider(
                        context = application,
                        databaseProvider = Provider { database },
                    ).collectPayload(1_764_900_005_000L)
                val archiveBytes =
                    encryptPayloadToPsmsbk01Bytes(
                        payload = payload,
                        passphrase = passphrase,
                        recoveryKey = recoveryKey,
                    )

                smsProvider.clearAll()
                val targetDb = PrivateSmsDatabase.buildInMemoryForTest(application)
                try {
                    val noRoleStore =
                        PersistentSmsRestoreStore(
                            context = application,
                            databaseProvider = Provider { targetDb },
                            smsRoleController = FakeSmsRoleController(held = false),
                            logger = logger,
                        )
                    val restoreManager = BackupRestoreManager(noRoleStore, logger)

                    val outcome =
                        restoreManager.restoreFromArchiveStream(
                            openArchiveStream = { archiveBytes.inputStream() },
                            credential = BackupUnlockCredential.Passphrase(passphrase),
                        )
                    assertTrue("Expected RoleRequired when ROLE_SMS is not held, got $outcome", outcome is RestoreOutcome.RoleRequired)
                    assertEquals(0, smsProvider.rowCount())

                    val safDir = tempFolder.newFolder("saf_no_role")
                    val safGateway = DirectoryBackedSafTreeGateway(safDir)
                    val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    val credentialStore =
                        KeystoreBackupCredentialStore(
                            noBackupDir = tempFolder.newFolder("no_backup_no_role"),
                            wrappingKeyProvider = { wrappingKey },
                        )
                    val prefs = application.getSharedPreferences("no_role_restore_prefs", Context.MODE_PRIVATE)
                    val configRepo =
                        SharedPrefsBackupConfigRepository(
                            context = application,
                            prefs = prefs,
                            credentialStore = credentialStore,
                        )
                    configRepo.updatePassphraseChars(passphrase)
                    val testIoDispatcher = UnconfinedTestDispatcher(testScheduler)
                    val testDispatchers =
                        object : DispatcherProvider {
                            override val io = testIoDispatcher
                            override val default = testIoDispatcher
                            override val main = mainDispatcher
                        }
                    val viewModel =
                        registerBackupViewModelInStore(
                            viewModelStore,
                            BackupSettingsViewModel(
                                configRepository = configRepo,
                                orchestrator =
                                    BackupOrchestrator(
                                        configRepository = configRepo,
                                        safStorage = SafBackupStorage(safGateway, logger),
                                        driveSyncClient = DriveSyncClientFactory.create(logger),
                                        logger = logger,
                                        argon2Config = testArgon2Config,
                                        dispatcherProvider = testDispatchers,
                                    ),
                                restoreManager =
                                    BackupRestoreManager(
                                        store =
                                            PersistentSmsRestoreStore(
                                                context = application,
                                                databaseProvider = Provider { targetDb },
                                                smsRoleController = FakeSmsRoleController(held = false),
                                                logger = logger,
                                                dispatcherProvider = testDispatchers,
                                            ),
                                        logger = logger,
                                        dispatcherProvider = testDispatchers,
                                    ),
                                archiveStreamOpener = { archiveBytes.inputStream() },
                                dispatcherProvider = testDispatchers,
                                options =
                                    com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                                        ioDispatcher = mainDispatcher,
                                    ),
                            ),
                        )

                    viewModel.onRestoreArchiveUriSelected("content://test/role-required.psmsbak")
                    viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.copyOf()))
                    advanceUntilIdle()
                    val status =
                        viewModel.uiState.value.statusMessage
                            .orEmpty()
                    assertTrue(
                        "Expected plain-language default SMS role recovery prompt, got: $status",
                        status.contains("default messaging app", ignoreCase = true),
                    )
                    assertFalse("Must not expose raw ROLE_SMS jargon, got: $status", status.contains("ROLE_SMS"))
                    assertFalse("Must not hardcode MySMSApp branding, got: $status", status.contains("MySMSApp"))
                    assertFalse("Must never show 'Restored N messages' without default SMS role, got: $status", status.contains("Restored"))
                    assertEquals(BackupRetryOperation.RequestDefaultSmsRole, viewModel.uiState.value.failedOperation)
                    assertEquals(null, viewModel.uiState.value.lastRestoreSummary)
                    assertEquals(0, smsProvider.rowCount())
                } finally {
                    targetDb.close()
                }
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun fullMetadataRoundTrip_preservesCategoriesLabelsRemindersPassbookFieldsReadSeenAndSmsTypesAcrossDbReopen() {
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        val logger = PrivacySafeLogger()
        val passphrase = "full-metadata-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        smsProvider.clearAll()
        smsProvider.resetSequence(1L)
        val inboxUnreadId =
            smsProvider.seedRow(
                address = "AX-HDFCBK-S",
                body = "HDFC Bank Card XX4821 spent INR 2,499.00 at SWIGGY",
                date = 1_764_900_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = 0,
                seen = 0,
            )
        smsProvider.seedRow(
            address = "+919876543211",
            body = "Queued outbound message",
            date = 1_764_900_002_000L,
            type = Telephony.Sms.MESSAGE_TYPE_QUEUED,
            read = 1,
            seen = 1,
        )
        smsProvider.seedRow(
            address = "+919876543212",
            body = "Outbox outbound message",
            date = 1_764_900_003_000L,
            type = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
            read = 1,
            seen = 0,
        )
        smsProvider.seedRow(
            address = "+919876543213",
            body = "Failed outbound message",
            date = 1_764_900_004_000L,
            type = Telephony.Sms.MESSAGE_TYPE_FAILED,
            read = 0,
            seen = 1,
        )
        val draftId =
            smsProvider.seedRow(
                address = "+919876543214",
                body = "Draft unsent message",
                date = 1_764_900_005_000L,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
                read = 1,
                seen = 1,
            )

        runBlocking {
            database.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = inboxUnreadId.toString(),
                        category = SmsCategory.TRANSACTIONS.name,
                        customFolderName = null,
                        labelsCsv = "BANKING,CARD",
                        transactionScore = 0.98,
                        promotionScore = 0.01,
                        confidence = 0.99,
                        traiSuffix = "S",
                        traiPriorWeight = 0.2,
                        winningRuleId = "rule_bank_txn",
                        rulePackVersion = "1.0",
                        normalizedTemplateHash = "hash-1",
                        phishingFlagged = false,
                        passbookEligible = true,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = 1_764_900_001_000L,
                    ),
                    ClassificationAuditEntity(
                        messageId = draftId.toString(),
                        category = "Travel",
                        customFolderName = null,
                        labelsCsv = "FLIGHT",
                        transactionScore = 0.0,
                        promotionScore = 0.0,
                        confidence = 1.0,
                        traiSuffix = "NONE",
                        traiPriorWeight = 0.0,
                        winningRuleId = "manual",
                        rulePackVersion = "1.0",
                        normalizedTemplateHash = "",
                        phishingFlagged = false,
                        passbookEligible = false,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = 1_764_900_005_000L,
                    ),
                ),
            )
            database.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-bill-1",
                    reminderType = ReminderType.BILL.name,
                    title = "Pay HDFC Credit Card Bill",
                    eventEpochMillis = 1_765_100_000_000L,
                    amountPaise = 249_900L,
                    referenceCode = "fp-hdfc-bill-1",
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = 1_764_900_001_000L,
                    updatedAtEpochMillis = 1_764_900_001_000L,
                ),
            )
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "fp-hdfc-msg-1",
                        senderAddress = "AX-HDFCBK-S",
                        previewBody = "HDFC Bank Card XX4821 spent INR 2,499.00 at SWIGGY",
                        timestampEpochMillis = 1_764_900_001_000L,
                        simSlot = 1,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = 1_764_900_001_000L,
                        updatedAt = 1_764_900_001_000L,
                    ),
                ),
            )
            database.passbookDao().upsertTransactions(
                listOf(
                    FinancialTransactionEntity(
                        id = "pb-full-1",
                        sourceSmsId = "fp-hdfc-msg-1",
                        pairedSourceSmsId = null,
                        accountId = "hdfc_4821",
                        counterpartyAccountId = null,
                        institution = "AX-HDFCBK-S",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4821",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = "UTR432198765432",
                        merchantRaw = "SWIGGY",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "SWIGGY",
                        amountPaise = 249_900L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = 1_764_900_001_000L,
                        paymentRail = PaymentRail.CARD,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = 12_345_600L,
                        availableLimitAfterPaise = null,
                        confidence = 0.99f,
                        userOverridden = false,
                        createdAt = 1_764_900_001_000L,
                        updatedAt = 1_764_900_001_000L,
                    ),
                ),
            )
        }

        val payload =
            runBlocking {
                DeviceBackupPayloadProvider(
                    context = application,
                    databaseProvider = Provider { database },
                ).collectPayload(1_764_900_010_000L)
            }
        assertEquals(5, payload.messages.size)
        assertEquals(1, payload.reminders.size)
        assertEquals(1, payload.financeTransactions.size)

        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload = payload,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        // Restore onto a clean Device B with a file-backed Room database and offset local _id sequence (starting at 500).
        smsProvider.clearAll()
        smsProvider.resetSequence(500L)
        val dbName = "full_metadata_roundtrip_test.db"
        application.deleteDatabase(dbName)

        val restoredDb =
            Room
                .databaseBuilder(application, PrivateSmsDatabase::class.java, dbName)
                .addMigrations(*DatabaseMigrations.allMigrations)
                .allowMainThreadQueries()
                .build()
        try {
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { restoredDb },
                    smsRoleController = FakeSmsRoleController(held = true),
                    logger = logger,
                )
            val outcome =
                runBlocking {
                    BackupRestoreManager(restoreStore, logger).restoreFromArchiveStream(
                        openArchiveStream = { archiveBytes.inputStream() },
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                    )
                } as RestoreOutcome.Completed
            assertEquals(5, outcome.summary.messagesInserted)
            assertEquals(1, outcome.summary.remindersMerged)
            assertEquals(1, outcome.summary.financeRecordsMerged)
        } finally {
            restoredDb.close()
        }

        // Verify Telephony.Sms rows preserved exact TYPE, READ, and SEEN values.
        val restoredRowsByBody = smsProvider.allRows().associateBy { it.body }
        assertEquals(5, restoredRowsByBody.size)
        val restoredInbox = restoredRowsByBody.getValue("HDFC Bank Card XX4821 spent INR 2,499.00 at SWIGGY")
        assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, restoredInbox.type)
        assertEquals(0, restoredInbox.read)
        assertEquals(0, restoredInbox.seen)
        assertTrue("Expected new local _id >= 500, got ${restoredInbox.id}", restoredInbox.id >= 500L)

        assertEquals(Telephony.Sms.MESSAGE_TYPE_QUEUED, restoredRowsByBody.getValue("Queued outbound message").type)
        val restoredOutbox = restoredRowsByBody.getValue("Outbox outbound message")
        assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, restoredOutbox.type)
        assertEquals(1, restoredOutbox.read)
        assertEquals(0, restoredOutbox.seen)
        val restoredFailed = restoredRowsByBody.getValue("Failed outbound message")
        assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, restoredFailed.type)
        assertEquals(0, restoredFailed.read)
        assertEquals(1, restoredFailed.seen)
        val restoredDraft = restoredRowsByBody.getValue("Draft unsent message")
        assertEquals(Telephony.Sms.MESSAGE_TYPE_DRAFT, restoredDraft.type)

        // Reopen database to verify all metadata survives process restart.
        val reopenedDb =
            Room
                .databaseBuilder(application, PrivateSmsDatabase::class.java, dbName)
                .addMigrations(*DatabaseMigrations.allMigrations)
                .allowMainThreadQueries()
                .build()
        try {
            runBlocking {
                val inboxAudit = reopenedDb.classificationAuditDao().getByMessageId("sms:${restoredInbox.id}")
                assertNotNull("Expected restored audit linked to new local _id ${restoredInbox.id}", inboxAudit)
                assertEquals(SmsCategory.TRANSACTIONS.name, inboxAudit!!.category)
                assertEquals("BANKING,CARD", inboxAudit.labelsCsv)

                val draftAudit = reopenedDb.classificationAuditDao().getByMessageId("sms:${restoredDraft.id}")
                assertNotNull("Expected restored draft audit linked to new local _id ${restoredDraft.id}", draftAudit)
                assertEquals("Travel", draftAudit!!.category)
                assertEquals("FLIGHT", draftAudit.labelsCsv)

                val reminders =
                    reopenedDb
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .map { it.reminder }
                assertEquals(1, reminders.size)
                assertEquals("rem-bill-1", reminders.first().reminderId)
                assertEquals("Pay HDFC Credit Card Bill", reminders.first().title)
                assertEquals(249_900L, reminders.first().amountPaise)
                assertEquals("fp-hdfc-bill-1", reminders.first().referenceCode)

                val passbook = reopenedDb.passbookDao().getTransactionsSnapshot()
                assertEquals(1, passbook.size)
                assertEquals("SWIGGY", passbook.first().merchantDisplayName)
                assertEquals(12_345_600L, passbook.first().reportedBalanceAfterPaise)
                assertEquals("UTR432198765432", passbook.first().rrn)
            }
        } finally {
            reopenedDb.close()
            application.deleteDatabase(dbName)
        }
    }

    private data class DispatcherBackupFixture(
        val safUri: String,
        val stagingDir: File,
        val configRepo: SharedPrefsBackupConfigRepository,
        val safStorage: SafBackupStorage,
        val restoreDb: PrivateSmsDatabase,
        val viewModel: BackupSettingsViewModel,
        val observedPayloadThreads: MutableList<String>,
        val observedSafWriteThreads: MutableList<String>,
        val observedRestoreStreamThreads: MutableList<String>,
        val streamOpenCount: AtomicInteger,
        val setArchiveFile: (File) -> Unit,
    )

    private fun createDispatcherConfigRepo(
        namePrefix: String,
        safUri: String,
        dispatchers: DispatcherProvider,
        observedPayloadThreads: MutableList<String>,
    ): SharedPrefsBackupConfigRepository {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("no_backup_$namePrefix"),
                wrappingKeyProvider = { wrappingKey },
            )
        val realPayloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatchers,
            )
        val recordingPayloadProvider =
            com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider { nowEpochMs ->
                val result = realPayloadProvider.collectPayload(nowEpochMs)
                observedPayloadThreads += Thread.currentThread().name
                result
            }
        val prefs = application.getSharedPreferences("${namePrefix}_prefs", Context.MODE_PRIVATE)
        return SharedPrefsBackupConfigRepository(
            context = application,
            prefs = prefs,
            credentialStore = credentialStore,
            payloadProvider = recordingPayloadProvider,
        ).apply {
            updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = safUri,
                    displayPath = namePrefix,
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )
        }
    }

    private fun createDispatcherBackupFixture(
        namePrefix: String,
        ioDispatcher: CoroutineDispatcher,
        mainDispatcher: CoroutineDispatcher,
        expectedRestoreUri: String? = null,
    ): DispatcherBackupFixture {
        val logger = PrivacySafeLogger()
        val safDir = tempFolder.newFolder("${namePrefix}_saf")
        val stagingDir = tempFolder.newFolder("${namePrefix}_staging")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3A$namePrefix"
        val baseGateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }

        val observedPayloadThreads = Collections.synchronizedList(mutableListOf<String>())
        val observedSafWriteThreads = Collections.synchronizedList(mutableListOf<String>())
        val observedRestoreStreamThreads = Collections.synchronizedList(mutableListOf<String>())
        val dispatchers =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = ioDispatcher
                override val default: CoroutineDispatcher = ioDispatcher
                override val main: CoroutineDispatcher = mainDispatcher
            }
        val recordingSafGateway =
            object : SafTreeGateway by baseGateway {
                override fun openArchiveOutputStream(
                    treeUri: String,
                    fileName: String,
                    epochMs: Long,
                ): com.mysmsapp.privatesms.feature.backup.saf.SafArchiveWriteSession {
                    observedSafWriteThreads += Thread.currentThread().name
                    return baseGateway.openArchiveOutputStream(treeUri, fileName, epochMs)
                }
            }
        val configRepo = createDispatcherConfigRepo(namePrefix, safUri, dispatchers, observedPayloadThreads)
        val safStorage = SafBackupStorage(recordingSafGateway, logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                argon2Config = testArgon2Config,
                dispatcherProvider = dispatchers,
            )
        val restoreDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val restoreManager =
            BackupRestoreManager(
                PersistentSmsRestoreStore(application, Provider { restoreDb }, FakeSmsRoleController(held = true), logger, dispatchers),
                logger,
                dispatcherProvider = dispatchers,
            )
        val streamOpenCount = AtomicInteger(0)
        var archiveFileOnDisk: File? = null
        val viewModel =
            registerBackupViewModelInStore(
                viewModelStore,
                BackupSettingsViewModel(
                    configRepository = configRepo,
                    orchestrator = orchestrator,
                    restoreManager = restoreManager,
                    archiveStreamOpener =
                        BackupArchiveStreamOpener { uriString ->
                            observedRestoreStreamThreads += Thread.currentThread().name
                            streamOpenCount.incrementAndGet()
                            if (expectedRestoreUri != null) assertEquals(expectedRestoreUri, uriString)
                            FileInputStream(requireNotNull(archiveFileOnDisk))
                        },
                    restoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { stagingDir },
                    dispatcherProvider = dispatchers,
                ),
            )
        return DispatcherBackupFixture(
            safUri,
            stagingDir,
            configRepo,
            safStorage,
            restoreDb,
            viewModel,
            observedPayloadThreads,
            observedSafWriteThreads,
            observedRestoreStreamThreads,
            streamOpenCount,
            setArchiveFile = { archiveFileOnDisk = it },
        )
    }

    private fun withTestDispatchers(
        ioThreadName: String,
        mainThreadName: String,
        block: (CoroutineDispatcher, CoroutineDispatcher, java.util.concurrent.ExecutorService) -> Unit,
    ) {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, ioThreadName) }
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, mainThreadName) }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
            block(ioExecutor.asCoroutineDispatcher(), mainDispatcher, mainExecutor)
        } finally {
            tearDownBackupViewModelTest(
                viewModelStore = viewModelStore,
                ioExecutor,
                mainExecutor,
            )
        }
    }

    private fun runOnMainAndMeasureMs(
        mainExecutor: java.util.concurrent.ExecutorService,
        action: () -> Unit,
    ): Double {
        val elapsedNanos = AtomicLong(-1L)
        val failure =
            java.util.concurrent.atomic
                .AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(1)
        mainExecutor.execute {
            try {
                val startNs = System.nanoTime()
                action()
                elapsedNanos.set(System.nanoTime() - startNs)
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                latch.countDown()
            }
        }
        assertTrue("Timed out waiting for main-thread action dispatch", latch.await(15, TimeUnit.SECONDS))
        failure.get()?.let { throw it }
        return elapsedNanos.get() / 1_000_000.0
    }

    @Test
    fun manualBackupAndStreamingRestore_executeOnInjectedIoDispatcher_neverOnMain_andAvoidArchiveByteArrayInUiState() {
        withTestDispatchers("backup-io-test", "backup-main-test") { ioDispatcher, mainDispatcher, mainExecutor ->
            smsProvider.clearAll()
            smsProvider.seedRow(
                address = "+919876543210",
                body = "Dispatcher verified message #1",
                date = 1_764_950_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            val restoreUri = "content://saf/dispatcher-regression.psmsbak"
            val fixture = createDispatcherBackupFixture("dispatcher_regression", ioDispatcher, mainDispatcher, restoreUri)
            try {
                runOnMainAndMeasureMs(mainExecutor) { fixture.viewModel.onTriggerBackupNow() }
                waitForCondition(timeoutMs = 30_000L) {
                    !fixture.viewModel.uiState.value.isBackingUp && fixture.viewModel.uiState.value.statusMessage != null
                }
                assertDispatcherBackupStep(fixture)

                val archives = fixture.safStorage.listBackups(fixture.safUri)
                assertEquals(1, archives.size)
                val archiveFile =
                    File(tempFolder.root, "dispatcher-regression.psmsbak").apply {
                        writeBytes(
                            fixture.safStorage.openBackupStream(fixture.safUri, archives.single().uriString).use { it.readBytes() },
                        )
                    }
                fixture.setArchiveFile(archiveFile)

                smsProvider.clearAll()
                smsProvider.resetSequence(1L)
                smsProvider.seedRow(
                    address = "+919876543210",
                    body = "Conflicting local body before restore",
                    date = 1_764_950_001_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
                val passphrase = fixture.configRepo.getPassphraseChars()
                runOnMainAndMeasureMs(mainExecutor) {
                    fixture.viewModel.onRestoreArchiveUriSelected(uriString = restoreUri, displayName = archiveFile.name)
                    fixture.viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase))
                }
                waitForCondition(timeoutMs = 30_000L) {
                    !fixture.viewModel.uiState.value.isRestoring &&
                        fixture.viewModel.uiState.value.pendingRestoreConfirmation != null
                }
                val pass1OpenCount = assertDispatcherPass1Confirmation(fixture)

                runOnMainAndMeasureMs(mainExecutor) {
                    fixture.viewModel.onResolveRestoreConflict(overwriteExisting = true)
                }
                waitForCondition(timeoutMs = 30_000L) {
                    !fixture.viewModel.uiState.value.isRestoring &&
                        fixture.viewModel.uiState.value.pendingRestoreConfirmation == null
                }
                assertDispatcherPass2Completed(fixture, pass1OpenCount)
            } finally {
                fixture.restoreDb.close()
            }
        }
    }

    private fun assertDispatcherBackupStep(fixture: DispatcherBackupFixture) {
        assertTrue(
            "Expected verified backup status, got ${fixture.viewModel.uiState.value.statusMessage}",
            fixture.viewModel.uiState.value.statusMessage!!
                .contains("1 message"),
        )
        assertTrue("collectPayload must have executed", fixture.observedPayloadThreads.isNotEmpty())
        assertTrue(
            "collectPayload must run on injected IO thread, got ${fixture.observedPayloadThreads}",
            fixture.observedPayloadThreads.all { it.startsWith("backup-io-test") },
        )
        assertTrue("SAF write must have executed", fixture.observedSafWriteThreads.isNotEmpty())
        assertTrue(
            "SAF write must run on injected IO thread, got ${fixture.observedSafWriteThreads}",
            fixture.observedSafWriteThreads.all { it.startsWith("backup-io-test") },
        )
    }

    private fun assertDispatcherPass1Confirmation(fixture: DispatcherBackupFixture): Int {
        val pending = fixture.viewModel.uiState.value.pendingRestoreConfirmation
        assertNotNull("Expected PendingRestoreConfirmation after Pass 1", pending)
        assertEquals(1, pending!!.conflictingMessageCount)
        assertTrue(
            "PendingRestoreConfirmation must store DocumentUri instead of archive ByteArray, got ${pending.archiveSource}",
            pending.archiveSource is RestoreArchiveSource.DocumentUri,
        )
        assertTrue("verifiedPayloadSha256 must be recorded on Pass 1", !pending.verifiedPayloadSha256.isNullOrBlank())
        val pass1OpenCount = fixture.streamOpenCount.get()
        assertTrue("Expected Pass 1 to open archive stream, got $pass1OpenCount", pass1OpenCount >= 1)
        assertTrue(
            "Pass 1 restore stream open must run on injected IO thread, got ${fixture.observedRestoreStreamThreads}",
            fixture.observedRestoreStreamThreads.all { it.startsWith("backup-io-test") },
        )
        return pass1OpenCount
    }

    private fun assertDispatcherPass2Completed(
        fixture: DispatcherBackupFixture,
        pass1OpenCount: Int,
    ) {
        assertTrue(
            "Expected Pass 2 to re-open archive stream (pass1=$pass1OpenCount, total=${fixture.streamOpenCount.get()})",
            fixture.streamOpenCount.get() > pass1OpenCount,
        )
        assertTrue(
            "Pass 2 restore stream open must run on injected IO thread, got ${fixture.observedRestoreStreamThreads}",
            fixture.observedRestoreStreamThreads.all { it.startsWith("backup-io-test") },
        )
        assertEquals("Dispatcher verified message #1", smsProvider.allRows().single().body)
        assertTrue(
            "Staging directory must be clean after restore, found: ${fixture.stagingDir.listFiles()?.map { it.name }}",
            fixture.stagingDir
                .listFiles()
                .orEmpty()
                .isEmpty(),
        )
    }

    private fun seedPopulatedInboxLocalMessages() {
        smsProvider.clearAll()
        smsProvider.resetSequence(1L)
        for (i in 1..500) {
            smsProvider.seedRow(
                address = "+91982000${"%04d".format(i)}",
                body = "Archived exact duplicate message #$i",
                date = 1_765_000_000_000L + i * 1_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        }
        for (i in 501..1_000) {
            smsProvider.seedRow(
                address = "+91982000${"%04d".format(i)}",
                body = "Local edited conflicting body #$i",
                date = 1_765_000_000_000L + i * 1_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        }
        for (i in 1_001..2_000) {
            smsProvider.seedRow(
                address = "+91983000${"%04d".format(i)}",
                body = "Local-only message #$i",
                date = 1_765_100_000_000L + i * 1_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        }
        assertEquals(2_000, smsProvider.rowCount())
    }

    private fun buildPopulatedInboxArchivedMessages(): List<SmsMessageRecord> =
        buildList(2_000) {
            for (i in 1..500) {
                add(
                    SmsMessageRecord(
                        address = "+91982000${"%04d".format(i)}",
                        timestampEpochMs = 1_765_000_000_000L + i * 1_000L,
                        body = "Archived exact duplicate message #$i",
                        isIncoming = true,
                        category = SmsCategory.TRANSACTIONS.name,
                        labels = listOf("BANKING"),
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    ),
                )
            }
            for (i in 501..1_000) {
                add(
                    SmsMessageRecord(
                        address = "+91982000${"%04d".format(i)}",
                        timestampEpochMs = 1_765_000_000_000L + i * 1_000L,
                        body = "Archived canonical body #$i",
                        isIncoming = true,
                        category = SmsCategory.TRANSACTIONS.name,
                        labels = listOf("CONFLICT_RESOLVED"),
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    ),
                )
            }
            for (i in 1_001..2_000) {
                add(
                    SmsMessageRecord(
                        address = "+91984000${"%04d".format(i)}",
                        timestampEpochMs = 1_765_200_000_000L + i * 1_000L,
                        body = "Brand new archived message #$i",
                        isIncoming = true,
                        category = SmsCategory.TRANSACTIONS.name,
                        labels = listOf("RESTORED"),
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    ),
                )
            }
        }

    private fun createAuditCountingDb(auditSelectQueries: AtomicInteger): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback(
                RoomDatabase.QueryCallback { sqlQuery, _ ->
                    val normalized = sqlQuery.trim().uppercase()
                    if (normalized.startsWith("SELECT") && normalized.contains("CLASSIFICATION_AUDIT_RECORDS")) {
                        auditSelectQueries.incrementAndGet()
                    }
                },
                Runnable::run,
            ).build()

    private fun assertPopulatedPass2Results(
        pass2: RestoreOutcome.Completed,
        auditSelectQueries: AtomicInteger,
        instrumentedDb: PrivateSmsDatabase,
    ) {
        assertEquals(1_000, pass2.summary.messagesInserted)
        assertEquals(500, pass2.summary.duplicatesSkipped)
        assertEquals(500, pass2.summary.conflictsOverwritten)
        assertEquals(0, pass2.summary.conflictsPreserved)
        assertEquals(3_000, smsProvider.rowCount())
        assertEquals("Full restore must query Telephony.Sms exactly once", 1, smsProvider.queryCallCount())
        assertEquals("New inserts must use applyBatch, not per-row insert", 0, smsProvider.directInsertCallCount())
        assertTrue(
            "Expected chunked applyBatch IPCs in 15..24 (1000 inserts + 500 batched overwrites), got ${smsProvider.applyBatchCallCount()}",
            smsProvider.applyBatchCallCount() in 15..24,
        )
        assertTrue(
            "Expected batched ClassificationAuditDao SELECTs (<= 16, not 2000), got ${auditSelectQueries.get()}",
            auditSelectQueries.get() in 1..16,
        )
        assertEquals(2_000, runBlocking { instrumentedDb.classificationAuditDao().countAll() })
    }

    @Test
    fun populatedInboxRestore_2000LocalAnd2000Archived_usesSingleScanBatchedWritesAndBatchedAuditLookups() {
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        val logger = PrivacySafeLogger()
        val passphrase = "single-scan-2000-passphrase".toCharArray()
        seedPopulatedInboxLocalMessages()
        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload =
                    BackupPayload(
                        createdAtEpochMs = 1_765_300_000_000L,
                        messages = buildPopulatedInboxArchivedMessages(),
                    ),
                passphrase = passphrase,
                recoveryKey = RecoveryKey.generate(),
            )

        val auditSelectQueries = AtomicInteger(0)
        val instrumentedDb = createAuditCountingDb(auditSelectQueries)
        try {
            val store =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { instrumentedDb },
                    smsRoleController = FakeSmsRoleController(held = true),
                    logger = logger,
                )
            val restoreManager = BackupRestoreManager(store, logger)

            smsProvider.resetCounters()
            val pass1 =
                runBlocking {
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = { archiveBytes.inputStream() },
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    )
                }
            assertTrue("Expected ConfirmationRequired, got $pass1", pass1 is RestoreOutcome.ConfirmationRequired)
            val confirmation = pass1 as RestoreOutcome.ConfirmationRequired
            assertEquals(500, confirmation.conflictingMessageCount)
            assertEquals(2_000, confirmation.totalArchiveMessages)
            assertEquals("Pass 1 must query Telephony.Sms once", 1, smsProvider.queryCallCount())
            assertEquals(0, smsProvider.applyBatchCallCount())
            assertEquals(0, smsProvider.directInsertCallCount())

            smsProvider.resetCounters()
            auditSelectQueries.set(0)
            val pass2 =
                runBlocking {
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = { archiveBytes.inputStream() },
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                    )
                } as RestoreOutcome.Completed
            assertPopulatedPass2Results(pass2, auditSelectQueries, instrumentedDb)
        } finally {
            instrumentedDb.close()
        }
    }

    private fun seedBenchmarkSms(count: Int) {
        smsProvider.clearAll()
        smsProvider.resetSequence(1L)
        for (i in 1..count) {
            smsProvider.seedRow(
                address = "+919800${"%06d".format(i)}",
                body = "Benchmark SMS payload #$i with realistic transaction details INR ${i * 10}.00",
                date = 1_765_000_000_000L + i * 1_000L,
                type = if (i % 2 == 0) Telephony.Sms.MESSAGE_TYPE_INBOX else Telephony.Sms.MESSAGE_TYPE_SENT,
            )
        }
        assertEquals(count, smsProvider.rowCount())
    }

    @Test
    fun manualBackupAndStreamingRestore_2000Messages_keepsMainThreadNonBlocking() {
        withTestDispatchers("backup-bench-io", "backup-bench-main") { ioDispatcher, mainDispatcher, mainExecutor ->
            seedBenchmarkSms(2_000)
            val fixture = createDispatcherBackupFixture("bench_2000", ioDispatcher, mainDispatcher)
            try {
                val backupMainMs = runOnMainAndMeasureMs(mainExecutor) { fixture.viewModel.onTriggerBackupNow() }
                waitForCondition(timeoutMs = 30_000L) {
                    !fixture.viewModel.uiState.value.isBackingUp && fixture.viewModel.uiState.value.statusMessage != null
                }
                assertTrue(
                    "Expected 2000 messages in status, got ${fixture.viewModel.uiState.value.statusMessage}",
                    fixture.viewModel.uiState.value.statusMessage!!
                        .contains("2000 messages"),
                )
                assertBenchmarkBackupThreadsOnIo(fixture)
                assertTrue(
                    "Main-thread wall time for onTriggerBackupNow() must stay non-blocking (<500ms), was ${"%.2f".format(backupMainMs)}ms",
                    backupMainMs < 500.0,
                )

                val benchEntry = fixture.safStorage.listBackups(fixture.safUri).single()
                val archiveFile =
                    File(tempFolder.root, "bench-2000.psmsbak").apply {
                        writeBytes(
                            fixture.safStorage.openBackupStream(fixture.safUri, benchEntry.uriString).use { it.readBytes() },
                        )
                    }
                fixture.setArchiveFile(archiveFile)

                smsProvider.clearAll()
                smsProvider.resetSequence(10_000L)
                assertEquals(0, smsProvider.rowCount())

                val passphrase = fixture.configRepo.getPassphraseChars()
                val restoreMainMs =
                    runOnMainAndMeasureMs(mainExecutor) {
                        fixture.viewModel.onRestoreArchiveUriSelected("content://saf/bench-2000.psmsbak", archiveFile.name)
                        fixture.viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase))
                    }
                waitForCondition(timeoutMs = 30_000L) {
                    !fixture.viewModel.uiState.value.isRestoring &&
                        fixture.viewModel.uiState.value.lastRestoreSummary != null
                }
                assertEquals(
                    2_000,
                    fixture.viewModel.uiState.value.lastRestoreSummary!!
                        .messagesInserted,
                )
                assertEquals(2_000, smsProvider.rowCount())
                assertTrue(
                    "Benchmark restore stream open must run on injected IO thread, got ${fixture.observedRestoreStreamThreads}",
                    fixture.observedRestoreStreamThreads.isNotEmpty() &&
                        fixture.observedRestoreStreamThreads.all { it.startsWith("backup-bench-io") },
                )
                assertTrue(
                    "Main-thread wall time for onUnlockAndRestore() must stay non-blocking (<500ms), was ${"%.2f".format(restoreMainMs)}ms",
                    restoreMainMs < 500.0,
                )
                assertTrue(
                    "Staging directory must be clean after 2,000-message restore",
                    fixture.stagingDir
                        .listFiles()
                        .orEmpty()
                        .isEmpty(),
                )
                println(
                    "[BENCHMARK_2000] backupMainMs=${"%.3f".format(
                        backupMainMs,
                    )} restoreMainMs=${"%.3f".format(restoreMainMs)} archiveBytes=${archiveFile.length()}",
                )
            } finally {
                fixture.restoreDb.close()
            }
        }
    }

    private fun assertBenchmarkBackupThreadsOnIo(fixture: DispatcherBackupFixture) {
        assertTrue(
            "Benchmark payload collection must run on injected IO thread, got ${fixture.observedPayloadThreads}",
            fixture.observedPayloadThreads.isNotEmpty() &&
                fixture.observedPayloadThreads.all { it.startsWith("backup-bench-io") },
        )
        assertTrue(
            "Benchmark SAF write must run on injected IO thread, got ${fixture.observedSafWriteThreads}",
            fixture.observedSafWriteThreads.isNotEmpty() &&
                fixture.observedSafWriteThreads.all { it.startsWith("backup-bench-io") },
        )
    }

    private fun waitForCondition(
        timeoutMs: Long,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Timed out after ${timeoutMs}ms waiting for async condition", predicate())
    }

    @Test
    @Suppress("LongMethod")
    fun applyBatchFallback_onUnsupportedAndOperationApplicationExceptions_insertsAndLinksMetadata() {
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        val logger = PrivacySafeLogger()
        val passphrase = "fallback-batch-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val messages =
            (1..5).map { i ->
                SmsMessageRecord(
                    address = "+91985000${"%04d".format(i)}",
                    timestampEpochMs = 1_765_400_000_000L + i * 1_000L,
                    body = "Fallback insert message #$i",
                    isIncoming = true,
                    category = SmsCategory.TRANSACTIONS.name,
                    labels = listOf("FALLBACK_TAG"),
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            }
        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload = BackupPayload(createdAtEpochMs = 1_765_400_100_000L, messages = messages),
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        val exceptions =
            listOf(
                UnsupportedOperationException("Simulated provider without applyBatch"),
                OperationApplicationException("Simulated binder/transaction failure"),
            )
        for (failure in exceptions) {
            smsProvider.clearAll()
            smsProvider.resetSequence(100L)
            smsProvider.resetCounters()
            smsProvider.failApplyBatchWith = failure

            val targetDb = PrivateSmsDatabase.buildInMemoryForTest(application)
            try {
                val store =
                    PersistentSmsRestoreStore(
                        context = application,
                        databaseProvider = Provider { targetDb },
                        smsRoleController = FakeSmsRoleController(held = true),
                        logger = logger,
                    )
                val outcome =
                    runBlocking {
                        BackupRestoreManager(store, logger).restoreFromArchiveStream(
                            openArchiveStream = { archiveBytes.inputStream() },
                            credential = BackupUnlockCredential.Passphrase(passphrase),
                            conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                        )
                    } as RestoreOutcome.Completed

                assertEquals(5, outcome.summary.messagesInserted)
                assertEquals(5, smsProvider.rowCount())
                assertEquals(1, smsProvider.applyBatchCallCount())
                assertEquals(5, smsProvider.directInsertCallCount())
                assertEquals(5, runBlocking { targetDb.classificationAuditDao().countAll() })
            } finally {
                smsProvider.failApplyBatchWith = null
                targetDb.close()
            }
        }
    }

    @Test
    fun emptyStoreRestore_checksEmptinessOnceAndSkipsConflictScan() {
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        val logger = PrivacySafeLogger()
        val passphrase = "empty-store-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val messages =
            (1..120).map { i ->
                SmsMessageRecord(
                    address = "+91986000${"%04d".format(i)}",
                    timestampEpochMs = 1_765_500_000_000L + i * 1_000L,
                    body = "Fresh device message #$i",
                    isIncoming = true,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            }
        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload = BackupPayload(createdAtEpochMs = 1_765_500_500_000L, messages = messages),
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        smsProvider.clearAll()
        smsProvider.resetCounters()
        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = FakeSmsRoleController(held = true),
                logger = logger,
            )
        assertTrue(runBlocking { store.isSmsStoreEmpty() })
        assertEquals(1, smsProvider.queryCallCount())

        smsProvider.resetCounters()
        val outcome =
            runBlocking {
                BackupRestoreManager(store, logger).restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                )
            } as RestoreOutcome.Completed

        assertEquals(120, outcome.summary.messagesInserted)
        assertEquals(120, smsProvider.rowCount())
        assertEquals(1, smsProvider.queryCallCount())
        assertEquals(2, smsProvider.applyBatchCallCount())
        assertEquals(0, smsProvider.directInsertCallCount())
    }

    @Test
    fun sharedPrefsBackupConfigRepository_defersSharedPreferencesLookupUntilFirstAccess() {
        val getPrefsCalls = AtomicInteger(0)
        val spyContext =
            object : ContextWrapper(application) {
                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences {
                    getPrefsCalls.incrementAndGet()
                    return super.getSharedPreferences(name, mode)
                }
            }
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val encryptedStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("lazy_prefs_secrets"),
                wrappingKeyProvider = { wrappingKey },
            )

        val repo =
            SharedPrefsBackupConfigRepository(
                context = spyContext,
                credentialStore = encryptedStore,
                registerErasureHook = false,
            )
        assertEquals("Constructor must not call getSharedPreferences synchronously", 0, getPrefsCalls.get())

        val initialSchedule = repo.getScheduleConfig()
        assertEquals(1, getPrefsCalls.get())
        assertEquals(BackupScheduleConfig(), initialSchedule)

        val updatedSchedule = BackupScheduleConfig(hourOfDay = 3, minute = 15)
        repo.updateScheduleConfig(updatedSchedule)
        assertEquals(updatedSchedule, repo.getScheduleConfig())
        assertEquals("Subsequent accesses must reuse cached SharedPreferences", 1, getPrefsCalls.get())
    }
}

private class FakeSmsRoleController(
    private val held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = held

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

class InMemoryTelephonySmsProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val address: String,
        val body: String,
        val date: Long,
        val dateSent: Long,
        val type: Int,
        val read: Int,
        val seen: Int,
        val subId: Int,
        val locked: Int,
    )

    private val nextId = AtomicLong(1L)
    private val rows = mutableListOf<Row>()
    private var updates = 0
    private var queries = 0
    private var inserts = 0
    private var directInserts = 0
    private var applyBatches = 0
    private var inApplyBatch = false
    var failApplyBatchWith: Exception? = null

    fun seedRow(
        address: String,
        body: String,
        date: Long,
        type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        read: Int = 1,
        seen: Int = 1,
        subId: Int = 1,
        locked: Int = 0,
    ): Long {
        val id = nextId.getAndIncrement()
        rows += Row(id, address, body, date, date, type, read, seen, subId, locked)
        return id
    }

    fun clearAll() {
        rows.clear()
    }

    fun resetSequence(startId: Long) {
        nextId.set(startId)
    }

    fun resetUpdateCallCount() {
        updates = 0
    }

    fun resetCounters() {
        updates = 0
        queries = 0
        inserts = 0
        directInserts = 0
        applyBatches = 0
    }

    fun updateCallCount(): Int = updates

    fun queryCallCount(): Int = queries

    fun insertCallCount(): Int = inserts

    fun directInsertCallCount(): Int = directInserts

    fun applyBatchCallCount(): Int = applyBatches

    fun allRows(): List<Row> = rows.toList()

    fun rowCount(): Int = rows.size

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queries++
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.SUBSCRIPTION_ID,
                Telephony.Sms.LOCKED,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            cursor.addRow(
                arrayOf<Any>(
                    row.id,
                    row.address,
                    row.body,
                    row.date,
                    row.dateSent,
                    row.type,
                    row.read,
                    row.seen,
                    row.subId,
                    row.locked,
                ),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"

    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
        applyBatches++
        failApplyBatchWith?.let { throw it }
        inApplyBatch = true
        return try {
            super.applyBatch(operations)
        } finally {
            inApplyBatch = false
        }
    }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        inserts++
        if (!inApplyBatch) {
            directInserts++
        }
        val v = values ?: ContentValues()
        val id =
            seedRow(
                address = v.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                body = v.getAsString(Telephony.Sms.BODY).orEmpty(),
                date = v.getAsLong(Telephony.Sms.DATE) ?: 0L,
                type = v.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = v.getAsInteger(Telephony.Sms.READ) ?: 1,
                seen = v.getAsInteger(Telephony.Sms.SEEN) ?: 1,
                subId = v.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: 1,
                locked = v.getAsInteger(Telephony.Sms.LOCKED) ?: 0,
            )
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        updates++
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        val idx = rows.indexOfFirst { it.id == id }
        if (idx < 0 || values == null) return 0
        val current = rows[idx]
        rows[idx] =
            current.copy(
                address = values.getAsString(Telephony.Sms.ADDRESS) ?: current.address,
                body = values.getAsString(Telephony.Sms.BODY) ?: current.body,
                date = values.getAsLong(Telephony.Sms.DATE) ?: current.date,
                type = values.getAsInteger(Telephony.Sms.TYPE) ?: current.type,
                read = values.getAsInteger(Telephony.Sms.READ) ?: current.read,
                seen = values.getAsInteger(Telephony.Sms.SEEN) ?: current.seen,
            )
        return 1
    }
}
