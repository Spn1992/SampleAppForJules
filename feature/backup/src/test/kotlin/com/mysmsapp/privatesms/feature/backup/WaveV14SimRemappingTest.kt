package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

class WaveV14SimRemappingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun remapper_matchesByIccidEvenWhenSlotIndicesAndCarriersSwap() {
        val sourceSims =
            listOf(
                SimSubscriptionBackupRecord(
                    subscriptionId = 11,
                    simSlotIndex = 0,
                    carrierName = "Jio 4G",
                    displayName = "Jio",
                    iccId = "8991000000000000001",
                ),
                SimSubscriptionBackupRecord(
                    subscriptionId = 22,
                    simSlotIndex = 1,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    iccId = "8991000000000000002",
                ),
            )
        val targetSims =
            listOf(
                SimSubscriptionBackupRecord(
                    subscriptionId = 41,
                    simSlotIndex = 1,
                    carrierName = "Jio True5G",
                    displayName = "Jio 5G",
                    iccId = "8991000000000000001",
                ),
                SimSubscriptionBackupRecord(
                    subscriptionId = 52,
                    simSlotIndex = 0,
                    carrierName = "Airtel IN",
                    displayName = "Airtel 5G",
                    iccId = "8991000000000000002",
                ),
            )

        val remapper = SimSubscriptionRemapper(sourceSims, targetSims)

