package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupPassphraseSession
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.BiometricPassphraseVault
import com.mysmsapp.privatesms.core.security.BiometricUnlockResult
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.data.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.data.TelephonyAndDatabaseBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.PassphrasePromptPurpose
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InMemoryPassphraseUnlockAcceptanceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2Config = Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

    @Test
    fun sharedPrefsRepository_purgesLegacyPlaintextSecretsOnStartup_andNeverPersistsPassphrases() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(SharedPrefsBackupConfigRepository.LEGACY_KEY_DEFAULT_PASSPHRASE, "leaked-passphrase")
            .putString(SharedPrefsBackupConfigRepository.LEGACY_KEY_RECOVERY_KEY, "LEAK-ED00-KEY0-1234")
            .putString(SharedPrefsBackupConfigRepository.LEGACY_KEY_OAUTH_ACCESS_TOKEN, "ya29.leaked-token")
            .commit()

        val session = BackupPassphraseSession()
        val repo = SharedPrefsBackupConfigRepository(
            context = context,
            prefs = prefs,
            passphraseSession = session,
        )

        // Legacy plaintext keys must be removed immediately on startup.
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_DEFAULT_PASSPHRASE))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_RECOVERY_KEY))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_OAUTH_ACCESS_TOKEN))

        // Locked session returns null passphrase and recovery key without writing anything to prefs.
        assertNull(repo.getPassphraseChars())
        assertNull(repo.getPrintableRecoveryKey())

        // Unlocking in memory supplies passphrase/recovery key strictly from RAM, never SharedPreferences.
        session.unlockWithPassphrase("ram-only-passphrase".toCharArray())
        assertNotNull(repo.getPassphraseChars())
        assertNotNull(repo.getPrintableRecoveryKey())
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_DEFAULT_PASSPHRASE))
        assertFalse(prefs.contains(SharedPrefsBackupConfigRepository.LEGACY_KEY_RECOVERY_KEY))
        assertTrue(
            "SharedPreferences must never contain any passphrase or recovery key value",
            prefs.all.values.none { it.toString().contains("ram-only-passphrase") },
        )

        session.clear()
        assertNull(repo.getPassphraseChars())
    }

    @Test
    fun scheduledBackupWorker_postsPrivacySafeUnlockNotification_whenSessionIsLocked() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val safDir = tempFolder.newFolder("locked_worker_saf")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val logger = PrivacySafeLogger()
        val session = BackupPassphraseSession()
        val repo = SharedPrefsBackupConfigRepository(
            context = context,
            passphraseSession = session,
        )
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
            safStorage = SafBackupStorage(gateway, logger),
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            argon2Config = fastArgon2Config,
        )
        val notificationDispatcher = AndroidSmsNotificationDispatcher(context)
        val workerFactory = BackupWorkerFactory(
            orchestrator = orchestrator,
            onUnlockRequired = { notificationDispatcher.notifyBackupUnlockRequired() },
        )

        val worker = TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
            .setWorkerFactory(workerFactory)
            .build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(
            (result as ListenableWorker.Result.Success).outputData
                .getBoolean(ScheduledBackupWorker.KEY_UNLOCK_REQUIRED, false),
        )

        val notificationManager = context.getSystemService(NotificationManager::class.java)!!
        val posted = shadowOf(notificationManager).allNotifications
        val backupNotification = posted.firstOrNull {
            it.channelId == NotificationChannelRouter.CHANNEL_BACKUP_STATUS
        }
        assertNotNull("Expected Backup Status unlock notification", backupNotification)
        assertEquals(Notification.VISIBILITY_PRIVATE, backupNotification!!.visibility)
        assertNotNull(backupNotification.publicVersion)
        val publicText = backupNotification.publicVersion.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals("Backup status", publicText)
    }

    @Test
    fun telephonyAndDatabaseStores_roundTripRealSmsAndSqlCipherRecords_throughPsmsbakArchive() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val smsProvider = Robolectric.setupContentProvider(FakeTelephonySmsContentProvider::class.java, "sms")
        smsProvider.clear()

        // Seed Telephony.Sms with two real SMS messages
        smsProvider.insertRow(
            address = "AX-HDFCBK-T",
            date = 1_765_000_000_000L,
            body = "INR 2,500.00 debited from A/c XX4821",
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        smsProvider.insertRow(
            address = "+919876543210",
            date = 1_765_000_060_000L,
            body = "See you at 7pm",
            type = Telephony.Sms.MESSAGE_TYPE_SENT,
        )

        // Seed SQLCipher Room database (in-memory for Robolectric JVM test)
        val sourceDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        sourceDb.scopedMoveRuleDao().upsertRule(
            ScopedMoveRuleEntity.fromModel(
                ScopedMoveRule(
                    ruleId = "rule-1",
                    normalizedSender = "AX-HDFCBK-T",
                    displaySender = "AX-HDFCBK-T",
                    scope = RuleScope.ALL_NON_OTP,
                    targetCategory = SmsCategory.TRANSACTIONS,
                    customFolderName = null,
                    normalizedTemplateHash = "",
                    intentLabels = emptySet(),
                    createdAtEpochMs = 1_765_000_000_000L,
                    updatedAtEpochMs = 1_765_000_000_000L,
                ),
            ),
        )
        sourceDb.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "1",
                    senderAddress = "AX-HDFCBK-T",
                    previewBody = "INR 2,500.00 debited from A/c XX4821",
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
                    id = "tx-1",
                    sourceSmsId = "1",
                    pairedSourceSmsId = null,
                    accountId = "hdfc_4821",
                    counterpartyAccountId = null,
                    institution = "AX-HDFCBK-T",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = "RRN123",
                    merchantRaw = "AMAZON",
                    merchantNormalized = "amazon",
                    merchantDisplayName = "AMAZON",
                    amountPaise = 250_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = 1_765_000_000_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 1.0f,
                    userOverridden = false,
                    createdAt = 1_765_000_000_000L,
                    updatedAt = 1_765_000_000_000L,
                ),
            ),
        )

        val payloadProvider = TelephonyAndDatabaseBackupPayloadProvider(context, sourceDb)
        val payload: BackupPayload = payloadProvider.collectPayload(1_765_000_120_000L)
        assertEquals(2, payload.messages.size)
        assertEquals(1, payload.senderRules.size)
        assertEquals(1, payload.financeTransactions.size)

        val passphrase = "real-payload-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val backupId = java.util.UUID.randomUUID()
        val archiveFile = java.io.File(tempFolder.root, "roundtrip-$backupId.psmsbak")
        val store = object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF
            override fun openOutputStream(): java.io.OutputStream = archiveFile.outputStream()
            override fun openInputStream(): java.io.InputStream = archiveFile.inputStream()
        }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2Config,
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
        val archiveBytes = archiveFile.readBytes()

        // Wipe provider and create fresh target DB simulating restore on a clean device.
        smsProvider.clear()
        val targetDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        val restoreStore = PersistentSmsRestoreStore(context, targetDb)
        val restoreManager = BackupRestoreManager(restoreStore, PrivacySafeLogger())

        val outcome = restoreManager.restoreFromArchiveBytes(
            archiveBytes = archiveBytes,
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
        )
        assertTrue(outcome is RestoreOutcome.Completed)
        val summary = (outcome as RestoreOutcome.Completed).summary
        assertEquals(2, summary.messagesInserted)
        assertEquals(1, summary.rulesMerged)
        assertEquals(1, summary.financeRecordsMerged)

        assertEquals(2, restoreStore.currentMessages().size)
        assertEquals(1, targetDb.scopedMoveRuleDao().getAllRules().size)
        assertEquals(1, targetDb.passbookDao().getTransactionsSnapshot().size)

        sourceDb.close()
        targetDb.close()
    }

    @Test
    fun backupSettingsViewModel_promptsForPassphraseOnBackupAndRestore_handlesBiometricFallback_andWipesOnLeave() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safDir = tempFolder.newFolder("vm_unlock_saf")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val logger = PrivacySafeLogger()

        val invalidatedVault = object : BiometricPassphraseVault {
            private var slotPresent = true
            override fun hasWrappedSlot(): Boolean = slotPresent
            override fun createEncryptCipher(): Cipher? = null
            override fun createDecryptCipher(): Cipher? = null
            override fun wrapPassphrase(passphrase: CharArray, authenticatedCipher: Cipher?): Boolean = false
            override fun unwrapPassphrase(authenticatedCipher: Cipher?): BiometricUnlockResult {
                slotPresent = false
                return BiometricUnlockResult.InvalidatedFallbackRequired
            }
            override fun clearSlot() {
                slotPresent = false
            }
        }

        val session = BackupPassphraseSession(biometricVault = invalidatedVault)
        val repo = SharedPrefsBackupConfigRepository(
            context = context,
            passphraseSession = session,
            payloadProvider = { now ->
                BackupPayload(
                    createdAtEpochMs = now,
                    messages = listOf(
                        com.mysmsapp.privatesms.core.model.SmsMessageRecord(
                            address = "VM-HDFCBK-T",
                            timestampEpochMs = now - 5_000L,
                            body = "Real message for manual backup test",
                        ),
                    ),
                )
            },
        )
        repo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = safUri,
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )

        val safStorage = SafBackupStorage(gateway, logger)
        val orchestrator = BackupOrchestrator(
            configRepository = repo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            argon2Config = fastArgon2Config,
        )
        val restoreStore = com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore()
        val viewModel = BackupSettingsViewModel(
            configRepository = repo,
            orchestrator = orchestrator,
            restoreManager = BackupRestoreManager(restoreStore, logger),
            passphraseSession = session,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // 1. Triggering backup while locked opens the passphrase prompt instead of backing up.
        viewModel.onTriggerBackupNow()
        val prompt = viewModel.uiState.value.passphrasePrompt
        assertNotNull(prompt)
        assertEquals(PassphrasePromptPurpose.MANUAL_BACKUP, prompt!!.purpose)
        assertTrue(prompt.canUseBiometric)

        // 2. Biometric invalidation falls back cleanly to manual passphrase entry without crashing.
        viewModel.onRequestBiometricUnlock()
        assertNotNull(viewModel.uiState.value.biometricFallbackNotice)
        assertFalse(viewModel.uiState.value.passphrasePrompt!!.canUseBiometric)

        // 3. Submitting passphrase unlocks session, runs verified backup, and archives real messages.
        viewModel.onSubmitPassphrasePrompt("interactive-passphrase".toCharArray())
        assertNull(viewModel.uiState.value.passphrasePrompt)
        assertTrue(session.isUnlocked())
        val archives = safStorage.listBackups(safUri)
        assertEquals(1, archives.size)

        // 4. Selecting an archive for restore prompts for passphrase or recovery key.
        val archiveBytes = safStorage.openBackupStream(safUri, archives.first().uriString).use { it.readBytes() }
        viewModel.onRestoreArchiveSelected(archiveBytes)
        val restorePrompt = viewModel.uiState.value.passphrasePrompt
        assertNotNull(restorePrompt)
        assertEquals(PassphrasePromptPurpose.RESTORE_ARCHIVE, restorePrompt!!.purpose)
        assertTrue(restorePrompt.allowRecoveryKey)

        viewModel.onSubmitPassphrasePrompt("interactive-passphrase".toCharArray())
        assertEquals(1, restoreStore.currentMessages().size)

        // 5. Leaving the Backup Settings screen wipes the passphrase from memory.
        viewModel.onLeaveBackupScreen()
        assertFalse(session.isUnlocked())
        assertNull(session.copyPassphraseChars())
        assertFalse(viewModel.uiState.value.isSessionUnlocked)
    }
}

class FakeTelephonySmsContentProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val address: String,
        val date: Long,
        val body: String,
        val type: Int,
        val subId: Int,
    )

    private val rows = mutableListOf<Row>()
    private var nextId = 1L

    fun clear() {
        rows.clear()
        nextId = 1L
    }

    fun insertRow(address: String, date: Long, body: String, type: Int, subId: Int = 1): Long {
        val id = nextId++
        rows += Row(id = id, address = address, date = date, body = body, type = type, subId = subId)
        return id
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = arrayOf(
            BaseColumns._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE,
            Telephony.Sms.BODY,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
        )
        val cursor = MatrixCursor(columns)
        rows.sortedBy { it.date }.forEach { row ->
            cursor.addRow(arrayOf(row.id, row.address, row.date, row.body, row.type, row.subId))
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val id = insertRow(
            address = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
            date = values?.getAsLong(Telephony.Sms.DATE) ?: 0L,
            body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
            type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = values?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: 1,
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
        val targetId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: return 0
        val idx = rows.indexOfFirst { it.id == targetId }
        if (idx < 0 || values == null) return 0
        val existing = rows[idx]
        rows[idx] = existing.copy(
            address = values.getAsString(Telephony.Sms.ADDRESS) ?: existing.address,
            date = values.getAsLong(Telephony.Sms.DATE) ?: existing.date,
            body = values.getAsString(Telephony.Sms.BODY) ?: existing.body,
            type = values.getAsInteger(Telephony.Sms.TYPE) ?: existing.type,
        )
        return 1
    }
}
