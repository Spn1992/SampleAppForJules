package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveD11BackupStateRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: FakeSmsContentProvider
    private lateinit var database: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun backupSettingsAllowlist_includesPrivacyMmsAndComposeKeysAndBlocksSecrets() {
        val expectedNewKeys =
            listOf(
                "notification_preview_privacy_mode",
                "notification_hide_sensitive_previews",
                "mms_auto_download_enabled",
                "mms_auto_download_roaming_enabled",
                "multi_recipient_send_mode",
                "sms_simple_characters_enabled",
                "chat_font_size_option",
                "chat_font_scale",
                "inbox_swipe_left_override",
                "inbox_swipe_right_override",
            )
        for (key in expectedNewKeys) {
            assertTrue("Expected allowlist to include $key", BackupSettingsAllowlist.isAllowedKey(key))
        }
        assertFalse(BackupSettingsAllowlist.isAllowedKey("vault_pin_hash"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("drive_oauth_token"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("root_tamper_warning_dismissed"))
    }

    @Suppress("LongMethod")
    @Test
    fun psmsbk01RoundTrip_preservesPrivacySettingsNotificationPreferencesAndPendingScheduledSms() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_d11_roundtrip")
            val cryptoRoot = tempFolder.newFolder("crypto_d11_roundtrip")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AD11Backups"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "d11-state-roundtrip-pass!".toCharArray()

            // Seed SMS so thread/address exists
            smsProvider.insertRow(
                address = "+919876543210",
                body = "Hi from Alice",
                date = 1_766_000_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )

            // Seed new allowlisted settings + blocked device-specific setting
            val settingsToSeed =
                mapOf(
                    "notification_preview_privacy_mode" to "SENDER_ONLY",
                    "notification_hide_sensitive_previews" to "true",
                    "mms_auto_download_enabled" to "false",
                    "mms_auto_download_roaming_enabled" to "false",
                    "multi_recipient_send_mode" to "GROUP_MMS",
                    "sms_simple_characters_enabled" to "true",
                    "chat_font_size_option" to "LARGE",
                    "chat_font_scale" to "1.2",
                    "inbox_swipe_left_override" to "ARCHIVE",
                    "inbox_swipe_right_override" to "MARK_READ",
                    "root_tamper_warning_dismissed" to "true",
                )
            for ((k, v) in settingsToSeed) {
                database.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = k,
                        metadataValue = v,
                        createdAtEpochMillis = 1_766_000_002_000L,
                        updatedAtEpochMillis = 1_766_000_002_000L,
                    ),
                )
            }

            // Seed per-chat notification preferences (including active timed mute, expired timed mute, and permanent mute)
            val backupNowMillis = 1_766_000_500_000L
            val activeTimedMuteUntil = backupNowMillis + 3_600_000L
            val expiredTimedMuteUntil = backupNowMillis - 60_000L
            database.conversationNotificationPreferenceDao().upsertAll(
                listOf(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:+919876543210",
                        alertLevel = "PRIORITY",
                        isMuted = false,
                        soundUri = "content://settings/system/notification_sound",
                        vibrationEnabled = true,
                        bypassDnd = true,
                        customChannelId = "chan_alice_priority",
                        updatedAtEpochMillis = 1_766_000_003_000L,
                        mutedUntilEpochMillis = activeTimedMuteUntil,
                    ),
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:vk-promo",
                        alertLevel = "SILENT",
                        isMuted = true,
                        soundUri = null,
                        vibrationEnabled = false,
                        bypassDnd = false,
                        customChannelId = null,
                        updatedAtEpochMillis = 1_766_000_004_000L,
                        mutedUntilEpochMillis = null,
                    ),
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:active-timed-mute",
                        alertLevel = "MUTED",
                        isMuted = true,
                        soundUri = null,
                        vibrationEnabled = false,
                        bypassDnd = false,
                        customChannelId = null,
                        updatedAtEpochMillis = 1_766_000_004_100L,
                        mutedUntilEpochMillis = activeTimedMuteUntil,
                    ),
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:expired-timed-mute",
                        alertLevel = "MUTED",
                        isMuted = true,
                        soundUri = null,
                        vibrationEnabled = false,
                        bypassDnd = false,
                        customChannelId = null,
                        updatedAtEpochMillis = 1_766_000_004_200L,
                        mutedUntilEpochMillis = expiredTimedMuteUntil,
                    ),
                ),
            )

            // Seed per-thread auto-delete timers
            database.threadAutoDeleteDao().upsertAll(
                listOf(
                    ThreadAutoDeleteEntity(
                        threadKey = "sender:+919876543210",
                        retentionDays = 7,
                        updatedAtEpochMillis = 1_766_000_003_500L,
                    ),
                    ThreadAutoDeleteEntity(
                        threadKey = "sender:vk-promo",
                        retentionDays = 30,
                        updatedAtEpochMillis = 1_766_000_004_500L,
                    ),
                ),
            )

            // Seed one pending scheduled SMS with 2 parts, plus one SENT and one CANCELLED that must NOT be exported
            val pendingUuid = "sched-pending-001"
            val sentUuid = "sched-sent-002"
            val cancelledUuid = "sched-cancelled-003"
            val schedDao = database.scheduledMessageLedgerDao()
            schedDao.replaceScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = pendingUuid,
                        conversationId = 77L,
                        recipientAddress = "+919876543210",
                        recipientDisplayName = "Alice",
                        bodyText = "Happy Birthday! Hope you have an amazing day ahead!",
                        subId = 1,
                        simLabel = "SIM 1",
                        scheduledForEpochMillis = 1_800_000_000_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        createdAtEpochMillis = 1_766_000_005_000L,
                        updatedAtEpochMillis = 1_766_000_005_000L,
                    ),
                parts =
                    listOf(
                        ScheduledMessagePartEntity(
                            scheduleUuid = pendingUuid,
                            partIndex = 0,
                            totalParts = 2,
                            charStartOffset = 0,
                            charEndOffset = 25,
                            state = ScheduledMessageState.SCHEDULED.name,
                            requestCode = 1001,
                            attemptCount = 0,
                            createdAtEpochMillis = 1_766_000_005_000L,
                            updatedAtEpochMillis = 1_766_000_005_000L,
                        ),
                        ScheduledMessagePartEntity(
                            scheduleUuid = pendingUuid,
                            partIndex = 1,
                            totalParts = 2,
                            charStartOffset = 25,
                            charEndOffset = 52,
                            state = ScheduledMessageState.SCHEDULED.name,
                            requestCode = 1002,
                            attemptCount = 0,
                            createdAtEpochMillis = 1_766_000_005_000L,
                            updatedAtEpochMillis = 1_766_000_005_000L,
                        ),
                    ),
            )
            schedDao.upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = sentUuid,
                    conversationId = 77L,
                    recipientAddress = "+919876543210",
                    recipientDisplayName = "Alice",
                    bodyText = "Already sent message",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = 1_765_000_000_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SENT.name,
                    attemptCount = 1,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
            )
            schedDao.upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = cancelledUuid,
                    conversationId = 77L,
                    recipientAddress = "+919876543210",
                    recipientDisplayName = "Alice",
                    bodyText = "Failed scheduled message",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = 1_800_000_100_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.FAILED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = 1_766_000_006_000L,
                    updatedAtEpochMillis = 1_766_000_006_000L,
                ),
            )

            // Run backup
            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = attachmentCrypto,
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                )
            val report = orchestrator.runBackupNow(nowEpochMs = 1_766_000_500_000L)
            assertNotNull(report.safResult)

            // Wipe state to simulate fresh device restore
            smsProvider.clear()
            providerGateway.clear()
            database.clearAllTables()

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            // Verify counts
            assertEquals(10, outcome.organizationCounts.settingsRestored)
            assertEquals(4, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            assertEquals(1, outcome.organizationCounts.pendingScheduledSmsRestored)

            // Verify settings
            val metadataDao = database.appMetadataDao()
            assertEquals("SENDER_ONLY", metadataDao.getByKey("notification_preview_privacy_mode")?.metadataValue)
            assertEquals("true", metadataDao.getByKey("notification_hide_sensitive_previews")?.metadataValue)
            assertEquals("false", metadataDao.getByKey("mms_auto_download_enabled")?.metadataValue)
            assertEquals("false", metadataDao.getByKey("mms_auto_download_roaming_enabled")?.metadataValue)
            assertEquals("GROUP_MMS", metadataDao.getByKey("multi_recipient_send_mode")?.metadataValue)
            assertEquals("true", metadataDao.getByKey("sms_simple_characters_enabled")?.metadataValue)
            assertEquals("LARGE", metadataDao.getByKey("chat_font_size_option")?.metadataValue)
            assertEquals("1.2", metadataDao.getByKey("chat_font_scale")?.metadataValue)
            assertEquals("ARCHIVE", metadataDao.getByKey("inbox_swipe_left_override")?.metadataValue)
            assertEquals("MARK_READ", metadataDao.getByKey("inbox_swipe_right_override")?.metadataValue)
            assertNull(metadataDao.getByKey("root_tamper_warning_dismissed"))

            // Verify conversation notification preferences
            val restoredPrefs =
                database
                    .conversationNotificationPreferenceDao()
                    .observeAll(limit = 50)
                    .first()
                    .associateBy { it.threadKey }
            assertEquals(4, restoredPrefs.size)
            val alicePref = restoredPrefs["sender:+919876543210"]
            assertNotNull(alicePref)
            assertEquals("PRIORITY", alicePref!!.alertLevel)
            assertTrue(alicePref.bypassDnd)
            assertEquals("chan_alice_priority", alicePref.customChannelId)
            assertNull(alicePref.mutedUntilEpochMillis)
            assertFalse(alicePref.isEffectivelyMutedAt(backupNowMillis))

            val promoPref = restoredPrefs["sender:vk-promo"]
            assertNotNull(promoPref)
            assertTrue(promoPref!!.isMuted)
            assertEquals(false, promoPref.vibrationEnabled)
            assertNull(promoPref.mutedUntilEpochMillis)
            assertTrue(promoPref.isEffectivelyMutedAt(backupNowMillis))
            assertTrue(promoPref.isEffectivelyMutedAt(activeTimedMuteUntil + 1_000L))

            val activeTimedPref = restoredPrefs["sender:active-timed-mute"]
            assertNotNull(activeTimedPref)
            assertTrue(activeTimedPref!!.isMuted)
            assertEquals(activeTimedMuteUntil, activeTimedPref.mutedUntilEpochMillis)
            assertTrue(activeTimedPref.isEffectivelyMutedAt(backupNowMillis))
            assertFalse(activeTimedPref.isEffectivelyMutedAt(activeTimedMuteUntil))

            val expiredTimedPref = restoredPrefs["sender:expired-timed-mute"]
            assertNotNull(expiredTimedPref)
            assertTrue(expiredTimedPref!!.isMuted)
            assertEquals(expiredTimedMuteUntil, expiredTimedPref.mutedUntilEpochMillis)
            assertFalse(expiredTimedPref.isEffectivelyMutedAt(backupNowMillis))
            assertTrue(expiredTimedPref.isTimedMuteExpired(backupNowMillis))

            // Verify per-thread auto-delete timers round-tripped
            val restoredTimers = database.threadAutoDeleteDao().getAll().associateBy { it.threadKey }
            assertEquals(2, restoredTimers.size)
            assertEquals(7, restoredTimers["sender:+919876543210"]?.retentionDays)
            assertEquals(30, restoredTimers["sender:vk-promo"]?.retentionDays)

            // Verify pending scheduled SMS (and that SENT/CANCELLED were not exported)
            val restoredScheduled = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(1, restoredScheduled.size)
            val restoredPending = restoredScheduled.single()
            assertEquals(pendingUuid, restoredPending.message.scheduleUuid)
            assertEquals("Alice", restoredPending.message.recipientDisplayName)
            assertEquals("Happy Birthday! Hope you have an amazing day ahead!", restoredPending.message.bodyText)
            assertEquals(1_800_000_000_000L, restoredPending.message.scheduledForEpochMillis)
            assertEquals(ScheduledMessageState.SCHEDULED.name, restoredPending.message.state)
            assertEquals(2, restoredPending.orderedParts.size)
            assertEquals(1001, restoredPending.orderedParts[0].requestCode)
            assertEquals(1002, restoredPending.orderedParts[1].requestCode)
        }

    @Test
    fun legacyArchiveWithoutNewRecords_restoresCleanlyWithZeroNewCounts() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "legacy-d11-compat-pass!".toCharArray()

            val archiveFile = File(tempFolder.root, "legacy-d11-${UUID.randomUUID()}.psmsbak")
            val store =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }
            StreamingBackupEngine().createAndVerifyBackup(
                destinationStore = store,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = 1_766_001_000_000L,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = UUID.randomUUID().toString(),
                        createdAtEpochMs = 1_766_001_000_000L,
                        settings = mapOf("default_inbox_tab" to "PERSONAL"),
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.Sms(
                        SmsMessageRecord(
                            address = "+919800001234",
                            timestampEpochMs = 1_766_001_000_000L,
                            body = "Legacy SMS only",
                            isIncoming = true,
                        ),
                    ),
                )
                writer.flush()
            }

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveFile.readBytes()) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.summary.messagesInserted)
            assertEquals(0, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            assertEquals(0, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(1, outcome.organizationCounts.settingsRestored)
        }

    @Test
    fun legacyNotificationPreferenceRecordWithoutMutedUntil_restoresCleanlyAndSanitizesInvalidValues() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "legacy-mute-compat-pass!".toCharArray()
            val nowMillis = 1_766_002_000_000L
            val archiveFile = File(tempFolder.root, "legacy-mute-${UUID.randomUUID()}.psmsbak")
            val store =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }
            StreamingBackupEngine().createAndVerifyBackup(
                destinationStore = store,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = nowMillis,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(NdjsonArchiveRecord.Header(1, UUID.randomUUID().toString(), nowMillis))
                writer.flush()
                val legacyJson =
                    """{"type":"conversation_notification_preference","record":{"threadKey":"sender:+919800001234","alertLevel":"MUTED","isMuted":true,"updatedAtEpochMillis":1766001000000}}"""
                val zeroExpiryJson =
                    """{"type":"conversation_notification_preference","record":{"threadKey":"sender:+919800005678","alertLevel":"MUTED","isMuted":true,"updatedAtEpochMillis":1766001000000,"mutedUntilEpochMillis":0}}"""
                sink.write("$legacyJson\n$zeroExpiryJson\n".toByteArray(Charsets.UTF_8))
                sink.flush()
            }

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val outcome =
                BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
                    .restoreFromArchiveStream(
                        openArchiveStream = { ByteArrayInputStream(archiveFile.readBytes()) },
                        credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                        conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    ) as RestoreOutcome.Completed

            assertEquals(2, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            val restoredPrefs =
                database
                    .conversationNotificationPreferenceDao()
                    .observeAll(limit = 50)
                    .first()
                    .associateBy { it.threadKey }

            val legacyPref = requireNotNull(restoredPrefs["sender:+919800001234"])
            assertTrue(legacyPref.isMuted)
            assertNull(legacyPref.mutedUntilEpochMillis)
            assertTrue(legacyPref.isEffectivelyMutedAt(nowMillis))

            val nonPositivePref = requireNotNull(restoredPrefs["sender:+919800005678"])
            assertTrue(nonPositivePref.isMuted)
            assertNull(nonPositivePref.mutedUntilEpochMillis)
            assertTrue(nonPositivePref.isEffectivelyMutedAt(nowMillis))
        }

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupOrchestrator {
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatcherProvider,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
            )
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(treeUri, "D11Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
        )
        return BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            argon2Config = fastArgon2,
        )
    }
}