        assertEquals(41, remapper.resolveTargetSim(11)?.subscriptionId)
        assertEquals(52, remapper.resolveTargetSim(22)?.subscriptionId)
        assertNull(remapper.resolveTargetSim(99))
    }

    @Test
    fun remapper_matchesByCarrierAndSlotOrUniqueCarrierWhenIccidMissing() {
        val sourceSims =
            listOf(
                SimSubscriptionBackupRecord(10, simSlotIndex = 0, carrierName = "T-Mobile", displayName = "Work", iccId = null),
                SimSubscriptionBackupRecord(20, simSlotIndex = 1, carrierName = "Verizon", displayName = "Personal", iccId = null),
            )
        val targetSims =
            listOf(
                SimSubscriptionBackupRecord(100, simSlotIndex = 0, carrierName = "Verizon", displayName = "Verizon", iccId = null),
                SimSubscriptionBackupRecord(200, simSlotIndex = 1, carrierName = "T-Mobile", displayName = "T-Mobile", iccId = null),
            )

        val remapper = SimSubscriptionRemapper(sourceSims, targetSims)

        assertEquals(200, remapper.resolveTargetSim(10)?.subscriptionId)
        assertEquals(100, remapper.resolveTargetSim(20)?.subscriptionId)
    }

    @Test
    fun remapper_fallsBackToSlotIndexAndPreservesUnmatchedIdsCleanly() {
        val sourceSims =
            listOf(
                SimSubscriptionBackupRecord(3, simSlotIndex = 0, carrierName = "OldCarrierA", displayName = "SIM 1", iccId = null),
                SimSubscriptionBackupRecord(4, simSlotIndex = 1, carrierName = "OldCarrierB", displayName = "SIM 2", iccId = null),
            )
        val targetSims =
            listOf(
                SimSubscriptionBackupRecord(77, simSlotIndex = 0, carrierName = "NewCarrierX", displayName = "SIM 1", iccId = null),
            )

        val remapper = SimSubscriptionRemapper(sourceSims, targetSims)

        assertEquals(77, remapper.resolveTargetSim(3)?.subscriptionId)
        assertNull(remapper.resolveTargetSim(4))
    }

    @Test
    fun remapper_legacyArchiveWithoutSimMetadata_preservesOriginalIdsAndSettings() {
        val targetSims =
            listOf(
                SimSubscriptionBackupRecord(77, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio", iccId = "899100001"),
            )
        val remapper = SimSubscriptionRemapper(sourceSims = emptyList(), targetSims = targetSims)

        assertNull(remapper.resolveTargetSim(11))
        val settings = mapOf("sms_signature_sim_11" to "Sent from SIM 1", "theme" to "dark")
        assertEquals(settings, remapper.remapSettings(settings))
    }

    @Test
    fun androidBackupSimMetadataProvider_delegatesToActiveSimProviderAndPreservesIccIdAndPermissionState() {
        val fakeSlots =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 11,
                    simSlotIndex = 0,
                    carrierName = "Jio",
                    displayName = "Jio 5G",
                    isDefaultSms = true,
                    countryIso = "IN",
                    isEmbedded = false,
                    iccId = "8991000000000000001",
                ),
                ActiveSimSlot(
                    subscriptionId = 22,
                    simSlotIndex = 1,
                    carrierName = "Airtel",
                    displayName = "Airtel eSIM",
                    isDefaultSms = false,
                    countryIso = "IN",
                    isEmbedded = true,
                    iccId = null,
                ),
            )
        val grantedProvider =
            AndroidBackupSimMetadataProvider(
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> = fakeSlots

                    override fun getDefaultSmsSubscriptionId(): Int = 11
                },
            )
        val snapshot = grantedProvider.loadActiveSimSubscriptionsSnapshot()
        assertTrue(snapshot.hasPhoneStatePermission)
        assertEquals(2, snapshot.activeSims.size)
        assertEquals(
            SimSubscriptionBackupRecord(
                subscriptionId = 11,
                simSlotIndex = 0,
                carrierName = "Jio",
                displayName = "Jio 5G",
                iccId = "8991000000000000001",
                countryIso = "IN",
                isEmbedded = false,
                isDefaultSms = true,
            ),
            snapshot.activeSims[0],
        )
        assertNull(snapshot.activeSims[1].iccId)
        assertTrue(snapshot.activeSims[1].isEmbedded)

        val deniedProvider =
            AndroidBackupSimMetadataProvider(
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = false

                    override fun getActiveSims(): List<ActiveSimSlot> = fakeSlots

                    override fun getDefaultSmsSubscriptionId(): Int = 11
                },
            )
        val deniedSnapshot = deniedProvider.loadActiveSimSubscriptionsSnapshot()
        assertEquals(false, deniedSnapshot.hasPhoneStatePermission)
        assertTrue(deniedSnapshot.activeSims.isEmpty())
    }

    @Test
    fun streamingBackupAndRestore_exportsSimMetadataAndRemapsMessagesScheduledAndSignatures() =
        runBlocking {
            val sourceSims =
                listOf(
                    SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "8991000000000000011"),
                    SimSubscriptionBackupRecord(22, 1, "Airtel", "Airtel", "8991000000000000022"),
                )
            val targetSims =
                listOf(
                    SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio Target", "8991000000000000011"),
                    SimSubscriptionBackupRecord(52, 0, "Airtel 5G", "Airtel Target", "8991000000000000022"),
                )
            val passphrase = "sim-remap-test-passphrase!".toCharArray()
            val baseSource = StreamingBackupDataSource.fromPayload(buildMultiSimPayload())
            val streamingSource =
                object : StreamingBackupDataSource by baseSource {
                    override suspend fun loadSimSubscriptions(): List<SimSubscriptionBackupRecord> = sourceSims

                    override fun pendingScheduledSms(): Flow<PendingScheduledSmsBackupRecord> = flowOf(buildScheduledRecord())
                }

            val archiveBytes = runBackupAndReadBytes("saf_sim_remap", passphrase, streamingSource)
            assertTrue("Backup archive should be non-empty", archiveBytes.isNotEmpty())

            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = PrivacySafeLogger(),
                    simMetadataProvider = BackupSimMetadataProvider { targetSims },
                )

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                )

            assertTrue("Expected RestoreOutcome.Completed, got $outcome", outcome is RestoreOutcome.Completed)
            assertEquals(listOf(41), restoreStore.currentMessages().map { it.simSlot })
            assertEquals(listOf(52), restoreStore.currentMmsMessages().map { it.simSlot })
            assertEquals(listOf(41), restoreStore.restoredVaultTrashSms().map { it.subscriptionId })
            assertEquals(listOf(41), restoreStore.restoredVaultTrashSms().map { it.subId })
            assertEquals(listOf(52), restoreStore.restoredVaultTrashMms().map { it.subscriptionId })
            assertEquals(listOf(52), restoreStore.restoredVaultTrashMms().map { it.pdu.subId })
            assertEquals(41, restoreStore.restoredPendingScheduledSms().single().subId)
            assertEquals("SIM 2 · Jio 5G", restoreStore.restoredPendingScheduledSms().single().simLabel)
            assertEquals("-- Jio Sig", restoreStore.restoredSettings()["sms_signature_sim_41"])
            assertEquals("-- Airtel Sig", restoreStore.restoredSettings()["sms_signature_sim_52"])
            assertNull(restoreStore.restoredSettings()["sms_signature_sim_11"])
            assertNull(restoreStore.restoredSettings()["sms_signature_sim_22"])
        }

    @Test
    fun legacyArchiveWithoutSimMetadata_restoresCleanlyWithoutBreakingSubIds() =
        runBlocking {
            val payload =
                BackupPayload(
                    createdAtEpochMs = 1_765_000_000_000L,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "+919800000001",
                                timestampEpochMs = 1_765_000_001_000L,
                                body = "Legacy SMS",
                                isIncoming = true,
                                simSlot = 7,
                            ),
                        ),
                    settings = mapOf("sms_signature_sim_7" to "-- Legacy Sig"),
                )
            val passphrase = "legacy-sim-test-passphrase!".toCharArray()
            val archiveBytes =
                runBackupAndReadBytes(
                    folderName = "saf_legacy_sim",
                    passphrase = passphrase,
                    streamingSource = StreamingBackupDataSource.fromPayload(payload),
                )

            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = PrivacySafeLogger(),
                    simMetadataProvider =
                        BackupSimMetadataProvider {
                            listOf(SimSubscriptionBackupRecord(99, 0, "Jio", "Jio", "8991"))
                        },
                )
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                )

            assertTrue("Expected RestoreOutcome.Completed, got $outcome", outcome is RestoreOutcome.Completed)
            assertEquals(listOf(7), restoreStore.currentMessages().map { it.simSlot })
            assertEquals("-- Legacy Sig", restoreStore.restoredSettings()["sms_signature_sim_7"])
        }

    private suspend fun runBackupAndReadBytes(
        folderName: String,
        passphrase: CharArray,
        streamingSource: StreamingBackupDataSource,
    ): ByteArray {
        val safRoot = tempFolder.newFolder(folderName)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val logger = PrivacySafeLogger()
        val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
        val safStorage = SafBackupStorage(gateway, logger)
        val configRepo =
            InMemorySimBackupConfigRepository(
                safConfig =
                    SafFolderConfig(
                        treeUri = treeUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                passphrase = passphrase,
                streamingSource = streamingSource,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config = fastArgon2,
            )
        val runResult = orchestrator.runBackupNow(nowEpochMs = 1_765_000_000_000L)
        return gateway.openArchiveInputStream(treeUri, runResult.safResult.writtenEntry.name).use { it.readBytes() }
    }

    private fun buildMultiSimPayload(): BackupPayload =
        BackupPayload(
            createdAtEpochMs = 1_765_000_000_000L,
            messages =
                listOf(
                    SmsMessageRecord(
                        address = "+919800000001",
                        timestampEpochMs = 1_765_000_001_000L,
                        body = "SMS on source SIM 11",
                        isIncoming = true,
                        simSlot = 11,
                    ),
                ),
            mmsMessages =
                listOf(
                    MmsMessageRecord(
                        timestampEpochMs = 1_765_000_002_000L,
                        messageBox = 1,
                        subject = "MMS on source SIM 22",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+919800000002")),
                        parts = listOf(MmsPartRecord(contentType = "text/plain", inlineText = "Hello MMS")),
                        simSlot = 22,
                    ),
                ),
            vaultTrashSmsMessages = listOf(buildVaultTrashSmsRecord()),
            vaultTrashMmsMessages = listOf(buildVaultTrashMmsRecord()),
            settings =
                mapOf(
                    "sms_signature_sim_11" to "-- Jio Sig",
                    "sms_signature_sim_22" to "-- Airtel Sig",
                ),
        )

    private fun buildVaultTrashSmsRecord(): VaultTrashSmsRecord =
        VaultTrashSmsRecord(
            originalMessageMetaId = 3L,
            threadId = 10L,
            address = "+919800000003",
            storageState = "VAULT_OWNED",
            timestampMillis = 1_765_000_003_000L,
            createdAtMillis = 1_765_000_003_000L,
            updatedAtMillis = 1_765_000_003_000L,
            subscriptionId = 11,
            simSlot = 11,
            subId = 11,
            body = "Vault SMS",
        )

    private fun buildVaultTrashMmsRecord(): VaultTrashMmsRecord =
        VaultTrashMmsRecord(
            originalMessageMetaId = 4L,
            threadId = 10L,
            address = "+919800000004",
            storageState = "TRASH_OWNED",
            timestampMillis = 1_765_000_004_000L,
            createdAtMillis = 1_765_000_004_000L,
            updatedAtMillis = 1_765_000_004_000L,
            subscriptionId = 22,
            simSlot = 22,
            pdu = ArchivedMmsPduRecord(subId = 22),
        )

    private fun buildScheduledRecord(): PendingScheduledSmsBackupRecord =
        PendingScheduledSmsBackupRecord(
            scheduleUuid = "sched-sim-11",
            conversationId = 10L,
            recipientAddress = "+919800000001",
            recipientDisplayName = "Alice",
            bodyText = "Scheduled message",
            subId = 11,
            simLabel = "Jio",
            scheduledForEpochMillis = 1_766_000_000_000L,
            createdAtEpochMillis = 1_765_000_000_000L,
            updatedAtEpochMillis = 1_765_000_000_000L,
        )

    private class InMemorySimBackupConfigRepository(
        private var safConfig: SafFolderConfig?,
        private val passphrase: CharArray,
        private val streamingSource: StreamingBackupDataSource,
    ) : BackupConfigRepository {
        private val recoveryKey = RecoveryKey.generate().printableCode
        private var driveStatus = DriveSyncStatus()
        private var schedule = BackupScheduleConfig()
        private var contentSelection = BackupContentSelection()

        override fun getSafFolderConfig(): SafFolderConfig? = safConfig

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            safConfig = config
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

        override fun updateDriveSyncStatus(status: DriveSyncStatus) {
            driveStatus = status
        }

        override fun getScheduleConfig(): BackupScheduleConfig = schedule

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            schedule = config
        }

        override fun getContentSelection(): BackupContentSelection = contentSelection

        override fun updateContentSelection(selection: BackupContentSelection) {
            contentSelection = selection
        }

        override fun getPassphraseChars(): CharArray = passphrase.copyOf()

        override fun updatePassphraseChars(passphrase: CharArray) = Unit

        override fun getPrintableRecoveryKey(): String = recoveryKey

        override fun getDriveAccessToken(): String? = null

        override fun updateDriveAccessToken(token: String?) = Unit

        override fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequest? = null

        override fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequest?) = Unit

        override fun consumePendingDriveOAuthRedirectUri(): String? = null

        override fun hasPendingDriveOAuthRedirectUri(): Boolean = false

        override fun isUnmeteredWifiConnected(): Boolean = false

        override fun isNetworkAvailable(): Boolean = false

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

        override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = streamingSource
    }
}
