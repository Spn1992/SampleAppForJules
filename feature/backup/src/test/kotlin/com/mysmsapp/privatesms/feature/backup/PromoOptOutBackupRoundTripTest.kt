package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class PromoOptOutBackupRoundTripTest {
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
    fun backupSettingsAllowlist_validatesPromoOptOutKeysAndCanonicalizesValues() {
        assertTrue(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:SWIGGY"))
        assertTrue(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:VM-SWIGGY-P"))
        assertTrue(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:56161"))
        assertTrue(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:+919876543210"))
        assertTrue(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:promo@shop.example.com"))

        assertFalse(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:   "))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("promo_opt_out: SWIGGY "))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:SWIGGY\nINJECT"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("promo_opt_out:${"A".repeat(65)}"))

        val validLocalMute =
            """{"rawSender":"  VM-SWIGGY-P  ","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1766000000000}"""
        assertEquals(
            """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1766000000000}""",
            BackupSettingsAllowlist.normalizeAllowedValue("promo_opt_out:VM-SWIGGY-P", validLocalMute),
        )

        val validStopSms = """{"rawSender":"56161","mode":"STOP_SMS_SENT","optedOutAtEpochMillis":0}"""
        assertEquals(
            validStopSms,
            BackupSettingsAllowlist.normalizeAllowedValue("promo_opt_out:56161", validStopSms),
        )

        val filtered =
            BackupSettingsAllowlist.filterAllowed(
                mapOf(
                    "promo_opt_out:VM-SWIGGY-P" to
                        """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1000}""",
                    "promo_opt_out:AD-SWIGGY-P" to
                        """{"rawSender":"AD-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":2000}""",
                    "promo_opt_out:BAD" to """{"rawSender":"BAD","mode":"INVALID","optedOutAtEpochMillis":100}""",
                ),
            )
        assertEquals(setOf("promo_opt_out:SWIGGY"), filtered.keys)
        assertEquals(
            """{"rawSender":"AD-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":2000}""",
            filtered["promo_opt_out:SWIGGY"],
        )
    }

    @Test
    fun backupSettingsAllowlist_rejectsMalformedOrUntrustedPromoOptOutPayloads() {
        val invalidPayloads =
            listOf(
                "not-json",
                "[]",
                """{"rawSender":"SWIGGY","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1,"extra":"evil"}""",
                """{"rawSender":"SWIGGY","mode":"UNKNOWN_MODE","optedOutAtEpochMillis":1}""",
                """{"rawSender":"SWIGGY","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":-5}""",
                """{"rawSender":"SWIGGY","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":"100"}""",
                """{"rawSender":"   ","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":100}""",
                """{"rawSender":"SWIGGY\nBAD","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":100}""",
                """{"rawSender":"${"X".repeat(600)}","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":100}""",
            )
        for (payload in invalidPayloads) {
            assertNull(
                "Expected payload to be rejected: $payload",
                BackupSettingsAllowlist.normalizeAllowedValue("promo_opt_out:SWIGGY", payload),
            )
        }
    }

    @Test
    fun psmsbk01RoundTrip_preservesCanonicalAndLegacyPromoOptOuts_andDropsMalformedEntries() =
        runBlocking {
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APromoOptOutBackups"
            val logger = PrivacySafeLogger()
            val safStorage = buildSafStorage("saf_promo_opt_out", treeUri, logger)
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "promo-opt-out-roundtrip!".toCharArray()

            seedPromoOptOutSourceState()

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    cryptoRoot = tempFolder.newFolder("crypto_promo_opt_out"),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                    contentSelection = BackupContentSelection(includeSettings = true),
                )
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_766_000_500_000L).safResult)

            smsProvider.clear()
            database.clearAllTables()

            val restoreManager = buildRestoreManager(logger, dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeSettings = true),
                ) as RestoreOutcome.Completed

            assertEquals(3, outcome.organizationCounts.settingsRestored)
            val dao = database.appMetadataDao()
            assertNotNull(dao.getByKey("promo_opt_out:SWIGGY"))
            assertNotNull(dao.getByKey("promo_opt_out:56161"))
            assertNotNull(dao.getByKey("promo_opt_out:ZOMATO"))
            assertNull(dao.getByKey("promo_opt_out:VM-ZOMATO-P"))
            assertNull(dao.getByKey("promo_opt_out:CORRUPT"))
            assertTrue(PromoOptOutStore.isSenderOptedOut(dao, "AD-SWIGGY-P"))
            assertTrue(PromoOptOutStore.isSenderOptedOut(dao, "JD-ZOMATO-P"))
            assertTrue(PromoOptOutStore.isSenderOptedOut(dao, "56161"))
        }

    @Test
    fun backupRestore_invalidatesPreHydratedPromoOptOutStoreCache() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "promo-cache-invalidate-pass!".toCharArray()
            val archiveBytes =
                buildArchiveWithHeaderSettings(
                    passphrase = passphrase.copyOf(),
                    settings =
                        mapOf(
                            "promo_opt_out:VM-SWIGGY-P" to
                                """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1766000010000}""",
                        ),
                )

            val preHydratedStore = PromoOptOutStore(database.appMetadataDao())
            assertFalse(preHydratedStore.isOptedOut("AD-SWIGGY-P"))

            val restoreManager = buildRestoreManager(logger, dispatcherProvider)
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeSettings = true),
            ) as RestoreOutcome.Completed

            assertTrue(preHydratedStore.isOptedOut("AD-SWIGGY-P"))
            assertTrue(PromoOptOutStore.isSenderOptedOut(database.appMetadataDao(), "AD-SWIGGY-P"))
        }

    @Test
    fun includeSettingsFalse_skipsPromoOptOutsOnExportEvenWhenIncludeFinanceTrue() =
        runBlocking {
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APromoExportGated"
            val logger = PrivacySafeLogger()
            val safStorage = buildSafStorage("saf_promo_export_gated", treeUri, logger)
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "promo-export-gate-pass!".toCharArray()

            seedGatedExportState()

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    cryptoRoot = tempFolder.newFolder("crypto_promo_export_gated"),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                    contentSelection = BackupContentSelection(includeSettings = false, includeFinance = true),
                )
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_766_000_500_000L).safResult)

            database.clearAllTables()
            val restoreManager = buildRestoreManager(logger, dispatcherProvider)
            val gatedBackup = safStorage.listBackups(treeUri).first()
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, gatedBackup.uriString) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeSettings = true, includeFinance = true),
            ) as RestoreOutcome.Completed

            assertNull(database.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertEquals(
                "true",
                database.appMetadataDao().getByKey(BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY)?.metadataValue,
            )
        }

    @Test
    fun includeSettingsFalse_skipsPromoOptOutsOnRestoreEvenWhenIncludeFinanceTrue() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "promo-restore-gate-pass!".toCharArray()
            val archiveBytes =
                buildArchiveWithHeaderSettings(
                    passphrase = passphrase.copyOf(),
                    settings =
                        mapOf(
                            "promo_opt_out:VM-SWIGGY-P" to
                                """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1766000010000}""",
                            BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY to "true",
                        ),
                )

            val restoreManager = buildRestoreManager(logger, dispatcherProvider)
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeSettings = false, includeFinance = true),
            ) as RestoreOutcome.Completed

            assertNull(database.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertNull(database.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertEquals(
                "true",
                database.appMetadataDao().getByKey(BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY)?.metadataValue,
            )
        }

    private suspend fun seedPromoOptOutSourceState() {
        smsProvider.insertRow(
            address = "VM-SWIGGY-P",
            body = "Flat 40% OFF today!",
            date = 1_766_000_000_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        val promoStore = PromoOptOutStore(database.appMetadataDao())
        promoStore.recordOptOut("VM-SWIGGY-P", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 1_766_000_010_000L)
        promoStore.recordOptOut("56161", PromoOptOutMode.STOP_SMS_SENT, nowMillis = 1_766_000_020_000L)
        database.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = "promo_opt_out:VM-ZOMATO-P",
                    metadataValue =
                        """{"rawSender":"VM-ZOMATO-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1766000030000}""",
                    createdAtEpochMillis = 1_766_000_030_000L,
                    updatedAtEpochMillis = 1_766_000_030_000L,
                ),
                AppMetadataEntity(
                    metadataKey = "promo_opt_out:CORRUPT",
                    metadataValue =
                        """{"rawSender":"CORRUPT","mode":"LOCAL_PROMO_MUTE","extra":"bad","optedOutAtEpochMillis":1}""",
                    createdAtEpochMillis = 1_766_000_040_000L,
                    updatedAtEpochMillis = 1_766_000_040_000L,
                ),
            ),
        )
    }

    private suspend fun seedGatedExportState() {
        smsProvider.insertRow(
            address = "VM-SWIGGY-P",
            body = "Flat 40% OFF today!",
            date = 1_766_000_000_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        PromoOptOutStore(database.appMetadataDao()).recordOptOut(
            senderAddress = "VM-SWIGGY-P",
            mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
            nowMillis = 1_766_000_010_000L,
        )
        database.appMetadataDao().upsertValue(
            key = BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY,
            value = "true",
            nowMillis = 1_766_000_010_000L,
        )
    }

    private fun buildSafStorage(
        folderName: String,
        treeUri: String,
        logger: PrivacySafeLogger,
    ): SafBackupStorage =
        SafBackupStorage(
            DirectoryBackedSafTreeGateway(tempFolder.newFolder(folderName)).apply {
                grantPersistablePermission(treeUri)
            },
            logger,
        )

    private fun buildRestoreManager(
        logger: PrivacySafeLogger,
        dispatcherProvider: RoundTripTestDispatcherProvider,
    ): BackupRestoreManager {
        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
    }

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        cryptoRoot: File,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
        contentSelection: BackupContentSelection,
    ): BackupOrchestrator {
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatcherProvider,
                providerGateway = FakeTelephonyProviderGateway(),
                attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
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
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = "PromoOptOutBackups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updateContentSelection(contentSelection)
        return BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            argon2Config = fastArgon2,
        )
    }

    private fun buildArchiveWithHeaderSettings(
        passphrase: CharArray,
        settings: Map<String, String>,
    ): ByteArray {
        val archiveFile = File(tempFolder.root, "promo-header-${UUID.randomUUID()}.psmsbak")
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase,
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
                    settings = settings,
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = "VM-SWIGGY-P",
                        timestampEpochMs = 1_766_001_000_000L,
                        body = "Promo message",
                        isIncoming = true,
                    ),
                ),
            )
            writer.flush()
        }
        return archiveFile.readBytes()
    }
}
