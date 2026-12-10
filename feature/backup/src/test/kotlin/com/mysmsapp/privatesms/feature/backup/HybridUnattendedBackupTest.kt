package com.mysmsapp.privatesms.feature.backup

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
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.HybridBackupKeyCodec
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.NoBackupDirHybridKeyStore
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKeyGenerator
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.PendingUnlockAction
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.TelephonyAndDatabaseBackupPayloadProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.GeneralSecurityException
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HybridUnattendedBackupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2Spec = KdfSpec(
        algorithm = KdfAlgorithm.ARGON2ID,
        argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
        argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
        argon2Parallelism = 1,
    )

    @Test
    fun sharedPrefsRepo_wipesLegacyPlaintextSecretsOnInit_andForensicDumpCannotDecryptArchive() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)

        // Seed legacy plaintext keys simulating an upgrade from an older app version
        prefs.edit()
            .putString("backup_passphrase_slot", "legacy-plaintext-passphrase")
            .putString("printable_recovery_key", "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF")
            .putString("drive_oauth_token", "ya29.legacy-plaintext-oauth-token")
            .commit()

        val fakeOAuthStore = object : DriveOAuthTokenStore {
            private var token: String? = null
            override fun getAccessToken(): String? = token
            override fun saveAccessToken(accessToken: String?) {
                this.token = accessToken
            }
            override fun clearAccessToken() {
                this.token = null
            }
        }

        val hybridKeyStore = NoBackupDirHybridKeyStore(context)
        val repo = SharedPrefsBackupConfigRepository(
            context = context,
            hybridKeyStore = hybridKeyStore,
            driveOAuthTokenStore = fakeOAuthStore,
            payloadProvider = { now ->
                BackupPayload(
                    createdAtEpochMs = now,
                    messages = listOf(
                        SmsMessageRecord(
                            address = "VM-HDFCBK-T",
                            timestampEpochMs = now - 1000L,
                            body = "Rs. 9,876.54 debited from A/c XX1234",
                            category = "Transactions",
                        ),
                    ),
                )
            },
        )

        // Legacy plaintext keys must be wiped immediately on initialization
        assertFalse(prefs.contains("backup_passphrase_slot"))
        assertFalse(prefs.contains("printable_recovery_key"))
        assertFalse(prefs.contains("drive_oauth_token"))

        // Configure hybrid backup keys (only public keyset + wrapped bundle saved in noBackupFilesDir)
        val passphrase = "my-strong-hybrid-passphrase".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()
        val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
            passphrase = passphrase.copyOf(),
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastArgon2Spec,
        )
        repo.saveHybridBackupKeys(setup.publicKeysetBytes, setup.wrappedPrivateKeyBundle)
        assertTrue(repo.isHybridEncryptionConfigured())

        // Execute unattended backup
        val safDir = tempFolder.newFolder("forensic_saf")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val safGateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(safGateway, logger)
        repo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = safUri,
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )

        val orchestrator = BackupOrchestrator(
            configRepository = repo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            kdfSpec = fastArgon2Spec,
        )
        val report = orchestrator.runBackupNow(1_765_000_000_000L)
        assertEquals(1, report.safResult.retainedArchiveCount)

        // Forensic scan of SharedPreferences and noBackupFilesDir: ZERO plaintext secrets on disk
        val allPrefValues = prefs.all.entries.joinToString("\n") { "${it.key}=${it.value}" }
        assertFalse(allPrefValues.contains("my-strong-hybrid-passphrase"))
        assertFalse(allPrefValues.contains("legacy-plaintext-passphrase"))
        assertFalse(allPrefValues.contains(recoveryKey))
        assertFalse(allPrefValues.contains("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"))
        assertFalse(allPrefValues.contains("ya29.legacy-plaintext-oauth-token"))

        val noBackupFiles = context.noBackupFilesDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue("Expected hybrid public keyset + wrapped bundle in noBackupFilesDir", noBackupFiles.size >= 2)
        for (file in noBackupFiles) {
            val content = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse("Plaintext passphrase leaked in ${file.name}", content.contains("my-strong-hybrid-passphrase"))
            assertFalse("Plaintext recovery key leaked in ${file.name}", content.contains(recoveryKey))
        }

        // Archive written unattended decrypts ONLY with the user's passphrase or recovery key
        val archiveBytes = safStorage.readBackup(safUri, report.safResult.writtenEntry.uriString)
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = archiveBytes,
                credential = BackupUnlockCredential.Passphrase("attacker-guess".toCharArray()),
            )
        }
        val decrypted = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = archiveBytes,
            credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
        )
        assertEquals("Rs. 9,876.54 debited from A/c XX1234", decrypted.payload.messages.single().body)
    }

    @Test
    fun realTelephonyAndDatabaseProvider_andPersistentRestoreStore_roundTripWithConflictSafety() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeSmsProvider = Robolectric.setupContentProvider(FakeTelephonySmsProvider::class.java, "sms")
        val guard = TelephonyAccessGuard(
            onboardingStateStore = object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)
                override suspend fun markOnboardingCompleted() = Unit
                override suspend fun resetOnboarding() = Unit
            },
            smsRoleController = object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34
                override fun isSmsRoleAvailable(): Boolean = true
                override fun isSmsRoleHeld(): Boolean = true
                override fun isNotificationsPermissionGranted(): Boolean = true
                override fun createRequestSmsRoleIntent(): Intent = Intent()
                override fun createAppInfoSettingsIntent(): Intent = Intent()
            },
        )

        val sourceDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        val targetDb = PrivateSmsDatabase.buildInMemoryForTest(context)

        try {
            // Seed source Telephony.Sms + PrivateSmsDatabase
            fakeSmsProvider.seedRow(
                id = 10L,
                address = "VM-HDFCBK-T",
                date = 1_765_000_000_000L,
                body = "INR 1,250.00 debited at CoffeeHouse",
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            fakeSmsProvider.seedRow(
                id = 11L,
                address = "+919876543210",
                date = 1_765_000_060_000L,
                body = "See you at 7pm",
                type = Telephony.Sms.MESSAGE_TYPE_SENT,
            )
            sourceDb.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity(
                    ruleId = "rule-1",
                    normalizedSender = "VM-HDFCBK-T",
                    displaySender = "VM-HDFCBK-T",
                    scope = RuleScope.ALL_NON_OTP.name,
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = null,
                    normalizedTemplateHash = "",
                    scopedCompositeKey = "ALL_NON_OTP:VM-HDFCBK-T",
                    intentLabelsCsv = "",
                    createdAtEpochMs = 1_765_000_000_000L,
                    updatedAtEpochMs = 1_765_000_000_000L,
                ),
            )
            sourceDb.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "fp-pb-1",
                        senderAddress = "HDFC Bank",
                        previewBody = "INR 1,250.00 debited at CoffeeHouse",
                        timestampEpochMillis = 1_765_000_000_000L,
                        simSlot = 1,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = 1_765_000_000_000L,
                        updatedAt = 1_765_000_000_000L,
                    ),
                ),
            )
            sourceDb.passbookDao().upsertTransactions(
                listOf(
                    FinancialTransactionEntity(
                        id = "pb-1",
                        sourceSmsId = "fp-pb-1",
                        pairedSourceSmsId = null,
                        accountId = "hdfc_1234",
                        counterpartyAccountId = null,
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1234",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = null,
                        merchantRaw = "CoffeeHouse",
                        merchantNormalized = "coffeehouse",
                        merchantDisplayName = "CoffeeHouse",
                        amountPaise = 125_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = 1_765_000_000_000L,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = 950_000L,
                        availableLimitAfterPaise = null,
                        confidence = 0.99f,
                        userOverridden = false,
                        createdAt = 1_765_000_000_000L,
                        updatedAt = 1_765_000_000_000L,
                    ),
                ),
            )

            // Collect real payload
            val payloadProvider = TelephonyAndDatabaseBackupPayloadProvider(
                context = context,
                telephonyAccessGuard = guard,
                databaseProvider = Provider { sourceDb },
            )
            val payload = payloadProvider.invoke(1_765_000_120_000L)
            assertEquals(2, payload.messages.size)
            assertEquals(1, payload.senderRules.size)
            assertEquals(1, payload.financeTransactions.size)

            // Encrypt v2 archive
            val passphrase = "restore-roundtrip-pass".toCharArray()
            val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
                passphrase = passphrase.copyOf(),
                kdfSpec = fastArgon2Spec,
            )
            val archiveBytes = PsmsbakArchiveCodec.encryptArchiveV2(
                payload = payload,
                publicKeysetBytes = setup.publicKeysetBytes,
                wrappedPrivateKeyBundle = setup.wrappedPrivateKeyBundle,
            )

            // Simulate Phone 2 with one existing duplicate and one conflicting row
            fakeSmsProvider.clearAll()
            fakeSmsProvider.seedRow(
                id = 11L,
                address = "+919876543210",
                date = 1_765_000_060_000L,
                body = "Modified local SMS body",
                type = Telephony.Sms.MESSAGE_TYPE_SENT,
            )

            val persistentStore = PersistentSmsRestoreStore(
                context = context,
                telephonyAccessGuard = guard,
                databaseProvider = Provider { targetDb },
            )
            val restoreManager = BackupRestoreManager(persistentStore, PrivacySafeLogger())

            // Must require confirmation on conflict
            val needsConfirm = restoreManager.restoreFromArchiveBytes(
                archiveBytes = archiveBytes,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
            )
            assertTrue(needsConfirm is RestoreOutcome.ConfirmationRequired)

            // Confirmed overwrite restores all rows + rules + finance entries into target DB
            val completed = restoreManager.restoreFromArchiveBytes(
                archiveBytes = archiveBytes,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
            ) as RestoreOutcome.Completed

            assertEquals(1, completed.summary.messagesInserted)
            assertEquals(1, completed.summary.conflictsOverwritten)
            assertEquals(2, persistentStore.currentMessages().size)
            assertTrue(persistentStore.currentMessages().any { it.body == "See you at 7pm" })
            assertEquals(1, targetDb.scopedMoveRuleDao().getAllRules().size)
            assertEquals(1, targetDb.passbookDao().getTransactionsSnapshot().size)
        } finally {
            sourceDb.close()
            targetDb.close()
        }
    }

    @Test
    fun backupSettingsViewModel_interactivePassphraseSetup_restore_andManualDecryptVerify() = runTest {
        val safDir = tempFolder.newFolder("vm_interactive")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val safGateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(safGateway, logger)

        val repo = FakeBackupConfigRepository(
            safFolderConfig = SafFolderConfig(
                treeUri = safUri,
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
            configureHybridKeysByDefault = false,
        )
        val orchestrator = BackupOrchestrator(
            configRepository = repo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            kdfSpec = fastArgon2Spec,
        )
        val restoreStore = InMemorySmsRestoreStore()
        val viewModel = BackupSettingsViewModel(
            configRepository = repo,
            orchestrator = orchestrator,
            restoreManager = BackupRestoreManager(restoreStore, logger),
            safStorage = safStorage,
            kdfSpec = fastArgon2Spec,
        )

        // 1. Setup passphrase interactively -> generates hybrid keys, zeroes passphrase, displays recovery key once
        assertFalse(viewModel.uiState.value.isEncryptionConfigured)
        val passphraseChars = "interactive-setup-pass".toCharArray()
        viewModel.onConfigureBackupPassphrase(passphraseChars)
        assertTrue("Passphrase char array must be zeroized", passphraseChars.all { it == '\u0000' })
        assertTrue(viewModel.uiState.value.isEncryptionConfigured)
        val generatedRecoveryKey = viewModel.uiState.value.printableRecoveryKey
        assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)
        assertTrue(generatedRecoveryKey.isNotBlank())

        // Dismissing recovery key dialog clears the one-time recovery key from UI state
        viewModel.onOpenRecoveryKeyDialog(false)
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        assertEquals("", viewModel.uiState.value.printableRecoveryKey)

        // 2. Run unattended backup using only public keyset
        val report = orchestrator.runBackupNow(1_765_000_200_000L)
        val archiveBytes = safStorage.readBackup(safUri, report.safResult.writtenEntry.uriString)

        // 3. Manual decrypt-verification prompts for passphrase/recovery key
        viewModel.onRequestManualDecryptVerification()
        assertTrue(viewModel.uiState.value.pendingUnlockAction is PendingUnlockAction.VerifyArchive)

        // Wrong passphrase surfaces failure without crashing
        viewModel.onSubmitUnlockCredential(useRecoveryKey = false, secretChars = "wrong-pass".toCharArray())
        assertNotNull(viewModel.uiState.value.statusMessage)

        // Correct recovery key succeeds
        viewModel.onRequestManualDecryptVerification()
        viewModel.onSubmitUnlockCredential(useRecoveryKey = true, secretChars = generatedRecoveryKey.toCharArray())
        assertNull(viewModel.uiState.value.pendingUnlockAction)
        assertTrue(viewModel.uiState.value.statusMessage!!.contains("Decrypt-verified", ignoreCase = true))

        // 4. Interactive restore prompts for credential and restores messages
        viewModel.onRestoreArchiveSelected(archiveBytes)
        assertTrue(viewModel.uiState.value.pendingUnlockAction is PendingUnlockAction.Restore)
        viewModel.onSubmitUnlockCredential(
            useRecoveryKey = false,
            secretChars = "interactive-setup-pass".toCharArray(),
        )
        assertNull(viewModel.uiState.value.pendingUnlockAction)
        assertEquals(1, restoreStore.currentMessages().size)
    }
}

