package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafAndWorkManagerAcceptanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun safFolderManager_buildsOpenTreeIntent_persistsUriPermissions_andDetectsAllProviders() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val contentResolver: ContentResolver = context.contentResolver

        val intent = SafBackupFolderManager.createOpenDocumentTreeIntent()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
        val expectedFlags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        assertEquals(expectedFlags, intent.flags and expectedFlags)

        val providerCases =
            listOf(
                "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FSMSBackups" to
                    (SafProviderType.LOCAL_STORAGE to "Documents/SMSBackups (Local)"),
                "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups" to
                    (SafProviderType.SYNCTHING to "Documents/SMSBackups (Syncthing)"),
                "content://org.nextcloud.documents/tree/Backups%2FSMS" to
                    (SafProviderType.NEXTCLOUD to "Backups/SMS (Nextcloud)"),
                "content://com.google.android.apps.docs.storage/tree/acc1%3APrivateSMS" to
                    (SafProviderType.GOOGLE_DRIVE_PROVIDER to "PrivateSMS (Google Drive)"),
            )

        for ((uriStr, expected) in providerCases) {
            val uri = Uri.parse(uriStr)
            val persisted = SafBackupFolderManager.persistSelectedTreeUri(contentResolver, uri)
            assertEquals(expected.first, persisted.providerType)
            assertEquals(expected.second, persisted.formattedFolderLabel)
            assertTrue(persisted.hasPersistedReadWritePermission)
            assertTrue(SafBackupFolderManager.hasPersistedReadWritePermission(contentResolver, uri))
        }
    }

    @Test
    fun safFolderManager_setsInitialUriExtraWhenProvidedAndOmitsWhenNull() {
        val withoutInitialUri = SafBackupFolderManager.createOpenDocumentTreeIntent(initialUri = null)
        assertFalse(withoutInitialUri.hasExtra(DocumentsContract.EXTRA_INITIAL_URI))

        val initialUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FSMSBackups")
        val withInitialUri = SafBackupFolderManager.createOpenDocumentTreeIntent(initialUri = initialUri)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, withInitialUri.action)
        assertEquals(
            initialUri,
            IntentCompat.getParcelableExtra(withInitialUri, DocumentsContract.EXTRA_INITIAL_URI, Uri::class.java),
        )
    }

    @Test
    fun scheduledWorkManagerBackups_runAcross14DaysOffline_verifyArchives_andRotateToKeepLast10() =
        runTest(timeout = 3.minutes) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val safRoot = tempFolder.newFolder("saf_offline_14_days")
            val safGateway = DirectoryBackedSafTreeGateway(safRoot)
            val syncthingUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"
            safGateway.grantPersistablePermission(syncthingUri)

            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(safGateway, logger)

            var simulatedEpochMs = 1_764_900_000_000L
            val passphrase = "offline-saf-passphrase".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode

            val fakeConfigRepo =
                FakeBackupConfigRepository(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = syncthingUri,
                            displayPath = "Documents/SMSBackups",
                            providerType = SafProviderType.SYNCTHING,
                            hasPersistedReadWritePermission = true,
                        ),
                    scheduleConfig =
                        BackupScheduleConfig(
                            frequency = ScheduleFrequency.DAILY,
                            keepLastN = 10,
                            wifiOnlyForDriveMirror = true,
                        ),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                ).apply {
                    networkAvailable = false
                    wifiConnected = false
                }

            val failingIfCalledDriveClient =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> java.io.InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw AssertionError("Drive network client must not be invoked when offline")
                }

            val orchestrator =
                BackupOrchestrator(
                    configRepository = fakeConfigRepo,
                    safStorage = safStorage,
                    driveSyncClient = failingIfCalledDriveClient,
                    logger = logger,
                    argon2Config = testArgon2Config,
                )

            val wmConfig =
                Configuration
                    .Builder()
                    .setMinimumLoggingLevel(Log.ERROR)
                    .setExecutor(SynchronousExecutor())
                    .setWorkerFactory(BackupWorkerFactory(orchestrator) { simulatedEpochMs })
                    .build()
            WorkManagerTestInitHelper.initializeTestWorkManager(context, wmConfig)

            val workManager = WorkManager.getInstance(context)
            BackupScheduler.applySchedule(workManager, fakeConfigRepo.getScheduleConfig())

            val enqueuedInfos =
                workManager
                    .getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME)
                    .get()
            assertEquals(1, enqueuedInfos.size)
            assertTrue(
                enqueuedInfos.first().state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING),
            )

            // Execute 14 consecutive daily scheduled backup runs completely offline.
            for (day in 1..14) {
                simulatedEpochMs += DriveOAuthTokenTracker.MILLIS_PER_DAY
                fakeConfigRepo.messages =
                    (1..day).map { idx ->
                        SmsMessageRecord(
                            address = "VM-SBIINB-T",
                            timestampEpochMs = simulatedEpochMs - idx * 1000L,
                            body = "Synthetic offline message #$idx on day $day",
                            category = "Transactions",
                        )
                    }

                val worker =
                    androidx.work.testing
                        .TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                        .setWorkerFactory(BackupWorkerFactory(orchestrator) { simulatedEpochMs })
                        .build()
                val result = worker.doWork()
                assertEquals("Day $day backup must succeed offline", ListenableWorker.Result.success(), result)
            }

            // Verify rotation kept strictly the newest 10 encrypted .psmsbak files (days 5..14).
            val retainedArchives = safStorage.listBackups(syncthingUri)
            assertEquals(10, retainedArchives.size)

            // Verify the newest PSMSBK01 archive decrypts cleanly via recovery key and contains all 14 messages from Day 14.
            val newestBytes = safStorage.readBackup(syncthingUri, retainedArchives.first().uriString)
            val verifyStore = InMemorySmsRestoreStore()
            val verifyManager = BackupRestoreManager(verifyStore, logger)
            val verifyOutcome =
                verifyManager.restoreFromArchiveBytes(
                    archiveBytes = newestBytes,
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
                ) as RestoreOutcome.Completed
            assertEquals(14, verifyOutcome.summary.messagesInserted)
            assertEquals(14, verifyStore.currentMessages().size)

            // Revoking SAF permission surfaces SecurityException instead of silently succeeding.
            safGateway.revokePersistablePermission(syncthingUri)
            assertThrows(SecurityException::class.java) {
                kotlinx.coroutines.runBlocking {
                    orchestrator.runBackupNow(simulatedEpochMs + 60_000L)
                }
            }
        }

    @Test
    fun secondPhoneCrossKeystoreRestore_deduplicatesAndNeverOverwritesWithoutConfirmation() =
        runTest {
            val logger = PrivacySafeLogger()
            val passphrase = "cross-keystore-passphrase".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode

            // Phone 1 (Keystore SHA-1: AA:BB:CC...) creates encrypted PSMSBK01 .psmsbak archive.
            val msg1 =
                SmsMessageRecord(
                    address = "+91 98765-43210",
                    timestampEpochMs = 1_764_800_000_000L,
                    body = "Flight AI-504 PNR Z9K4M2 departs 06:30",
                    category = "Transactions",
                    labels = listOf("Travel"),
                    isStarred = true,
                    providerMessageId = 101L,
                )
            val msg2 =
                SmsMessageRecord(
                    address = "AX-ICICIB-T",
                    timestampEpochMs = 1_764_810_000_000L,
                    body = "Acct XX9012 credited with INR 15,000.00",
                    category = "Transactions",
                    labels = listOf("Banking"),
                    providerMessageId = 102L,
                )
            val safDir = tempFolder.newFolder("phone1_saf")
            val safUri = "content://com.android.externalstorage.documents/tree/primary%3APhone1"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
            val safStorage = SafBackupStorage(gateway, logger)
            val phone1Repo =
                FakeBackupConfigRepository(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = safUri,
                            displayPath = "Phone1",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                ).apply {
                    messages = listOf(msg1, msg2)
                }
            val phone1Orchestrator =
                BackupOrchestrator(
                    configRepository = phone1Repo,
                    safStorage = safStorage,
                    driveSyncClient =
                        object : DriveSyncClient {
                            override val isSupportedInFlavor: Boolean = false

                            override suspend fun uploadEncryptedArchiveStream(
                                accessToken: String,
                                scopeMode: DriveSyncScopeMode,
                                fileName: String,
                                archiveSizeBytes: Long,
                                openArchiveStream: () -> java.io.InputStream,
                                keepLastN: Int,
                            ): DriveUploadOutcome = DriveUploadOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "offline")
                        },
                    logger = logger,
                    argon2Config = testArgon2Config,
                )
            val phone1Report = phone1Orchestrator.runBackupNow(1_764_820_000_000L)
            val archiveBytes = safStorage.readBackup(safUri, phone1Report.safResult.writtenEntry.uriString)

            // Phone 2 (Newly built sideloaded APK with a brand new signing keystore SHA-1: 11:22:33...)
            // Case A: Empty / partially overlapping store -> deduplicates by (address, timestamp, bodyHash).
            val duplicateWithDifferentFormatting =
                msg1.copy(
                    address = "9876543210",
                    isStarred = false,
                    category = "Personal",
                    labels = emptyList(),
                )
            val phone2Store = InMemorySmsRestoreStore(initialMessages = listOf(duplicateWithDifferentFormatting))
            val restoreManager = BackupRestoreManager(phone2Store, logger)

            val outcome1 =
                restoreManager.restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
                )
            assertTrue(outcome1 is RestoreOutcome.Completed)
            val summary1 = (outcome1 as RestoreOutcome.Completed).summary
            assertEquals(1, summary1.messagesInserted)
            assertEquals(1, summary1.duplicatesSkipped)
            assertEquals(2, phone2Store.currentMessages().size)

            // Case B: Conflicting message at providerMessageId=102L with different body -> NEVER overwrites without confirmation!
            val modifiedExisting = msg2.copy(body = "Existing local SMS on Phone 2 that differs")
            val conflictStore = InMemorySmsRestoreStore(initialMessages = listOf(modifiedExisting))
            val conflictRestoreManager = BackupRestoreManager(conflictStore, logger)

            val unconfirmedOutcome =
                conflictRestoreManager.restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                )
            assertTrue(unconfirmedOutcome is RestoreOutcome.ConfirmationRequired)
            assertEquals(
                "Existing local SMS on Phone 2 that differs",
                conflictStore.currentMessages().single().body,
            )

            // Keeping existing preserves local message while inserting non-conflicting msg1.
            val keepExistingOutcome =
                conflictRestoreManager.restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed
            assertEquals(1, keepExistingOutcome.summary.messagesInserted)
            assertEquals(1, keepExistingOutcome.summary.conflictsPreserved)
            assertTrue(conflictStore.currentMessages().any { it.body == "Existing local SMS on Phone 2 that differs" })

            // Explicit user confirmation allows overwriting conflict.
            val overwriteOutcome =
                conflictRestoreManager.restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                ) as RestoreOutcome.Completed
            assertEquals(1, overwriteOutcome.summary.conflictsOverwritten)
            assertTrue(conflictStore.currentMessages().any { it.body == msg2.body })
        }

    @Test
    fun oauthTokenTrackerAndOrchestrator_surfaceAlertsBeforeDay7_andContinuePrimarySafWhenDriveFails() =
        runTest {
            val issuedAt = 1_764_000_000_000L
            val baseStatus =
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    publishingMode = OAuthPublishingMode.TESTING,
                    tokenIssuedAtEpochMs = issuedAt,
                )

            // Day 2 -> Healthy (no banner)
            assertNull(
                DriveOAuthTokenTracker.evaluateAlert(
                    status = baseStatus,
                    nowEpochMs = issuedAt + 2 * DriveOAuthTokenTracker.MILLIS_PER_DAY,
                ),
            )

            // Day 5 -> Proactive warning BEFORE day 7 ("expires in 2 days (Testing mode)")
            val day5Alert =
                DriveOAuthTokenTracker.evaluateAlert(
                    status = baseStatus,
                    nowEpochMs = issuedAt + 5 * DriveOAuthTokenTracker.MILLIS_PER_DAY,
                )
            assertNotNull(day5Alert)
            assertEquals(DriveTokenHealthState.EXPIRING_SOON, day5Alert?.healthState)
            assertEquals(
                "Google Drive sign-in expires in 2 days. Reconnect soon to keep cloud sync active.",
                day5Alert?.message,
            )

            // invalid_grant -> Alert banner while primary SAF backups continue
            val safDir = tempFolder.newFolder("saf_continues_when_drive_fails")
            val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger)

            val repo =
                FakeBackupConfigRepository(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = safUri,
                            displayPath = "Backups",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                    driveSyncStatus = baseStatus,
                    driveAccessToken = "expired-testing-token",
                ).apply {
                    networkAvailable = true
                    wifiConnected = true
                }

            val revokedDriveClient =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> java.io.InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome =
                        DriveUploadOutcome.Failure(
                            errorType = DriveOAuthErrorType.CLIENT_USER_MISMATCH,
                            diagnosticCode = "sha1_keystore_changed",
                        )
                }

            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = revokedDriveClient,
                    logger = logger,
                    argon2Config = testArgon2Config,
                )

            val report = orchestrator.runBackupNow(issuedAt + 8 * DriveOAuthTokenTracker.MILLIS_PER_DAY)
            assertEquals(1, report.safResult.retainedArchiveCount)
            assertEquals(false, report.driveMirrored)
            assertEquals(DriveOAuthErrorType.CLIENT_USER_MISMATCH, report.driveError)

            val mismatchAlert =
                DriveOAuthTokenTracker.evaluateAlert(
                    status = repo.getDriveSyncStatus(),
                    nowEpochMs = issuedAt + 8 * DriveOAuthTokenTracker.MILLIS_PER_DAY,
                )
            assertNotNull(mismatchAlert)
            assertTrue(mismatchAlert!!.message.contains("Google Drive connection does not match this app installation"))
            assertTrue(mismatchAlert.message.contains("Local folder backups continue"))
        }
}

