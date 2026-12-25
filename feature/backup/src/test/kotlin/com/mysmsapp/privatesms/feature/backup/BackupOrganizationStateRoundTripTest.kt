package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.Context
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class BackupOrganizationStateRoundTripTest {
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
    fun fullPsmsbk01RoundTrip_preservesOrganizationTablesRelinksIdsAndFiltersSensitiveSettings() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_org_roundtrip")
            val cryptoRoot = tempFolder.newFolder("crypto_org_roundtrip")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AOrgBackups"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "org-state-roundtrip-pass!".toCharArray()

            val seededIds = seedSourceOrganizationState(providerGateway)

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

            smsProvider.clear()
            providerGateway.clear()
            database.clearAllTables()
            cryptoRoot.deleteRecursively()
            cryptoRoot.mkdirs()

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

            verifyRestoredOrganizationState(outcome, seededIds, providerGateway)
        }

    @Test
    fun restoreFromArchiveStream_ignoresSensitiveSettingsInHeader_andSupportsLegacyPsmsbk01() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "legacy-header-filter-pass!".toCharArray()
            val archiveBytes = buildLegacyPsmsbk01WithSensitiveHeaderSettings(passphrase.copyOf())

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
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.summary.messagesInserted)
            assertEquals(0, outcome.organizationCounts.blockRulesRestored)
            assertEquals(0, outcome.organizationCounts.customFoldersRestored)
            assertEquals(0, outcome.organizationCounts.starredMessagesRestored)
            assertEquals(0, outcome.organizationCounts.singleMessageOverridesRestored)
            assertEquals(0, outcome.organizationCounts.threadTriageStatesRestored)
            assertEquals(2, outcome.organizationCounts.settingsRestored)

            val metadataDao = database.appMetadataDao()
            assertEquals("TRANSACTIONS", metadataDao.getByKey("default_inbox_tab")?.metadataValue)
            assertEquals("DAYS_30", metadataDao.getByKey("retention_otp_window")?.metadataValue)
            assertNull(metadataDao.getByKey("backup_passphrase"))
            assertNull(metadataDao.getByKey("recovery_key"))
            assertNull(metadataDao.getByKey("sqlcipher_key"))
            assertNull(metadataDao.getByKey("vault_pin_hash"))
            assertNull(metadataDao.getByKey("unknown_unlisted_key"))
        }

    @Test
    fun fullPsmsbk01RoundTrip_preservesAwayModeSavedListsThreadSimAndOffersAutoRemind() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_away_lists_sim")
            val cryptoRoot = tempFolder.newFolder("crypto_away_lists_sim")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AAwayBackups"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "away-lists-sim-roundtrip!".toCharArray()
            val offersContributor = SharedPreferencesOffersAutoRemindBackupContributor(application)

            seedAwayModeSavedListsThreadSimAndOffers(application, smsProvider, database)

            val orchestrator =
                buildAwayModeRoundTripOrchestrator(
                    application,
                    tempFolder,
                    treeUri,
                    passphrase,
                    safStorage,
                    database,
                    cryptoRoot,
                    offersContributor,
                    dispatcherProvider,
                    logger,
                    fastArgon2,
                )
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_766_002_000_000L).safResult)

            smsProvider.clear()
            database.clearAllTables()
            clearOffersPrefs(application)

            val restoreStore =
                PersistentSmsRestoreStore(
                    application,
                    Provider { database },
                    AlwaysDefaultSmsRoleController,
                    logger,
                    null,
                    dispatcherProvider,
                    null,
                    null,
                    setOf(offersContributor),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertTrue(outcome.organizationCounts.settingsRestored >= 14)
            assertEquals(1, outcome.organizationCounts.threadCustomizationsRestored)
            verifyRestoredAwayModeSavedListsThreadSimAndOffers(application, database)
        }

    @Test
    fun allowlistNormalizationAndLegacyThreadCustomizationJson_handleEdgeCasesAndBackwardCompat() {
        assertEquals("true", BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_ENABLED, " TRUE "))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_ENABLED, "not-a-bool"))
        assertEquals(
            "false",
            BackupSettingsAllowlist.normalizeAllowedValue(BackupSettingsAllowlist.AUTO_REMIND_BOOKMARKED_OFFERS_KEY, "False"),
        )
        assertEquals("60", BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES, " 60 "))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES, "5"))
        assertEquals(
            "1766099999000",
            BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS, "1766099999000"),
        )
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS, "0"))
        assertEquals(
            "11,22",
            BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS, " 22, 11, 22, -1, bad "),
        )
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS, "0, -1, abc"))
        assertNull(
            BackupSettingsAllowlist.normalizeAllowedValue(
                "${AwayModeMetadataKeys.COOLDOWN_TIMESTAMP_PREFIX}+919800001234",
                "1766000000000",
            ),
        )

        val legacyJson = """{"threadKey":"addr:+919800001234","customGroupName":"Family","chatThemeColor":"OCEAN"}"""
        val decoded = Json.decodeFromString<ThreadCustomizationBackupRecord>(legacyJson)
        assertEquals("addr:+919800001234", decoded.threadKey)
        assertEquals("Family", decoded.customGroupName)
        assertNull(decoded.pinnedSubscriptionId)
    }

    private data class SeededSourceIds(
        val originalSmsId: Long,
        val originalMmsId: Long,
    )

    @Suppress("LongMethod")
    private suspend fun seedSourceOrganizationState(providerGateway: FakeTelephonyProviderGateway): SeededSourceIds {
        smsProvider.insertRow(
            address = "VK-RECEIPT",
            body = "Order #4419 receipt total Rs 1,250",
            date = 1_766_000_001_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        val originalSmsId = smsProvider.rows.single().id

        val mmsBytes = ByteArray(1024) { (it * 13 + 5).toByte() }
        providerGateway.seedMms(
            SeedMmsSpec(
                dateSeconds = 1_766_000_010L,
                sender = "+919800001234",
                text = "Invoice PDF attached",
                fileName = "invoice.jpg",
                contentType = "image/jpeg",
                binaryBytes = mmsBytes,
            ),
        )
        val originalMmsId =
            providerGateway
                .listAllMmsRecords()
                .single()
                .pdu.originalPduId

        database.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = originalSmsId.toString(),
                    category = SmsCategory.TRANSACTIONS.name,
                    customFolderName = "Receipts",
                    labelsCsv = "RECEIPT,IMPORTANT",
                    transactionScore = 0.95,
                    promotionScore = 0.02,
                    confidence = 0.96,
                    traiSuffix = "T",
                    traiPriorWeight = 0.2,
                    winningRuleId = "rule-scoped-1",
                    rulePackVersion = "1",
                    normalizedTemplateHash = "tpl-hash-abc123",
                    phishingFlagged = false,
                    passbookEligible = true,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = 1_766_000_002_000L,
                ),
            ),
        )

        database.scopedMoveRuleDao().upsertRulesInTransaction(
            listOf(
                ScopedMoveRuleEntity(
                    ruleId = "rule-scoped-1",
                    normalizedSender = "vk-receipt",
                    displaySender = "VK-RECEIPT",
                    scope = RuleScope.SIMILAR_MESSAGES.name,
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = "Receipts",
                    normalizedTemplateHash = "tpl-hash-abc123",
                    scopedCompositeKey = "vk-receipt::SIMILAR_MESSAGES::tpl-hash-abc123",
                    intentLabelsCsv = "RECEIPT,BILLING",
                    createdAtEpochMs = 1_766_000_003_000L,
                    updatedAtEpochMs = 1_766_000_004_000L,
                ),
            ),
        )

        database.blockRuleDao().upsertRulesInTransaction(
            listOf(
                BlockRuleEntity(
                    ruleId = "block-1",
                    ruleType = "SENDER",
                    pattern = "+91 99998 88877",
                    normalizedPattern = "+919999888877",
                    createdAtEpochMillis = 1_766_000_005_000L,
                    updatedAtEpochMillis = 1_766_000_006_000L,
                ),
            ),
        )

        database.customFolderDao().upsertFoldersInTransaction(
            listOf(
                CustomFolderEntity(
                    folderId = "folder-receipts",
                    displayName = "Receipts",
                    normalizedName = "receipts",
                    createdAtEpochMillis = 1_766_000_007_000L,
                    updatedAtEpochMillis = 1_766_000_007_500L,
                ),
            ),
        )

        database.starredMessageDao().starAll(
            listOf(
                StarredMessageEntity(
                    messageId = "sms:$originalSmsId",
                    starredAtEpochMillis = 1_766_000_008_000L,
                ),
                StarredMessageEntity(
                    messageId = "mms:$originalMmsId",
                    starredAtEpochMillis = 1_766_000_009_000L,
                ),
            ),
        )

        database.singleMessageOverrideDao().upsertOverridesInTransaction(
            listOf(
                SingleMessageOverrideEntity(
                    messageId = "sms:$originalSmsId",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = "Receipts",
                    updatedAtEpochMs = 1_766_000_010_000L,
                ),
                SingleMessageOverrideEntity(
                    messageId = "mms:$originalMmsId",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = 1_766_000_011_000L,
                ),
            ),
        )

        database.threadTriageStateDao().upsertAll(
            listOf(
                ThreadTriageStateEntity(
                    threadKey = "addr:vk-receipt",
                    isPinned = true,
                    pinnedAtMillis = 1_766_000_012_000L,
                    isStarred = true,
                    isArchived = false,
                    isMuted = true,
                    updatedAtMillis = 1_766_000_013_000L,
                ),
            ),
        )

        val now = 1_766_000_014_000L
        database.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity("default_inbox_tab", "TRANSACTIONS", now, now),
                AppMetadataEntity("retention_otp_window", "DAYS_30", now, now),
                AppMetadataEntity("sms_signature_enabled", "true", now, now),
                AppMetadataEntity("backup_passphrase", "NEVER_EXPORT_ME", now, now),
                AppMetadataEntity("recovery_key", "NEVER_EXPORT_KEY", now, now),
                AppMetadataEntity("sqlcipher_key", "NEVER_EXPORT_DB_KEY", now, now),
                AppMetadataEntity("drive_oauth_token", "NEVER_EXPORT_TOKEN", now, now),
                AppMetadataEntity("vault_pin_hash", "NEVER_EXPORT_PIN", now, now),
                AppMetadataEntity("custom_secret_flag", "NEVER_EXPORT_UNKNOWN", now, now),
            ),
        )

        return SeededSourceIds(originalSmsId = originalSmsId, originalMmsId = originalMmsId)
    }

    @Suppress("LongMethod")
    private suspend fun verifyRestoredOrganizationState(
        outcome: RestoreOutcome.Completed,
        seededIds: SeededSourceIds,
        providerGateway: FakeTelephonyProviderGateway,
    ) {
        val org = outcome.organizationCounts
        assertEquals(1, org.blockRulesRestored)
        assertEquals(1, org.customFoldersRestored)
        assertEquals(2, org.starredMessagesRestored)
        assertEquals(2, org.singleMessageOverridesRestored)
        assertEquals(1, org.threadTriageStatesRestored)
        assertEquals(3, org.settingsRestored)

        val newSmsId = smsProvider.rows.single().id
        val newMmsId =
            providerGateway
                .listAllMmsRecords()
                .single()
                .pdu.originalPduId
        assertNotEquals(seededIds.originalSmsId, newSmsId)
        assertNotEquals(seededIds.originalMmsId, newMmsId)

        val restoredAudit = database.classificationAuditDao().getByMessageIds(listOf("sms:$newSmsId")).singleOrNull()
        assertNotNull(restoredAudit)
        assertEquals("Receipts", restoredAudit?.customFolderName)

        val restoredRules = database.scopedMoveRuleDao().getAllRules()
        assertEquals(1, restoredRules.size)
        val rule = restoredRules.single()
        assertEquals("rule-scoped-1", rule.ruleId)
        assertEquals("VK-RECEIPT", rule.displaySender)
        assertEquals(RuleScope.SIMILAR_MESSAGES.name, rule.scope)
        assertEquals("Receipts", rule.customFolderName)
        assertEquals("tpl-hash-abc123", rule.normalizedTemplateHash)
        assertEquals("vk-receipt::SIMILAR_MESSAGES::tpl-hash-abc123", rule.scopedCompositeKey)
        assertEquals("RECEIPT,BILLING", rule.intentLabelsCsv)
        assertEquals(1_766_000_003_000L, rule.createdAtEpochMs)
        assertEquals(1_766_000_004_000L, rule.updatedAtEpochMs)

        val restoredBlockRules = database.blockRuleDao().getAllRules()
        assertEquals(1, restoredBlockRules.size)
        assertEquals("+919999888877", restoredBlockRules.single().normalizedPattern)
        assertEquals("+91 99998 88877", restoredBlockRules.single().pattern)

        val restoredFolders = database.customFolderDao().getAllFolders()
        assertEquals(1, restoredFolders.size)
        assertEquals("Receipts", restoredFolders.single().displayName)
        assertEquals("receipts", restoredFolders.single().normalizedName)

        val restoredStarredIds = database.starredMessageDao().getStarredMessageIds().toSet()
        assertEquals(2, restoredStarredIds.size)
        assertTrue(restoredStarredIds.contains("sms:$newSmsId"))
        assertTrue(restoredStarredIds.contains("mms:$newMmsId"))

        val restoredOverrides = database.singleMessageOverrideDao().getAllOverrides().associateBy { it.messageId }
        assertEquals(2, restoredOverrides.size)
        assertEquals("Receipts", restoredOverrides["sms:$newSmsId"]?.customFolderName)
        assertEquals(SmsCategory.PERSONAL.name, restoredOverrides["mms:$newMmsId"]?.targetCategory)

        val restoredTriage = database.threadTriageStateDao().getAll()
        assertEquals(1, restoredTriage.size)
        assertEquals("addr:vk-receipt", restoredTriage.single().threadKey)
        assertTrue(restoredTriage.single().isPinned)
        assertEquals(1_766_000_012_000L, restoredTriage.single().pinnedAtMillis)
        assertTrue(restoredTriage.single().isStarred)
        assertTrue(restoredTriage.single().isMuted)

        val metadataDao = database.appMetadataDao()
        assertEquals("TRANSACTIONS", metadataDao.getByKey("default_inbox_tab")?.metadataValue)
        assertEquals("DAYS_30", metadataDao.getByKey("retention_otp_window")?.metadataValue)
        assertEquals("true", metadataDao.getByKey("sms_signature_enabled")?.metadataValue)
        assertNull(metadataDao.getByKey("backup_passphrase"))
        assertNull(metadataDao.getByKey("recovery_key"))
        assertNull(metadataDao.getByKey("sqlcipher_key"))
        assertNull(metadataDao.getByKey("drive_oauth_token"))
        assertNull(metadataDao.getByKey("vault_pin_hash"))
        assertNull(metadataDao.getByKey("custom_secret_flag"))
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
            SafFolderConfig(treeUri, "OrgBackups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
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

    private fun buildLegacyPsmsbk01WithSensitiveHeaderSettings(passphrase: CharArray): ByteArray {
        val archiveFile = File(tempFolder.root, "legacy-settings-${UUID.randomUUID()}.psmsbak")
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
                    settings =
                        mapOf(
                            "default_inbox_tab" to "TRANSACTIONS",
                            "retention_otp_window" to "DAYS_30",
                            "backup_passphrase" to "injected-secret",
                            "recovery_key" to "injected-recovery",
                            "sqlcipher_key" to "injected-db-key",
                            "vault_pin_hash" to "injected-pin",
                            "unknown_unlisted_key" to "injected-unknown",
                        ),
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = "+919800009999",
                        timestampEpochMs = 1_766_001_000_000L,
                        body = "Legacy archive message",
                        isIncoming = true,
                    ),
                ),
            )
            writer.flush()
        }
        return archiveFile.readBytes()
    }
}

