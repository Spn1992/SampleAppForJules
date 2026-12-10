package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.HybridBackupKeyCodec
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.NoBackupDirHybridKeyStore
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupProductionWiringTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: InMemoryTelephonySmsProvider
    private lateinit var database: PrivateSmsDatabase

    private val testArgon2Spec = KdfSpec(
        algorithm = KdfAlgorithm.ARGON2ID,
        argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
        argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
        argon2Parallelism = 1,
    )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(
            InMemoryTelephonySmsProvider::class.java,
            Telephony.Sms.CONTENT_URI.authority,
        )
        database = PrivateSmsDatabase.buildInMemoryForTest(application)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun legacyPlaintextSecrets_areWipedFromSharedPreferencesAndNeverWrittenBack() {
        val prefs = application.getSharedPreferences(
            SharedPrefsBackupConfigRepository.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        prefs.edit()
            .putString(SharedPrefsBackupConfigRepository.LEGACY_KEY_DEFAULT_PASSPHRASE, "legacy-passphrase-123")
            .putString(SharedPrefsBackupConfigRepository.LEGACY_KEY_RECOVERY_KEY, "ABCD-EFGH-JKLM-NPQR")
            .putString(SharedPrefsBackupConfigRepository.LEGACY_KEY_OAUTH_ACCESS_TOKEN, "ya29.legacy_oauth_token")
            .commit()

        val fakeOAuthStore = object : DriveOAuthTokenStore {
            private var token: String? = null
            override fun getAccessToken(): String? = token
            override fun saveAccessToken(accessToken: String?) {
                token = accessToken
            }
            override fun clearAccessToken() {
                token = null
            }
        }
        val hybridKeyStore = NoBackupDirHybridKeyStore(application)
        val repo = SharedPrefsBackupConfigRepository(
            context = application,
            hybridKeyStore = hybridKeyStore,
            driveOAuthTokenStore = fakeOAuthStore,
            prefs = prefs,
        )

        // Initialization immediately wipes all legacy plaintext secret keys.
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_DEFAULT_PASSPHRASE))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_RECOVERY_KEY))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_OAUTH_ACCESS_TOKEN))

        // Saving hybrid keys and OAuth tokens must never write plaintext secrets back to SharedPreferences.
        val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
            passphrase = "rotated-passphrase-456".toCharArray(),
            kdfSpec = testArgon2Spec,
        )
        repo.saveHybridBackupKeys(setup.publicKeysetBytes, setup.wrappedPrivateKeyBundle)
        repo.saveDriveAccessToken("ya29.rotated_token")

        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_DEFAULT_PASSPHRASE))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_RECOVERY_KEY))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_OAUTH_ACCESS_TOKEN))
        assertTrue(repo.isHybridEncryptionConfigured())
        assertEquals("ya29.rotated_token", repo.getDriveAccessToken())
    }

    @Test
    fun manualBackupAndPersistentRestore_roundTripSmsRulesAndFinanceWithoutDuplicates() = runTest {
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
            val safGateway = DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(safUri)
            }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(safGateway, logger)

            val hybridKeyStore = NoBackupDirHybridKeyStore(application)
            val payloadProvider = DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
            )
            val prefs = application.getSharedPreferences("manual_backup_test_prefs", Context.MODE_PRIVATE)
            val configRepo = SharedPrefsBackupConfigRepository(
                context = application,
                hybridKeyStore = hybridKeyStore,
                prefs = prefs,
                payloadProvider = payloadProvider::collectPayload,
            )
            val passphrase = "production-wiring-passphrase"
            val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
                passphrase = passphrase.toCharArray(),
                kdfSpec = testArgon2Spec,
            )
            configRepo.saveHybridBackupKeys(setup.publicKeysetBytes, setup.wrappedPrivateKeyBundle)
            configRepo.updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = safUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )

            val orchestrator = BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                kdfSpec = testArgon2Spec,
            )
            val accessGuard = TelephonyAccessGuard(
                smsRoleController = FakeSmsRoleController(held = true),
                onboardingStateStore = FakeOnboardingStateStore(OnboardingCompletionState.Completed),
            )
            val viewModel = BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(
                    store = PersistentSmsRestoreStore(
                        context = application,
                        telephonyAccessGuard = accessGuard,
                        databaseProvider = Provider { database },
                    ),
                    logger = logger,
                ),
                safStorage = safStorage,
                clockEpochMs = { 1_764_910_000_000L },
                kdfSpec = testArgon2Spec,
            )

            viewModel.onTriggerBackupNow()
            advanceUntilIdle()

            val status = viewModel.uiState.value.statusMessage
            assertNotNull(status)
            assertTrue("Expected message count in status text, got: $status", status!!.contains("2 messages"))

            val archives = safStorage.listBackups(safUri)
            assertEquals(1, archives.size)
            val archiveBytes = safStorage.openBackupStream(safUri, archives.first().uriString).use { it.readBytes() }
            val decrypted = PsmsbakArchiveCodec.decryptPayloadFromStream(
                inputStream = archiveBytes.inputStream(),
                credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                stagingDirectory = tempFolder.newFolder("decrypt_staging"),
            )
            assertEquals(2, decrypted.payload.messages.size)
            assertEquals(1, decrypted.payload.senderRules.size)
            assertEquals(1, decrypted.payload.financeTransactions.size)

            // Simulate a clean device restore into an empty SMS provider & empty Room database.
            smsProvider.clearAll()
            val restoredDb = PrivateSmsDatabase.buildInMemoryForTest(application)
            try {
                val persistentStore = PersistentSmsRestoreStore(
                    context = application,
                    telephonyAccessGuard = accessGuard,
                    databaseProvider = Provider { restoredDb },
                )
                val restoreManager = BackupRestoreManager(persistentStore, logger)

                val firstRestore = restoreManager.restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = BackupUnlockCredential.RecoveryKey(setup.printableRecoveryKey),
                ) as RestoreOutcome.Completed
                assertEquals(2, firstRestore.summary.messagesInserted)
                assertEquals(1, firstRestore.summary.rulesMerged)
                assertEquals(1, firstRestore.summary.financeRecordsMerged)
                assertEquals(2, smsProvider.rowCount())
                assertEquals(1, runBlocking { restoredDb.scopedMoveRuleDao().getAllRules().size })
                assertEquals(1, runBlocking { restoredDb.passbookDao().getTransactionsSnapshot().size })

                // Simulate app restart & re-restore of the same archive: zero duplicates.
                val secondStore = PersistentSmsRestoreStore(
                    context = application,
                    telephonyAccessGuard = accessGuard,
                    databaseProvider = Provider { restoredDb },
                )
                val secondRestore = BackupRestoreManager(secondStore, logger).restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = BackupUnlockCredential.RecoveryKey(setup.printableRecoveryKey),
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
            Dispatchers.resetMain()
        }
    }

    @Test
    fun backupWithoutReadSmsPermission_failsWithActionableErrorInsteadOfZeroMessageSuccess() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            Shadows.shadowOf(application).denyPermissions(Manifest.permission.READ_SMS)

            val safDir = tempFolder.newFolder("saf_no_permission")
            val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val safGateway = DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(safUri)
            }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(safGateway, logger)

            val hybridKeyStore = NoBackupDirHybridKeyStore(application)
            val payloadProvider = DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
            )
            val prefs = application.getSharedPreferences("no_perm_backup_prefs", Context.MODE_PRIVATE)
            val configRepo = SharedPrefsBackupConfigRepository(
                context = application,
                hybridKeyStore = hybridKeyStore,
                prefs = prefs,
                payloadProvider = payloadProvider::collectPayload,
            )
            val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
                passphrase = "no-perm-test-passphrase".toCharArray(),
                kdfSpec = testArgon2Spec,
            )
            configRepo.saveHybridBackupKeys(setup.publicKeysetBytes, setup.wrappedPrivateKeyBundle)
            configRepo.updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = safUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )

            val orchestrator = BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                kdfSpec = testArgon2Spec,
            )

            assertThrows(SecurityException::class.java) {
                runBlocking { orchestrator.runBackupNow(1_764_920_000_000L) }
            }

            val accessGuard = TelephonyAccessGuard(
                smsRoleController = FakeSmsRoleController(held = false),
                onboardingStateStore = FakeOnboardingStateStore(OnboardingCompletionState.Completed),
            )
            val viewModel = BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(
                    store = PersistentSmsRestoreStore(
                        context = application,
                        telephonyAccessGuard = accessGuard,
                        databaseProvider = Provider { database },
                    ),
                    logger = logger,
                ),
                safStorage = safStorage,
                kdfSpec = testArgon2Spec,
            )
            viewModel.onTriggerBackupNow()
            advanceUntilIdle()

            val status = viewModel.uiState.value.statusMessage.orEmpty()
            assertTrue("Expected actionable READ_SMS error, got: $status", status.contains("READ_SMS"))
            assertFalse("Must not claim backup verified", status.contains("verified", ignoreCase = true))
            assertTrue("Must not write an empty archive", safStorage.listBackups(safUri).isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }
}