class FakeTelephonySmsProvider : ContentProvider() {
    private data class Row(
        val id: Long,
        var address: String,
        var date: Long,
        var body: String,
        var type: Int,
    )

    private val rows = mutableListOf<Row>()
    private var nextId = 100L

    fun seedRow(id: Long, address: String, date: Long, body: String, type: Int) {
        rows += Row(id, address, date, body, type)
        if (id >= nextId) nextId = id + 1
    }

    fun clearAll() {
        rows.clear()
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection ?: arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE,
            Telephony.Sms.BODY,
            Telephony.Sms.TYPE,
        )
        val cursor = MatrixCursor(cols)
        for (row in rows.sortedBy { it.date }) {
            val values = cols.map { col ->
                when (col) {
                    Telephony.Sms._ID -> row.id
                    Telephony.Sms.ADDRESS -> row.address
                    Telephony.Sms.DATE -> row.date
                    Telephony.Sms.BODY -> row.body
                    Telephony.Sms.TYPE -> row.type
                    else -> null
                }
            }.toTypedArray()
            cursor.addRow(values)
        }
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (values == null) return null
        val id = nextId++
        rows += Row(
            id = id,
            address = values.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
            date = values.getAsLong(Telephony.Sms.DATE) ?: 0L,
            body = values.getAsString(Telephony.Sms.BODY).orEmpty(),
            type = values.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        if (values == null) return 0
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        val existing = rows.firstOrNull { it.id == id } ?: return 0
        existing.address = values.getAsString(Telephony.Sms.ADDRESS) ?: existing.address
        existing.date = values.getAsLong(Telephony.Sms.DATE) ?: existing.date
        existing.body = values.getAsString(Telephony.Sms.BODY) ?: existing.body
        existing.type = values.getAsInteger(Telephony.Sms.TYPE) ?: existing.type
        return 1
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
}
