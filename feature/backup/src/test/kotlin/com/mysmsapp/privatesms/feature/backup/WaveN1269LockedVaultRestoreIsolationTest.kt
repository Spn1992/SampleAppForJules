package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import javax.inject.Provider

private const val PUBLIC_ADDR = "+15551000001"
private const val VAULT_THREAD_ADDR = "+15559000001"
private const val VAULT_SMS_ADDR = "+15559000002"
private const val VAULT_PREREG_ADDR = "+15559000003"
private const val ON_DEVICE_VAULT_ADDR = "+15559000004"
private const val ON_DEVICE_PREREG_ADDR = "+15559000005"
private const val BASE_TS = 1_770_000_000_000L
private const val FUTURE_SCHEDULE_TS = BASE_TS + 3_600_000L

private val FAST_VAULT_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1269LockedVaultRestoreIsolationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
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
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun lockedRestore_blocksArchiveVaultedScheduledMessagesAndThreadMetadata_whilePreservingPublic() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val coordinatorCalls = AtomicInteger(0)
            val archiveBytes = buildArchiveWithVaultedAndPublicMetadata(recoveryKey)
            val store = buildRestoreStore(coordinatorCalls)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = false),
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(1, outcome.organizationCounts.threadTriageStatesRestored)
            assertEquals(1, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            assertEquals(1, outcome.organizationCounts.threadCustomizationsRestored)
            assertEquals(1, coordinatorCalls.get())

            val schedules = database.scheduledMessageLedgerDao().getAllWithParts().map { it.message }
            assertEquals(listOf("sched-public"), schedules.map { it.scheduleUuid })

            val triageKeys = database.threadTriageStateDao().getAll().map { it.threadKey }
            assertEquals(listOf("addr:$PUBLIC_ADDR"), triageKeys)

            val notifKeys =
                database
                    .conversationNotificationPreferenceDao()
                    .observeAll(100)
                    .first()
                    .map { it.threadKey }
            assertEquals(listOf("sender:$PUBLIC_ADDR"), notifKeys)

            val timerKeys = database.threadAutoDeleteDao().getAll().map { it.threadKey }
            assertEquals(listOf("addr:$PUBLIC_ADDR"), timerKeys)

            val wallpaperPublic =
                database.appMetadataDao().getByKey("${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}addr:$PUBLIC_ADDR")
            val wallpaperVault =
                database
                    .appMetadataDao()
                    .getByKey("${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}addr:$VAULT_THREAD_ADDR")
            val sigVault =
                database
                    .appMetadataDao()
                    .getByKey("${BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX}sender:$VAULT_PREREG_ADDR")
            assertNotNull(wallpaperPublic)
            assertNull(wallpaperVault)
            assertNull(sigVault)
        }

    @Test
    fun lockedRestore_vaultedOnlyScheduledMessages_neverArmsSchedulerCoordinator() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val coordinatorCalls = AtomicInteger(0)
            val archiveBytes =
                buildEncryptedArchiveBytes(recoveryKey) { write ->
                    write(
                        NdjsonArchiveRecord.VaultedThread(
                            VaultedThreadRecord(
                                threadId = 77L,
                                normalizedAddressKey = VAULT_THREAD_ADDR,
                                lockedAtMillis = BASE_TS,
                            ),
                        ),
                    )
                    write(
                        NdjsonArchiveRecord.PendingScheduledSms(
                            sampleScheduledRecord(
                                uuid = "sched-vault-only",
                                recipientAddress = "+1 (555) 900-0001",
                                normalizedRecipientAddress = null,
                                isMms = true,
                            ),
                        ),
                    )
                    write(
                        NdjsonArchiveRecord.PendingScheduledSms(
                            sampleScheduledRecord(
                                uuid = "sched-vault-group",
                                recipientAddress = "$PUBLIC_ADDR,$VAULT_THREAD_ADDR",
                                normalizedRecipientAddress = null,
                                isMms = true,
                                groupRecipients = listOf(PUBLIC_ADDR, VAULT_THREAD_ADDR),
                            ),
                        ),
                    )
                }

            val store = buildRestoreStore(coordinatorCalls)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = false),
                ) as RestoreOutcome.Completed

            assertEquals(0, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(0, coordinatorCalls.get())
            assertTrue(database.scheduledMessageLedgerDao().getAllWithParts().isEmpty())
        }

    @Test
    fun lockedAndDecoyRestore_blocksOnDeviceVaultedThreadsEvenWhenArchiveHasNoVaultRecords() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val coordinatorCalls = AtomicInteger(0)
            seedOnDeviceVaultedMetadata(database)

            // Archive has NO vaulted records at all—only scheduled SMS and metadata targeting on-device vaulted threads.
            val archiveBytes =
                buildEncryptedArchiveBytes(recoveryKey) { write ->
                    emitOnDeviceVaultedArchiveRecords(write)
                }

            // Simulate Decoy Vault unlock (authenticated, but NOT real vault -> includeProtectedVault = false).
            val auth = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000)
            auth.configureVaultPin("123456".toCharArray())
            auth.configureDecoyVaultPin("654321".toCharArray())
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, auth.unlockVaultWithPinForMode("654321".toCharArray()))
            val includeProtectedVault = auth.isUnlocked.value
            assertFalse("Decoy mode must not grant real Vault restore access", includeProtectedVault)

            val manager =
                BackupRestoreManager(
                    store = buildRestoreStore(coordinatorCalls),
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                    contentSelection = RestoreContentSelection(includeProtectedVault = includeProtectedVault),
                ) as RestoreOutcome.Completed

            assertEquals(0, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(0, outcome.organizationCounts.threadTriageStatesRestored)
            assertEquals(0, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            assertEquals(0, outcome.organizationCounts.threadCustomizationsRestored)
            assertEquals(0, coordinatorCalls.get())
            assertTrue(database.scheduledMessageLedgerDao().getAllWithParts().isEmpty())

            // Verify existing on-device vaulted thread metadata was NOT overwritten.
            val triage = database.threadTriageStateDao().getAll().single()
            assertFalse(triage.isPinned)
            assertFalse(triage.isMuted)
            val notif = database.conversationNotificationPreferenceDao().getByThreadKey("sender:$ON_DEVICE_VAULT_ADDR")
            assertNotNull(notif)
            assertFalse(notif!!.isMuted)
            assertEquals(
                7,
                database
                    .threadAutoDeleteDao()
                    .getAll()
                    .single()
                    .retentionDays,
            )
            val wallpaper =
                database
                    .appMetadataDao()
                    .getByKey("${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}addr:$ON_DEVICE_VAULT_ADDR")
            assertEquals("local_vault_wallpaper", wallpaper?.metadataValue)
        }

    @Test
    fun unlockedRestore_preservesNormalRestoreOfVaultedScheduledMessagesAndThreadMetadata() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val coordinatorCalls = AtomicInteger(0)
            val archiveBytes = buildArchiveWithVaultedAndPublicMetadata(recoveryKey)
            val store = buildRestoreStore(coordinatorCalls)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = true),
                ) as RestoreOutcome.Completed

            assertEquals(4, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(3, outcome.organizationCounts.threadTriageStatesRestored)
            assertEquals(3, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            assertEquals(3, outcome.organizationCounts.threadCustomizationsRestored)
            assertEquals(1, coordinatorCalls.get())

            val scheduleIds =
                database
                    .scheduledMessageLedgerDao()
                    .getAllWithParts()
                    .map { it.message.scheduleUuid }
                    .toSet()
            assertEquals(
                setOf("sched-public", "sched-vault-thread", "sched-vault-sms", "sched-vault-prereg"),
                scheduleIds,
            )
            assertNotNull(
                database
                    .appMetadataDao()
                    .getByKey("${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}addr:$VAULT_THREAD_ADDR"),
            )
        }

    @Test
    fun corruptedOnDevicePreRegisteredContactsJson_failsClosedDuringLockedRestore() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val coordinatorCalls = AtomicInteger(0)
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = BASE_TS,
                    updatedAtEpochMillis = BASE_TS,
                ),
            )
            val archiveBytes = buildArchiveWithVaultedAndPublicMetadata(recoveryKey)
            val store = buildRestoreStore(coordinatorCalls)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = false),
                ) as RestoreOutcome.Completed

            assertEquals(0, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(0, outcome.organizationCounts.threadTriageStatesRestored)
            assertEquals(0, outcome.organizationCounts.conversationNotificationPreferencesRestored)
            assertEquals(0, outcome.organizationCounts.threadCustomizationsRestored)
            assertEquals(0, coordinatorCalls.get())
            assertTrue(database.scheduledMessageLedgerDao().getAllWithParts().isEmpty())
        }

    private fun buildRestoreStore(coordinatorCalls: AtomicInteger): PersistentSmsRestoreStore {
        val cryptoRoot = tempFolder.newFolder("vault_iso_crypto_${System.nanoTime()}")
        val coordinator = createTestScheduleCoordinator(application, database)
        val coordinatorProvider =
            Provider<DirectBootScheduleCoordinator> {
                coordinatorCalls.incrementAndGet()
                coordinator
            }
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = coordinatorProvider,
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = null,
            attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
            externalPreferencesContributors = emptySet(),
            clockMillis = { BASE_TS },
        )
    }

    private fun buildArchiveWithVaultedAndPublicMetadata(recoveryKey: RecoveryKey): ByteArray {
        val preRegJson =
            """[{"normalizedAddress":"$VAULT_PREREG_ADDR","displayAddress":"$VAULT_PREREG_ADDR","createdAtMillis":$BASE_TS}]"""
        return buildEncryptedArchiveBytes(
            recoveryKey = recoveryKey,
            headerSettings = mapOf(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to preRegJson),
        ) { write ->
            emitArchiveVaultedContentRecords(write)
            // Scheduled messages: 1 public + 3 vaulted (via VaultedThread, VaultTrashSms, and Header pre-registered contact).
            write(NdjsonArchiveRecord.PendingScheduledSms(sampleScheduledRecord("sched-public", PUBLIC_ADDR, PUBLIC_ADDR)))
            write(
                NdjsonArchiveRecord.PendingScheduledSms(
                    sampleScheduledRecord("sched-vault-thread", VAULT_THREAD_ADDR, VAULT_THREAD_ADDR),
                ),
            )
            write(
                NdjsonArchiveRecord.PendingScheduledSms(
                    sampleScheduledRecord("sched-vault-sms", VAULT_SMS_ADDR, VAULT_SMS_ADDR),
                ),
            )
            write(
                NdjsonArchiveRecord.PendingScheduledSms(
                    sampleScheduledRecord("sched-vault-prereg", VAULT_PREREG_ADDR, VAULT_PREREG_ADDR),
                ),
            )
            // Thread triage, notification, auto-delete timer, and customization records for public + vaulted threads.
            writeMetadataRecordsFor(write, PUBLIC_ADDR)
            writeMetadataRecordsFor(write, VAULT_THREAD_ADDR)
            writeMetadataRecordsFor(write, VAULT_PREREG_ADDR)
        }
    }

    private fun writeMetadataRecordsFor(
        write: (NdjsonArchiveRecord) -> Unit,
        address: String,
    ) {
        write(
            NdjsonArchiveRecord.ThreadTriageState(
                ThreadTriageStateBackupRecord(
                    threadKey = "addr:$address",
                    isPinned = true,
                    isArchived = true,
                    isMuted = true,
                    updatedAtMillis = BASE_TS,
                    normalizedAddressKey = address,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.ConversationNotificationPreference(
                ConversationNotificationPreferenceBackupRecord(
                    threadKey = "sender:$address",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = FUTURE_SCHEDULE_TS,
                    updatedAtEpochMillis = BASE_TS,
                    normalizedAddressKey = address,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.ThreadAutoDeleteTimer(
                ThreadAutoDeleteTimerBackupRecord(
                    threadKey = "addr:$address",
                    retentionDays = 30,
                    updatedAtEpochMillis = BASE_TS,
                    normalizedAddressKey = address,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.ThreadCustomization(
                ThreadCustomizationBackupRecord(
                    threadKey = "addr:$address",
                    chatWallpaper = """{"v":1,"kind":"PATTERN","presetId":"DOTS","dimInDarkTheme":true,"dimAmount":0.35}""",
                    conversationSignatureOverride = "Sig $address",
                    updatedAtEpochMillis = BASE_TS,
                    normalizedAddressKey = address,
                ),
            ),
        )
    }

    private fun buildEncryptedArchiveBytes(
        recoveryKey: RecoveryKey,
        headerSettings: Map<String, String> = emptyMap(),
        emitRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = output

                override fun openInputStream(): InputStream = ByteArrayInputStream(output.toByteArray())
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = "vault-iso-passphrase!".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = FAST_VAULT_ARGON2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = BASE_TS,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = 1,
                    backupId = UUID.randomUUID().toString(),
                    createdAtEpochMs = BASE_TS,
                    settings = headerSettings,
                ),
            )
            emitRecords { writer.writeRecord(it) }
            writer.flush()
        }
        return output.toByteArray()
    }
}

private fun sampleScheduledRecord(
    uuid: String,
    recipientAddress: String,
    normalizedRecipientAddress: String?,
    isMms: Boolean = false,
    groupRecipients: List<String> = emptyList(),
): PendingScheduledSmsBackupRecord =
    PendingScheduledSmsBackupRecord(
        scheduleUuid = uuid,
        conversationId = 10L,
        recipientAddress = recipientAddress,
        normalizedRecipientAddress = normalizedRecipientAddress,
        recipientDisplayName = "Recipient $uuid",
        bodyText = "Scheduled body $uuid",
        subId = 1,
        simLabel = "SIM 1",
        scheduledForEpochMillis = FUTURE_SCHEDULE_TS,
        exactAlarmGranted = true,
        createdAtEpochMillis = BASE_TS,
        updatedAtEpochMillis = BASE_TS,
        isMms = isMms,
        groupRecipients = groupRecipients,
    )

private fun createTestScheduleCoordinator(
    application: Application,
    database: PrivateSmsDatabase,
): DirectBootScheduleCoordinator {
    val wrappingKey = SecretKeySpec(ByteArray(32) { index -> (index + 1).toByte() }, "AES")
    val directBootStore =
        DirectBootTriggerIndexStore(
            context = application,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    val exactAlarm =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }
    return DirectBootScheduleCoordinator(
        context = application,
        directBootIndexStore = directBootStore,
        notificationHelper = ScheduleNotificationHelper(application),
        exactAlarmCapability = exactAlarm,
        userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            },
        fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            },
        reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
        ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
        radioDispatcherProvider = Provider<ScheduledSmsRadioDispatcher> { error("radioDispatcher not expected") },
        ioDispatcher = Dispatchers.Unconfined,
    )
}