internal open class FakeBackupConfigRepository(
    private var safFolderConfig: SafFolderConfig? = null,
    private var driveSyncStatus: DriveSyncStatus = DriveSyncStatus(),
    private var scheduleConfig: BackupScheduleConfig = BackupScheduleConfig(),
    private var passphrase: CharArray = "test-passphrase-123".toCharArray(),
    private val recoveryKey: String = RecoveryKey.generate().printableCode,
    private var driveAccessToken: String? = "valid-oauth-token",
) : BackupConfigRepository {
    private var driveRefreshToken: String? = null
    private var driveAccessTokenExpiresAtEpochMs: Long? = null
    private var pendingOAuthRequest: PendingDriveOAuthRequest? = null
    var pendingDriveOAuthRedirectUri: String? = null
    var credentialRecoveryNotice: Boolean = false
    var networkAvailable: Boolean = false
    var wifiConnected: Boolean = false
    var messages: List<SmsMessageRecord> =
        listOf(
            SmsMessageRecord(
                address = "VM-HDFCBK-T",
                timestampEpochMs = 1_764_900_000_000L,
                body = "Synthetic transaction record",
            ),
        )

    override fun getSafFolderConfig(): SafFolderConfig? = safFolderConfig

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        safFolderConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = driveSyncStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveSyncStatus = status
    }

    override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        scheduleConfig = config
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun updatePassphraseChars(passphrase: CharArray) {
        this.passphrase = passphrase.copyOf()
    }

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = driveAccessToken

    override fun updateDriveAccessToken(token: String?) {
        driveAccessToken = token
    }

    override fun getDriveRefreshToken(): String? = driveRefreshToken

    override fun getDriveAccessTokenExpiresAtEpochMs(): Long? = driveAccessTokenExpiresAtEpochMs

    override fun updateDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        driveAccessToken = accessToken
        driveRefreshToken = refreshToken
        driveAccessTokenExpiresAtEpochMs = expiresAtEpochMs
    }

    override fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequest? = pendingOAuthRequest

    override fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequest?) {
        pendingOAuthRequest = request
    }

    override fun consumePendingDriveOAuthRedirectUri(): String? {
        val current = pendingDriveOAuthRedirectUri
        pendingDriveOAuthRedirectUri = null
        return current
    }

    override fun hasPendingDriveOAuthRedirectUri(): Boolean = !pendingDriveOAuthRedirectUri.isNullOrBlank()

    override fun consumeCredentialRecoveryNotice(): Boolean {
        val current = credentialRecoveryNotice
        credentialRecoveryNotice = false
        return current
    }

    override fun isUnmeteredWifiConnected(): Boolean = wifiConnected

    override fun isNetworkAvailable(): Boolean = networkAvailable

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(
            createdAtEpochMs = nowEpochMs,
            messages = messages,
        )
}
