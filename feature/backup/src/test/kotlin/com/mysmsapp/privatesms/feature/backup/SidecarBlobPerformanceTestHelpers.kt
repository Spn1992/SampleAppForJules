package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.Argon2idEngine
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.BouncyCastleArgon2Engine
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal data class CountingBackupHarness(
    val treeUri: String,
    val countingGateway: CountingSafTreeGateway,
    val argon2Calls: AtomicInteger,
    val engine: StreamingBackupEngine,
    val safStorage: SafBackupStorage,
    val logger: PrivacySafeLogger,
    val passphrase: CharArray,
    val recoveryKey: String,
    val repo: BackupConfigRepository,
    val orchestrator: BackupOrchestrator,
)

@Suppress("LongParameterList")
internal fun createCountingBackupHarness(
    safRoot: File,
    passphraseText: String,
    keepLastN: Int,
    argon2Config: Argon2idConfig,
    sourceProvider: (Long) -> StreamingBackupDataSource,
): CountingBackupHarness {
    val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
    val baseGateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
    val countingGateway = CountingSafTreeGateway(baseGateway)
    val logger = PrivacySafeLogger()
    val argon2Calls = AtomicInteger(0)
    val engine = countingStreamingEngine(argon2Calls)
    val safStorage = SafBackupStorage(countingGateway, logger, streamingEngine = engine)
    val passphrase = passphraseText.toCharArray()
    val recoveryKey = RecoveryKey.generate().printableCode
    val repo =
        SimpleStreamingConfigRepo(
            safFolderConfig =
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            scheduleConfig = BackupScheduleConfig(keepLastN = keepLastN, wifiOnlyForDriveMirror = true),
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            sourceProvider = sourceProvider,
        )
    val orchestrator =
        BackupOrchestrator(
            configRepository = repo,
            safStorage = safStorage,
            driveSyncClient = DisabledDriveSyncClient,
            logger = logger,
            argon2Config = argon2Config,
        )
    return CountingBackupHarness(
        treeUri = treeUri,
        countingGateway = countingGateway,
        argon2Calls = argon2Calls,
        engine = engine,
        safStorage = safStorage,
        logger = logger,
        passphrase = passphrase,
        recoveryKey = recoveryKey,
        repo = repo,
        orchestrator = orchestrator,
    )
}

internal fun countingStreamingEngine(argon2Calls: AtomicInteger): StreamingBackupEngine {
    val countingArgon2 =
        Argon2idEngine { passwordUtf8, salt, config, outputLength ->
            argon2Calls.incrementAndGet()
            BouncyCastleArgon2Engine.derive(passwordUtf8, salt, config, outputLength)
        }
    return StreamingBackupEngine(
        envelopeManager =
            DualSlotEnvelopeManager(
                keyDerivation =
                    BackupKeyDerivation(
                        nativeArgon2Engine = countingArgon2,
                        jvmArgon2Engine = countingArgon2,
                    ),
            ),
    )
}

internal fun singleDispatcherProvider(dispatcher: CoroutineDispatcher): DispatcherProvider =
    object : DispatcherProvider {
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val main: CoroutineDispatcher = dispatcher
    }

internal fun twoMessageSource(
    sms1: SmsMessageRecord,
    sms2: SmsMessageRecord,
    nowMs: Long,
): StreamingBackupDataSource =
    object : StreamingBackupDataSource {
        override val createdAtEpochMs: Long = nowMs

        override fun smsMessages(): Flow<SmsMessageRecord> = flowOf(sms1, sms2)

        override fun mmsMessages(): Flow<MmsMessageBackupSource> = emptyFlow()
    }

internal fun smsOnlySource(nowMs: Long): StreamingBackupDataSource =
    object : StreamingBackupDataSource {
        override val createdAtEpochMs: Long = nowMs

        override fun smsMessages(): Flow<SmsMessageRecord> =
            flowOf(
                SmsMessageRecord(
                    address = "+15550009999",
                    timestampEpochMs = nowMs,
                    body = "SMS-only record at $nowMs",
                    isIncoming = true,
                ),
            )

        override fun mmsMessages(): Flow<MmsMessageBackupSource> = emptyFlow()
    }

internal fun mmsGenerationSource(
    nowMs: Long,
    generation: Int,
): StreamingBackupDataSource =
    object : StreamingBackupDataSource {
        override val createdAtEpochMs: Long = nowMs

        override fun smsMessages(): Flow<SmsMessageRecord> =
            flowOf(
                SmsMessageRecord(
                    address = "+15550008888",
                    timestampEpochMs = nowMs,
                    body = "MMS backup SMS #$generation",
                    isIncoming = true,
                ),
            )

        override fun mmsMessages(): Flow<MmsMessageBackupSource> =
            flowOf(
                MmsMessageBackupSource(
                    timestampEpochMs = nowMs,
                    messageBox = 1,
                    messageId = "mms-gen-$generation",
                    subject = "Gen $generation",
                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15550008888")),
                    parts =
                        listOf(
                            MmsPartBackupSource(
                                seq = 0,
                                contentType = "image/jpeg",
                                fileName = "gen_$generation.jpg",
                                openBinaryStream = {
                                    ByteArrayInputStream("mms-blob-payload-generation-$generation".encodeToByteArray())
                                },
                            ),
                        ),
                ),
            )
    }

internal class CountingSafTreeGateway(
    private val delegate: SafTreeGateway,
) : SafTreeGateway by delegate {
    private val archiveOpenCounts = ConcurrentHashMap<String, AtomicInteger>()

    override fun openArchiveInputStream(
        treeUri: String,
        fileUriOrName: String,
    ): InputStream {
        archiveOpenCounts.computeIfAbsent(fileUriOrName) { AtomicInteger(0) }.incrementAndGet()
        return delegate.openArchiveInputStream(treeUri, fileUriOrName)
    }

    fun resetCounts() {
        archiveOpenCounts.clear()
    }

    fun archiveOpensFor(fileUriOrName: String): Int = archiveOpenCounts[fileUriOrName]?.get() ?: 0

    fun totalArchiveOpens(): Int = archiveOpenCounts.values.sumOf { it.get() }
}

private object DisabledDriveSyncClient : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = false

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome = DriveUploadOutcome.Success("unused", "unused", 0)

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> = emptySet()

    override suspend fun blobExists(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): Boolean = false

    override suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome = DriveUploadOutcome.Success("unused", "unused", 0)

    override suspend fun pruneUnreferencedBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        referencedBlobShas: Set<String>,
    ): Int = 0
}

private class SimpleStreamingConfigRepo(
    private var safFolderConfig: SafFolderConfig?,
    private var scheduleConfig: BackupScheduleConfig,
    private val passphrase: CharArray,
    private val recoveryKey: String,
    private val sourceProvider: (Long) -> StreamingBackupDataSource,
) : BackupConfigRepository {
    private var driveSyncStatus: DriveSyncStatus = DriveSyncStatus()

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

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = sourceProvider(nowEpochMs)
}