private suspend fun seedOnDeviceVaultedMetadata(database: PrivateSmsDatabase) {
    database.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(
            threadId = 404L,
            normalizedAddressKey = ON_DEVICE_VAULT_ADDR,
            lockedAtMillis = BASE_TS - 10_000L,
        ),
    )
    VaultPreRegisteredContactsStore(database.appMetadataDao()).registerContact(
        rawAddress = ON_DEVICE_PREREG_ADDR,
        displayName = "Secret Contact",
        nowMillis = BASE_TS - 10_000L,
    )
    database.threadTriageStateDao().upsert(
        ThreadTriageStateEntity(
            threadKey = "addr:$ON_DEVICE_VAULT_ADDR",
            isPinned = false,
            isMuted = false,
            updatedAtMillis = BASE_TS - 5_000L,
        ),
    )
    database.conversationNotificationPreferenceDao().upsert(
        ConversationNotificationPreferenceEntity(
            threadKey = "sender:$ON_DEVICE_VAULT_ADDR",
            alertLevel = ConversationAlertLevel.DEFAULT.name,
            isMuted = false,
            updatedAtEpochMillis = BASE_TS - 5_000L,
        ),
    )
    database.threadAutoDeleteDao().upsert(
        ThreadAutoDeleteEntity(
            threadKey = "addr:$ON_DEVICE_PREREG_ADDR",
            retentionDays = 7,
            updatedAtEpochMillis = BASE_TS - 5_000L,
        ),
    )
    database.appMetadataDao().upsert(
        AppMetadataEntity(
            metadataKey = "${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}addr:$ON_DEVICE_VAULT_ADDR",
            metadataValue = "local_vault_wallpaper",
            createdAtEpochMillis = BASE_TS - 5_000L,
            updatedAtEpochMillis = BASE_TS - 5_000L,
        ),
    )
}