private const val SAMPLE_SAVED_LISTS_JSON =
    "{\"v\":1,\"lists\":[{\"id\":\"list-1\",\"name\":\"VIP Broadcast\",\"mode\":\"INDIVIDUAL_SMS\"," +
        "\"updatedAt\":1766000014000,\"members\":[{\"p\":\"+919800001111\",\"n\":\"Alice\"}," +
        "{\"p\":\"+919800002222\"}]}]}"

private fun clearOffersPrefs(application: Application) {
    application
        .getSharedPreferences(SharedPreferencesOffersAutoRemindBackupContributor.PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .clear()
        .commit()
}

private suspend fun seedAwayModeSavedListsThreadSimAndOffers(
    application: Application,
    smsProvider: FakeSmsContentProvider,
    database: PrivateSmsDatabase,
) {
    smsProvider.insertRow(
        address = "+919800001234",
        body = "Thread with pinned SIM",
        date = 1_766_000_001_000L,
        type = Telephony.Sms.MESSAGE_TYPE_INBOX,
    )
    val now = 1_766_000_014_000L
    database.appMetadataDao().upsertAll(
        listOf(
            AppMetadataEntity(AwayModeMetadataKeys.KEY_ENABLED, "true", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_ACTIVE_PRESET, "vacation", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_PRESET_TEXT_DRIVING, "Driving custom", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_PRESET_TEXT_MEETING, "Meeting custom", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_PRESET_TEXT_VACATION, "Out of office", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_AUDIENCE_SCOPE, "all_personal_numbers", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS, "+919800009999\n+919800008888", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES, "60", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_PAUSE_WHILE_ROAMING, "false", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_CARRIER_COST_ACKNOWLEDGED, "true", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS, "1766999999000", now, now),
            AppMetadataEntity(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS, "22,11", now, now),
            AppMetadataEntity("${AwayModeMetadataKeys.COOLDOWN_TIMESTAMP_PREFIX}+919800001234", "1766000010000", now, now),
            AppMetadataEntity(BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY, SAMPLE_SAVED_LISTS_JSON, now, now),
            AppMetadataEntity("${BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX}addr:+919800001234", "22", now, now),
        ),
    )
    application
        .getSharedPreferences(SharedPreferencesOffersAutoRemindBackupContributor.PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(SharedPreferencesOffersAutoRemindBackupContributor.KEY_AUTO_REMIND_BOOKMARKED_OFFERS, false)
        .commit()
}

private suspend fun verifyRestoredAwayModeSavedListsThreadSimAndOffers(
    application: Application,
    database: PrivateSmsDatabase,
) {
    val dao = database.appMetadataDao()
    assertEquals("true", dao.getByKey(AwayModeMetadataKeys.KEY_ENABLED)?.metadataValue)
    assertEquals("vacation", dao.getByKey(AwayModeMetadataKeys.KEY_ACTIVE_PRESET)?.metadataValue)
    assertEquals("Driving custom", dao.getByKey(AwayModeMetadataKeys.KEY_PRESET_TEXT_DRIVING)?.metadataValue)
    assertEquals("Meeting custom", dao.getByKey(AwayModeMetadataKeys.KEY_PRESET_TEXT_MEETING)?.metadataValue)
    assertEquals("Out of office", dao.getByKey(AwayModeMetadataKeys.KEY_PRESET_TEXT_VACATION)?.metadataValue)
    assertEquals("all_personal_numbers", dao.getByKey(AwayModeMetadataKeys.KEY_AUDIENCE_SCOPE)?.metadataValue)
    assertEquals("+919800009999\n+919800008888", dao.getByKey(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS)?.metadataValue)
    assertEquals("60", dao.getByKey(AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES)?.metadataValue)
    assertEquals("false", dao.getByKey(AwayModeMetadataKeys.KEY_PAUSE_WHILE_ROAMING)?.metadataValue)
    assertEquals("true", dao.getByKey(AwayModeMetadataKeys.KEY_CARRIER_COST_ACKNOWLEDGED)?.metadataValue)
    assertEquals("1766999999000", dao.getByKey(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS)?.metadataValue)
    assertEquals("11,22", dao.getByKey(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS)?.metadataValue)
    assertNull(dao.getByKey("${AwayModeMetadataKeys.COOLDOWN_TIMESTAMP_PREFIX}+919800001234"))
    assertEquals(SAMPLE_SAVED_LISTS_JSON, dao.getByKey(BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY)?.metadataValue)
    assertEquals("22", dao.getByKey("${BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX}addr:+919800001234")?.metadataValue)
    assertNull(dao.getByKey(BackupSettingsAllowlist.AUTO_REMIND_BOOKMARKED_OFFERS_KEY))

    val offersPrefs =
        application.getSharedPreferences(
            SharedPreferencesOffersAutoRemindBackupContributor.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
    assertTrue(offersPrefs.contains(SharedPreferencesOffersAutoRemindBackupContributor.KEY_AUTO_REMIND_BOOKMARKED_OFFERS))
    assertFalse(
        offersPrefs.getBoolean(SharedPreferencesOffersAutoRemindBackupContributor.KEY_AUTO_REMIND_BOOKMARKED_OFFERS, true),
    )
}

@Suppress("LongParameterList")
private fun buildAwayModeRoundTripOrchestrator(
    application: Application,
    tempFolder: TemporaryFolder,
    treeUri: String,
    passphrase: CharArray,
    safStorage: SafBackupStorage,
    database: PrivateSmsDatabase,
    cryptoRoot: File,
    offersContributor: BackupExternalPreferencesContributor,
    dispatcherProvider: RoundTripTestDispatcherProvider,
    logger: PrivacySafeLogger,
    argon2Config: Argon2idConfig,
): BackupOrchestrator {
    val payloadProvider =
        DeviceBackupPayloadProvider(
            context = application,
            databaseProvider = Provider { database },
            dispatcherProvider = dispatcherProvider,
            providerGateway = FakeTelephonyProviderGateway(),
            attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
            externalPreferencesContributors = setOf(offersContributor),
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
        SafFolderConfig(treeUri, "AwayBackups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
    )
    return BackupOrchestrator(
        configRepository = configRepo,
        safStorage = safStorage,
        driveSyncClient = DriveSyncClientFactory.create(logger),
        logger = logger,
        dispatcherProvider = dispatcherProvider,
        argon2Config = argon2Config,
    )
}
