package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthToken
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.applyDriveScopeModeConfig
import com.mysmsapp.privatesms.feature.backup.ui.persistDriveOAuthOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DestinationChangeWatermarkInvalidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Test
    fun applyDriveScopeModeConfig_clearsWatermarkAndLastSynced_andForcesNextScheduledUpload() =
        runBlocking {
            val baseMs = 1_750_000_000_000L
            val safDir = tempFolder.newFolder("saf-drive-scope-switch")
            val treeUri = "content://tree/drive-scope-switch"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val driveClient = CountingDriveClient()
            val repo = createRepo(treeUri, baseMs)
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            val initial = orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            assertFalse(initial.skippedUnchanged)
            assertTrue(initial.driveMirrored)
            assertNotNull(repo.getLastDriveBackupWatermark())
            assertEquals(baseMs, repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertEquals(1, driveClient.uploadCount.get())

            // Unchanged scheduled run skips before scope switch
            assertTrue(orchestrator.runBackupNow(nowEpochMs = baseMs + 5_000L, trigger = BackupRunTrigger.SCHEDULED).skippedUnchanged)

            // Switch scope mode
            val needsReconsent = applyDriveScopeModeConfig(repo, DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN)
            assertTrue(needsReconsent)
            assertNull(repo.getLastDriveBackupWatermark())
            assertNull(repo.getDriveSyncStatus().remoteFolderId)
            assertNull(repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertEquals(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, repo.getDriveSyncStatus().scopeMode)

            // Re-authorize under new scope
            persistDriveOAuthOutcome(
                result =
                    DriveOAuthResult.Authorized(
                        DriveOAuthToken(
                            accessToken = "new-scope-token",
                            refreshToken = "new-scope-refresh",
                            expiresAtEpochMs = baseMs + 3_600_000L,
                        ),
                    ),
                grantedScopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                configRepository = repo,
                clockEpochMs = { baseMs + 10_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            assertNull(repo.getLastDriveBackupWatermark())
            assertNull(repo.getDriveSyncStatus().lastSyncedEpochMs)

            // Next scheduled run must upload to Drive instead of skipping
            val afterSwitch = orchestrator.runBackupNow(nowEpochMs = baseMs + 20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Scheduled run after Drive scope switch must not skip", afterSwitch.skippedUnchanged)
            assertTrue(afterSwitch.driveMirrored)
            assertEquals(2, driveClient.uploadCount.get())
            assertEquals(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, driveClient.lastScopeMode)
        }

    @Test
    fun persistDriveOAuthOutcome_reconnectionClearsWatermarkRemoteFolderAndLastSynced_andForcesNextScheduledUpload() =
        runBlocking {
            val baseMs = 1_751_000_000_000L
            val safDir = tempFolder.newFolder("saf-drive-reconnect")
            val treeUri = "content://tree/drive-reconnect"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val driveClient = CountingDriveClient()
            val repo = createRepo(treeUri, baseMs)
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            assertNotNull(repo.getLastDriveBackupWatermark())
            assertEquals("folder-1", repo.getDriveSyncStatus().remoteFolderId)
            assertEquals(baseMs, repo.getDriveSyncStatus().lastSyncedEpochMs)

            // Reconnect OAuth (e.g., switching Google accounts or re-consenting)
            persistDriveOAuthOutcome(
                result =
                    DriveOAuthResult.Authorized(
                        DriveOAuthToken(
                            accessToken = "reconnected-token",
                            refreshToken = "reconnected-refresh",
                            expiresAtEpochMs = baseMs + 3_600_000L,
                        ),
                    ),
                grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                configRepository = repo,
                clockEpochMs = { baseMs + 10_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )

            assertNull(repo.getLastDriveBackupWatermark())
            assertNull(repo.getDriveSyncStatus().remoteFolderId)
            assertNull(repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)

            val afterReconnect = orchestrator.runBackupNow(nowEpochMs = baseMs + 20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Scheduled run after Drive OAuth reconnect must not skip", afterReconnect.skippedUnchanged)
            assertTrue(afterReconnect.driveMirrored)
            assertEquals(2, driveClient.uploadCount.get())
        }

    @Test
    fun onSafTreeUriSelected_clearsWatermarkOnDifferentFolder_andPreservesOnSameFolder() =
        runBlocking {
            val baseMs = 1_752_000_000_000L
            val folderA = tempFolder.newFolder("saf-folder-a")
            val folderB = tempFolder.newFolder("saf-folder-b")
            val treeUriA = "content://tree/folder-a"
            val treeUriB = "content://tree/folder-b"
            val gatewayA = DirectoryBackedSafTreeGateway(folderA).apply { grantPersistablePermission(treeUriA) }
            val gatewayB = DirectoryBackedSafTreeGateway(folderB).apply { grantPersistablePermission(treeUriB) }
            val storageA = SafBackupStorage(gateway = gatewayA, logger = PrivacySafeLogger())
            val repo = createRepo(treeUriA, baseMs, driveEnabled = false)
            val orchestratorA = createOrchestrator(repo, storageA, CountingDriveClient())

            // Seed folder A with an archive and watermark
            orchestratorA.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            val originalWatermark = repo.getLastSafBackupWatermark()
            assertNotNull(originalWatermark)

            val viewModel =
                BackupSettingsViewModel(
                    configRepository = repo,
                    orchestrator = orchestratorA,
                    restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), PrivacySafeLogger()),
                    safStorage = storageA,
                    options =
                        BackupSettingsViewModelOptions(
                            clockEpochMs = { baseMs + 5_000L },
                            ioDispatcher = Dispatchers.Unconfined,
                        ),
                )

            // 1. Re-selecting the SAME treeUri preserves the SAF watermark
            viewModel.onSafTreeUriSelected {
                SafFolderConfig(
                    treeUri = treeUriA,
                    displayPath = "Folder A (renewed)",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                    lastVerifiedEpochMs = baseMs,
                )
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(originalWatermark, repo.getLastSafBackupWatermark())
            assertTrue(orchestratorA.runBackupNow(nowEpochMs = baseMs + 10_000L, trigger = BackupRunTrigger.SCHEDULED).skippedUnchanged)

            // 2. Selecting a DIFFERENT treeUri clears the SAF watermark and forces next scheduled backup
            viewModel.onSafTreeUriSelected {
                SafFolderConfig(
                    treeUri = treeUriB,
                    displayPath = "Folder B",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                    lastVerifiedEpochMs = baseMs,
                )
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNull("Switching SAF folder must clear SAF watermark", repo.getLastSafBackupWatermark())

            val storageB = SafBackupStorage(gateway = gatewayB, logger = PrivacySafeLogger())
            val orchestratorB = createOrchestrator(repo, storageB, CountingDriveClient())
            val afterFolderSwitch = orchestratorB.runBackupNow(nowEpochMs = baseMs + 20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Scheduled run after SAF folder switch must not skip", afterFolderSwitch.skippedUnchanged)
            assertEquals(1, storageB.listBackups(treeUriB).size)
        }

    @Test
    fun sharedPrefsRepository_clearsSafWatermarkOnTreeUriChangeOrRemoval() {
        val repo = createSharedPrefsRepo("dest_change_saf_wm_prefs")
        repo.updateSafFolderConfig(safConfig("content://tree/one", "One"))
        repo.updateLastSafBackupWatermark("saf-wm-1")
        assertEquals("saf-wm-1", repo.getLastSafBackupWatermark())

        repo.updateSafFolderConfig(safConfig("content://tree/one", "One Updated", lastVerifiedEpochMs = 1234L))
        assertEquals("saf-wm-1", repo.getLastSafBackupWatermark())

        repo.updateSafFolderConfig(safConfig("content://tree/two", "Two"))
        assertNull(repo.getLastSafBackupWatermark())

        repo.updateLastSafBackupWatermark("saf-wm-2")
        repo.updateSafFolderConfig(null)
        assertNull(repo.getLastSafBackupWatermark())
    }

    @Test
    fun sharedPrefsRepository_clearsDriveWatermarkOnScopeModeChange() {
        val repo = createSharedPrefsRepo("dest_change_drive_wm_prefs")
        repo.updateDriveSyncStatus(
            DriveSyncStatus(
                enabled = true,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                lastSyncedEpochMs = 1000L,
            ),
        )
        repo.updateLastDriveBackupWatermark("drive-wm-1")
        assertEquals("drive-wm-1", repo.getLastDriveBackupWatermark())

        repo.updateDriveSyncStatus(repo.getDriveSyncStatus().copy(lastSyncedEpochMs = 2000L))
        assertEquals("drive-wm-1", repo.getLastDriveBackupWatermark())

        repo.updateDriveSyncStatus(repo.getDriveSyncStatus().copy(scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN))
        assertNull(repo.getLastDriveBackupWatermark())
    }

    private fun createSharedPrefsRepo(prefsName: String): SharedPrefsBackupConfigRepository {
        val context: Application = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credDir = tempFolder.newFolder("${prefsName}_creds")
        val credStore = KeystoreBackupCredentialStore(noBackupDir = credDir, wrappingKeyProvider = { key })
        return SharedPrefsBackupConfigRepository(
            context = context,
            prefs = prefs,
            credentialStore = credStore,
            registerErasureHook = false,
        )
    }

    private fun safConfig(
        treeUri: String,
        displayPath: String,
        lastVerifiedEpochMs: Long? = null,
    ): SafFolderConfig =
        SafFolderConfig(
            treeUri = treeUri,
            displayPath = displayPath,
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = true,
            lastVerifiedEpochMs = lastVerifiedEpochMs,
        )

    @Test
    fun isDriveUpToDate_requiresLastSyncedEpochMsAndMatchingGrantedScopeWhenNonNull() =
        runBlocking {
            val baseMs = 1_753_000_000_000L
            val safDir = tempFolder.newFolder("saf-drive-guard")
            val treeUri = "content://tree/drive-guard"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val driveClient = CountingDriveClient()
            val repo = createRepo(treeUri, baseMs)
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            // Seed SAF + Drive watermarks
            orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            val wm = repo.getLastDriveBackupWatermark()
            assertNotNull(wm)
            assertEquals(1, driveClient.uploadCount.get())

            // 1. grantedScopeMode == null with lastSyncedEpochMs != null still allows skip
            repo.updateDriveSyncStatus(
                repo.getDriveSyncStatus().copy(
                    grantedScopeMode = null,
                    lastSyncedEpochMs = baseMs,
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
            )
            val skippedLegacy = orchestrator.runBackupNow(nowEpochMs = baseMs + 1_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue("Legacy status with grantedScopeMode=null and lastSyncedEpochMs!=null should skip", skippedLegacy.skippedUnchanged)

            // 2. lastSyncedEpochMs == null must NOT skip Drive
            repo.updateDriveSyncStatus(
                repo.getDriveSyncStatus().copy(
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    lastSyncedEpochMs = null,
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
            )
            val uploadedWhenNeverSynced = orchestrator.runBackupNow(nowEpochMs = baseMs + 2_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Drive with lastSyncedEpochMs=null must not skip", uploadedWhenNeverSynced.skippedUnchanged)
            assertEquals(2, driveClient.uploadCount.get())

            // 3. Mismatched grantedScopeMode != scopeMode must NOT skip Drive
            repo.updateDriveSyncStatus(
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                    lastSyncedEpochMs = baseMs + 2_000L,
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
            )
            val uploadedOnScopeMismatch = orchestrator.runBackupNow(nowEpochMs = baseMs + 3_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Drive with mismatched grantedScopeMode must not skip", uploadedOnScopeMismatch.skippedUnchanged)
            assertFalse(uploadedOnScopeMismatch.driveMirrored)
            assertEquals(DriveOAuthErrorType.INSUFFICIENT_SCOPE, uploadedOnScopeMismatch.driveError)
        }

    private fun createRepo(
        treeUri: String,
        baseMs: Long,
        driveEnabled: Boolean = true,
    ): InMemoryDestinationConfigRepo =
        InMemoryDestinationConfigRepo(
            safConfig =
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            driveStatus =
                DriveSyncStatus(
                    enabled = driveEnabled,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                ),
            payloadProvider =
                BackupPayloadProvider {
                    BackupPayload(
                        createdAtEpochMs = baseMs,
                        messages = listOf(SmsMessageRecord("+15550001", baseMs, "Hello")),
                    )
                },
        )

    private fun createOrchestrator(
        repo: BackupConfigRepository,
        storage: SafBackupStorage,
        driveClient: DriveSyncClient,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository = repo,
            safStorage = storage,
            driveSyncClient = driveClient,
            logger = PrivacySafeLogger(),
            argon2Config = fastArgon2,
            dispatcherProvider = immediateDispatchers,
        )
}

private class CountingDriveClient : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    val uploadCount = AtomicInteger(0)
    var lastScopeMode: DriveSyncScopeMode? = null

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome {
        val count = uploadCount.incrementAndGet()
        lastScopeMode = scopeMode
        val bytes = openArchiveStream().use { it.readBytes() }
        check(bytes.isNotEmpty())
        return DriveUploadOutcome.Success(
            fileId = "remote-$count",
            folderId = "folder-$count",
            rotatedOutCount = 0,
            sizeBytes = archiveSizeBytes,
        )
    }
}

private class InMemoryDestinationConfigRepo(
    private var safConfig: SafFolderConfig?,
    private var driveStatus: DriveSyncStatus,
    private val payloadProvider: BackupPayloadProvider,
) : BackupConfigRepository {
    private val passphrase = "dest-change-passphrase!".toCharArray()
    private val recoveryKey = RecoveryKey.generate().printableCode
    private var scheduleConfig =
        BackupScheduleConfig(
            frequency = ScheduleFrequency.DAILY,
            skipScheduledIfUnchanged = true,
            wifiOnlyForDriveMirror = false,
        )
    private var contentSelection = BackupContentSelection()
    private var safWatermark: String? = null
    private var driveWatermark: String? = null
    private var accessToken: String? = "initial-drive-token"
    private var refreshToken: String? = "initial-drive-refresh"
    private var expiresAtEpochMs: Long? = Long.MAX_VALUE

    override fun getSafFolderConfig(): SafFolderConfig? = safConfig

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        safConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        scheduleConfig = config
    }

    override fun getContentSelection(): BackupContentSelection = contentSelection

    override fun updateContentSelection(selection: BackupContentSelection) {
        contentSelection = selection
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = accessToken

    override fun updateDriveAccessToken(token: String?) {
        accessToken = token
    }

    override fun getDriveRefreshToken(): String? = refreshToken

    override fun getDriveAccessTokenExpiresAtEpochMs(): Long? = expiresAtEpochMs

    override fun updateDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        this.accessToken = accessToken
        this.refreshToken = refreshToken
        this.expiresAtEpochMs = expiresAtEpochMs
    }

    override fun getLastSafBackupWatermark(): String? = safWatermark

    override fun updateLastSafBackupWatermark(watermark: String?) {
        safWatermark = watermark
    }

    override fun getLastDriveBackupWatermark(): String? = driveWatermark

    override fun updateLastDriveBackupWatermark(watermark: String?) {
        driveWatermark = watermark
    }

    override fun isUnmeteredWifiConnected(): Boolean = true

    override fun isNetworkAvailable(): Boolean = true

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload = payloadProvider.collectPayload(nowEpochMs)

    override suspend fun computePreExportChangeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String = "constant-watermark-v1"
}