private class FakeSmsRoleController(private val held: Boolean) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34
    override fun isSmsRoleAvailable(): Boolean = true
    override fun isSmsRoleHeld(): Boolean = held
    override fun isNotificationsPermissionGranted(): Boolean = true
    override fun createRequestSmsRoleIntent(): Intent = Intent()
    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

private class FakeOnboardingStateStore(initial: OnboardingCompletionState) : OnboardingStateStore {
    private val state = MutableStateFlow(initial)
    override val completionState: StateFlow<OnboardingCompletionState> = state
    override suspend fun markOnboardingCompleted() {
        state.value = OnboardingCompletionState.Completed
    }
    override suspend fun resetOnboarding() {
        state.value = OnboardingCompletionState.Incomplete
    }
}

class InMemoryTelephonySmsProvider : ContentProvider() {
    private data class Row(
        val id: Long,
        val address: String,
        val body: String,
        val date: Long,
        val dateSent: Long,
        val type: Int,
        val subId: Int,
        val locked: Int,
    )

    private val nextId = AtomicLong(1L)
    private val rows = mutableListOf<Row>()

    fun seedRow(
        address: String,
        body: String,
        date: Long,
        type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        subId: Int = 1,
        locked: Int = 0,
    ): Long {
        val id = nextId.getAndIncrement()
        rows += Row(id, address, body, date, date, type, subId, locked)
        return id
    }

    fun clearAll() {
        rows.clear()
    }

    fun rowCount(): Int = rows.size

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
            Telephony.Sms.LOCKED,
        )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            cursor.addRow(
                arrayOf(
                    row.id,
                    row.address,
                    row.body,
                    row.date,
                    row.dateSent,
                    row.type,
                    row.subId,
                    row.locked,
                ),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val v = values ?: ContentValues()
        val id = seedRow(
            address = v.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
            body = v.getAsString(Telephony.Sms.BODY).orEmpty(),
            date = v.getAsLong(Telephony.Sms.DATE) ?: 0L,
            type = v.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = v.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: 1,
            locked = v.getAsInteger(Telephony.Sms.LOCKED) ?: 0,
        )
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        val idx = rows.indexOfFirst { it.id == id }
        if (idx < 0 || values == null) return 0
        val current = rows[idx]
        rows[idx] = current.copy(
            address = values.getAsString(Telephony.Sms.ADDRESS) ?: current.address,
            body = values.getAsString(Telephony.Sms.BODY) ?: current.body,
            date = values.getAsLong(Telephony.Sms.DATE) ?: current.date,
            type = values.getAsInteger(Telephony.Sms.TYPE) ?: current.type,
        )
        return 1
    }
}