private fun emitOnDeviceVaultedArchiveRecords(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.PendingScheduledSms(
            sampleScheduledRecord("sched-on-device-vault", ON_DEVICE_VAULT_ADDR, ON_DEVICE_VAULT_ADDR),
        ),
    )
    write(
        NdjsonArchiveRecord.PendingScheduledSms(
            sampleScheduledRecord("sched-on-device-prereg", ON_DEVICE_PREREG_ADDR, ON_DEVICE_PREREG_ADDR),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadTriageState(
            ThreadTriageStateBackupRecord(
                threadKey = "addr:$ON_DEVICE_VAULT_ADDR",
                isPinned = true,
                isMuted = true,
                updatedAtMillis = BASE_TS,
                normalizedAddressKey = ON_DEVICE_VAULT_ADDR,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ConversationNotificationPreference(
            ConversationNotificationPreferenceBackupRecord(
                threadKey = "sender:$ON_DEVICE_VAULT_ADDR",
                alertLevel = ConversationAlertLevel.MUTED.name,
                isMuted = true,
                mutedUntilEpochMillis = FUTURE_SCHEDULE_TS,
                updatedAtEpochMillis = BASE_TS,
                normalizedAddressKey = ON_DEVICE_VAULT_ADDR,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadAutoDeleteTimer(
            ThreadAutoDeleteTimerBackupRecord(
                threadKey = "addr:$ON_DEVICE_PREREG_ADDR",
                retentionDays = 30,
                updatedAtEpochMillis = BASE_TS,
                normalizedAddressKey = ON_DEVICE_PREREG_ADDR,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.ThreadCustomization(
            ThreadCustomizationBackupRecord(
                threadKey = "addr:$ON_DEVICE_VAULT_ADDR",
                chatWallpaper = """{"v":1,"kind":"PATTERN","presetId":"DOTS","dimInDarkTheme":true,"dimAmount":0.35}""",
                conversationSignatureOverride = "Backup Sig",
                updatedAtEpochMillis = BASE_TS,
                normalizedAddressKey = ON_DEVICE_VAULT_ADDR,
            ),
        ),
    )
}

private fun emitArchiveVaultedContentRecords(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.Sms(
            SmsMessageRecord(
                address = PUBLIC_ADDR,
                body = "Public hello",
                timestampEpochMs = BASE_TS,
                isIncoming = true,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.VaultedThread(
            VaultedThreadRecord(
                threadId = 101L,
                normalizedAddressKey = VAULT_THREAD_ADDR,
                lockedAtMillis = BASE_TS,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.VaultTrashSms(
            VaultTrashSmsRecord(
                originalMessageMetaId = 201L,
                threadId = 102L,
                address = VAULT_SMS_ADDR,
                storageState = MessageStorageState.VAULT_OWNED.name,
                timestampMillis = BASE_TS,
                isRead = true,
                createdAtMillis = BASE_TS,
                updatedAtMillis = BASE_TS,
                originalProviderId = 301L,
                originalThreadId = 102L,
                body = "Vault secret sms",
                dateMillis = BASE_TS,
                dateSentMillis = BASE_TS,
                smsType = 1,
            ),
        ),
    )
    write(NdjsonArchiveRecord.VaultTrashMms(sampleVaultTrashMmsRecord()))
}

private fun sampleVaultTrashMmsRecord(): VaultTrashMmsRecord =
    VaultTrashMmsRecord(
        originalMessageMetaId = 202L,
        threadId = 103L,
        address = VAULT_SMS_ADDR,
        storageState = MessageStorageState.VAULT_OWNED.name,
        timestampMillis = BASE_TS,
        isRead = true,
        createdAtMillis = BASE_TS,
        updatedAtMillis = BASE_TS,
        pdu =
            ArchivedMmsPduRecord(
                originalPduId = 202L,
                originalThreadId = 103L,
                msgBox = 1,
                dateSeconds = BASE_TS / 1000L,
                dateSentSeconds = BASE_TS / 1000L,
                read = true,
                seen = true,
                messageIdHeader = "mms-vault-202",
                contentType = "application/vnd.wap.multipart.related",
            ),
        addresses = listOf(ArchivedMmsAddrRecord(0, VAULT_SMS_ADDR, 137)),
        parts = listOf(ArchivedMmsPartRecord(0, 0, "text/plain", textContent = "Secret MMS")),
    )
