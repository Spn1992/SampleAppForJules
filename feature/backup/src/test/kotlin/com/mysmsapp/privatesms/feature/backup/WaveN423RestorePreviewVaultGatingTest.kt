package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.buildSingleConversationRestorePreview
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN423RestorePreviewVaultGatingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Test
    fun restorePreview_lockedDefault_hidesVaultOwnedSmsAndAllowsWhenUnlocked() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550001111", "Public hello message", 1_765_000_001_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                id = 10L,
                                address = "+15550009999",
                                displayTitle = "VaultMarkerContact",
                                body = "VAULT_SECRET_MARKER_123",
                                storageState = "VAULT_OWNED",
                                timestampMillis = 1_765_000_002_000L,
                            ),
                        ),
                    )
                }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            val leaked =
                lockedPreview.conversations.any {
                    it.displayLabel == "VaultMarkerContact" || it.latestSnippet.contains("VAULT_SECRET_MARKER_123")
                }
            assertFalse("Locked restore preview must not leak Vault contact or snippet", leaked)
            assertEquals(1, lockedPreview.totalMessageCount)
            assertEquals(0, lockedPreview.vaultAndTrashCount)
            assertEquals(1, lockedPreview.protectedVaultCount)
            assertFalse(lockedPreview.includesProtectedVault)

            val unlockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = true)
            assertEquals(2, unlockedPreview.totalMessageCount)
            assertEquals(1, unlockedPreview.vaultAndTrashCount)
            assertEquals(1, unlockedPreview.protectedVaultCount)
            assertTrue(unlockedPreview.includesProtectedVault)
            val vaultSummary = unlockedPreview.conversations.first { it.displayLabel == "VaultMarkerContact" }
            assertTrue(vaultSummary.isProtected)
            assertTrue(vaultSummary.latestSnippet.contains("VAULT_SECRET_MARKER_123"))
        }

    @Test
    fun restorePreview_lockedDefault_hidesTrashedFromVaultButPreservesRegularTrash() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                20L,
                                "+15550002222",
                                "RegularTrashContact",
                                "Regular trashed SMS",
                                "TRASH_OWNED",
                                1_765_000_003_000L,
                                "PROVIDER_BACKED",
                            ),
                        ),
                    )
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                21L,
                                "+15550003333",
                                "TrashedVaultSmsContact",
                                "TRASHED_VAULT_SMS_SECRET",
                                "TRASH_OWNED",
                                1_765_000_004_000L,
                                "VAULT_OWNED",
                            ),
                        ),
                    )
                    writeRecord(NdjsonArchiveRecord.VaultTrashMms(trashedVaultMmsRecord()))
                }

            val preview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(1, preview.totalMessageCount)
            assertEquals(1, preview.vaultAndTrashCount)
            assertEquals(2, preview.protectedVaultCount)
            assertEquals(listOf("RegularTrashContact"), preview.conversations.map { it.displayLabel })
            assertFalse(preview.conversations.any { it.latestSnippet.contains("TRASHED_VAULT_") })
        }

    @Test
    fun restorePreview_mixedConversation_summarizesOnlyPublicMessagesWhenLocked() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val sharedAddress = "+15551112222"
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms(sharedAddress, "Public inbox message", 1_765_000_010_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                30L,
                                sharedAddress,
                                "SecretAliasForMixedThread",
                                "MIXED_THREAD_VAULT_SECRET",
                                "VAULT_OWNED",
                                1_765_000_020_000L,
                            ),
                        ),
                    )
                }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(1, lockedPreview.totalMessageCount)
            assertEquals(1, lockedPreview.protectedVaultCount)
            assertEquals(1, lockedPreview.conversations.size)
            val summary = lockedPreview.conversations.single()
            assertEquals(1, summary.messageCount)
            assertEquals("Public inbox message", summary.latestSnippet)
            assertFalse(summary.displayLabel.contains("SecretAliasForMixedThread"))
            assertEquals(1_765_000_010_000L, lockedPreview.latestTimestampEpochMs)
        }

    @Test
    fun restorePreview_vaultedThreadWrittenAfterMessages_isExcludedWhenLocked() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550005555", "Visible thread message", 1_765_000_030_000L)))
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550006666", "VAULTED_THREAD_SECRET_TEXT", 1_765_000_090_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultedThread(
                            VaultedThreadRecord(
                                threadId = 99L,
                                normalizedAddressKey = "+15550006666",
                                lockedAtMillis = 1_765_000_095_000L,
                            ),
                        ),
                    )
                }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(1, lockedPreview.totalMessageCount)
            assertEquals(1, lockedPreview.protectedVaultCount)
            assertEquals(1, lockedPreview.conversations.size)
            assertEquals("Visible thread message", lockedPreview.conversations.single().latestSnippet)
            assertEquals(1_765_000_030_000L, lockedPreview.latestTimestampEpochMs)
        }

    @Test
    fun archiveViewerIndexer_gatesProtectedVaultConversationsWhenLocked() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550007777", "Public viewer message", 1_765_000_040_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                40L,
                                "+15550008888",
                                "ViewerVaultContact",
                                "VIEWER_VAULT_SECRET_999",
                                "VAULT_OWNED",
                                1_765_000_050_000L,
                            ),
                        ),
                    )
                }

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val lockedIndexed =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("viewer_cache_locked"),
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    includeProtectedVaultInPreview = false,
                )
            lockedIndexed.use { result ->
                assertEquals(1, result.preview.totalMessageCount)
                assertEquals(1, result.preview.protectedVaultCount)
                assertFalse(result.preview.conversations.any { it.displayLabel == "ViewerVaultContact" })
                assertEquals(1, result.store.getStats(includeProtected = false).totalMessages)
                assertEquals(2, result.store.getStats(includeProtected = true).totalMessages)
            }
        }

    @Test
    fun singleConversationHandoffPreview_sanitizesProtectedVaultWhenLocked() {
        val unlockedTemplate =
            PendingRestorePreview(
                archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                displayName = "archive.psmsbak",
                verifiedPayloadSha256 = "abc",
                preview =
                    RestoreArchivePreview(
                        smsCount = 1,
                        vaultAndTrashCount = 1,
                        protectedVaultCount = 1,
                        includesProtectedVault = true,
                        conversations =
                            listOf(
                                RestoreConversationSummary("+15550007777", "Public", 1, 1_000L, 1_000L, "Public msg", false),
                                RestoreConversationSummary("+15550008888", "ViewerVaultContact", 1, 2_000L, 2_000L, "SECRET", true),
                            ),
                    ),
            )
        val lockedHandoff =
            buildSingleConversationRestorePreview(
                template = unlockedTemplate,
                conversationKey = "+15550008888",
                includeProtectedVault = false,
            )
        assertEquals(1, lockedHandoff.preview.totalMessageCount)
        assertFalse(lockedHandoff.preview.conversations.any { it.isProtected })
        assertTrue(lockedHandoff.selection.selectedConversationKeys.isEmpty())
    }

    @Test
    fun archiveViewerStore_buildUnlockedRestorePreview_rebuildsProtectedCountsAndPreservesMetadata() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val recoveryKey = RecoveryKey.generate()
            val simRecord = SimSubscriptionBackupRecord(1, 0, "Work SIM", "Carrier")
            val archiveFile = buildMixedVaultMetadataArchive(recoveryKey, simRecord)
            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val lockedIndexed =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("viewer_cache_rebuild_unlocked"),
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    includeProtectedVaultInPreview = false,
                )
            lockedIndexed.use { result ->
                assertFalse(result.preview.includesProtectedVault)
                assertEquals(1, result.preview.totalMessageCount)
                assertEquals(0, result.preview.attachmentCount)
                assertEquals(2, result.preview.protectedVaultCount)

                val rebuilt = result.store.buildUnlockedRestorePreview(result.preview)
                assertEquals(1, rebuilt.smsCount)
                assertEquals(0, rebuilt.mmsCount)
                assertEquals(2, rebuilt.vaultAndTrashCount)
                assertEquals(2, rebuilt.protectedVaultCount)
                assertEquals(3, rebuilt.totalMessageCount)
                assertEquals(1, rebuilt.attachmentCount)
                assertTrue(rebuilt.includesProtectedVault)
                assertEquals(1_765_000_040_000L, rebuilt.earliestTimestampEpochMs)
                assertEquals(1_765_000_060_000L, rebuilt.latestTimestampEpochMs)
                assertEquals(1, rebuilt.rulesCount)
                assertEquals(1, rebuilt.remindersCount)
                assertEquals(1, rebuilt.settingsCount)
                assertEquals(listOf(simRecord), rebuilt.simSubscriptions)
                assertEquals(3, rebuilt.conversations.size)
                assertFalse(rebuilt.conversations.first { it.conversationKey == "+15550007777" }.isProtected)
                assertTrue(rebuilt.conversations.first { it.conversationKey == "+15550008888" }.isProtected)
                assertTrue(rebuilt.conversations.first { it.conversationKey == "+15550009999" }.isProtected)

                val lockedHandoff =
                    buildSingleConversationRestorePreview(
                        template =
                            PendingRestorePreview(
                                archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                                displayName = "archive.psmsbak",
                                verifiedPayloadSha256 = result.verifiedPayloadSha256,
                                preview = rebuilt,
                            ),
                        conversationKey = "+15550008888",
                        includeProtectedVault = false,
                    )
                assertFalse(lockedHandoff.preview.includesProtectedVault)
                assertEquals(1, lockedHandoff.preview.totalMessageCount)
                assertFalse(lockedHandoff.preview.conversations.any { it.isProtected })
                assertTrue(lockedHandoff.selection.selectedConversationKeys.isEmpty())
            }
        }

    @Test
    fun restorePreview_vaultOnlyHeaderSettings_reportsZeroWhenLockedAndThreeWhenUnlocked() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val recoveryKey = RecoveryKey.generate()
            val vaultOnlySettings =
                mapOf(
                    BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY to "true",
                    BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATION_LABEL_KEY to "Private alert",
                    BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to
                        """[{"normalizedAddress":"+15552220002","displayAddress":"+1 555-222-0002","displayName":"Restored Vault Contact","createdAtMillis":5000}]""",
                )
            val archiveFile =
                buildEncryptedPsmsbk01Archive(
                    recoveryKey = recoveryKey,
                    settings = vaultOnlySettings,
                ) { }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(0, lockedPreview.settingsCount)
            assertFalse(lockedPreview.defaultSelection().includeSettings)

            val unlockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = true)
            assertEquals(3, unlockedPreview.settingsCount)
            assertTrue(unlockedPreview.defaultSelection().includeSettings)

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            indexer
                .indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("viewer_cache_vault_settings_locked"),
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    includeProtectedVaultInPreview = false,
                ).use { indexed ->
                    assertEquals(0, indexed.preview.settingsCount)
                }
            indexer
                .indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("viewer_cache_vault_settings_unlocked"),
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    includeProtectedVaultInPreview = true,
                ).use { indexed ->
                    assertEquals(3, indexed.preview.settingsCount)
                }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun restoreAppSettings_lockedSkipsVaultMetadataAndPreservesPreRegisteredContacts_unlockedMergesAll() =
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val database = buildInMemoryPrivateSmsDatabase(application)
            try {
                val contactsStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
                seedLocalVaultMetadata(database, contactsStore)
                val recoveryKey = RecoveryKey.generate()
                val archiveFile = buildVaultAndGeneralSettingsArchive(recoveryKey)
                val restoreManager =
                    BackupRestoreManager(
                        createPersistentRestoreStore(application, database),
                        PrivacySafeLogger(),
                    )

                val lockedOutcome =
                    restoreVaultSettingsArchive(
                        restoreManager = restoreManager,
                        archiveFile = archiveFile,
                        recoveryKey = recoveryKey,
                        stagingDirName = "staging_locked_vault_settings",
                        includeProtectedVault = false,
                    )
                assertTrue(lockedOutcome is RestoreOutcome.Completed)
                assertEquals("dark", database.appMetadataDao().getByKey("theme_preference")?.metadataValue)
                assertVaultMetadataState(
                    database = database,
                    contactsStore = contactsStore,
                    expectedDiscreetEnabled = "false",
                    expectedLabel = "Local label",
                    expectedContactAddresses = setOf("+15551110001"),
                )

                val unlockedOutcome =
                    restoreVaultSettingsArchive(
                        restoreManager = restoreManager,
                        archiveFile = archiveFile,
                        recoveryKey = recoveryKey,
                        stagingDirName = "staging_unlocked_vault_settings",
                        includeProtectedVault = true,
                    )
                assertTrue(unlockedOutcome is RestoreOutcome.Completed)
                assertVaultMetadataState(
                    database = database,
                    contactsStore = contactsStore,
                    expectedDiscreetEnabled = "true",
                    expectedLabel = "Restored label",
                    expectedContactAddresses = setOf("+15551110001", "+15552220002"),
                )
            } finally {
                if (database.isOpen) {
                    database.close()
                }
            }
        }

    private fun buildInMemoryPrivateSmsDatabase(application: Application): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private suspend fun seedLocalVaultMetadata(
        database: PrivateSmsDatabase,
        contactsStore: VaultPreRegisteredContactsStore,
    ) {
        assertTrue(
            contactsStore
                .registerContact(
                    rawAddress = "+1 555-111-0001",
                    displayName = "Existing Local Contact",
                    nowMillis = 1_000L,
                ).isSuccess,
        )
        database.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY,
                    metadataValue = "false",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATION_LABEL_KEY,
                    metadataValue = "Local label",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            ),
        )
    }

    private fun buildVaultAndGeneralSettingsArchive(recoveryKey: RecoveryKey): File =
        buildEncryptedPsmsbk01Archive(
            recoveryKey = recoveryKey,
            settings =
                mapOf(
                    "theme_preference" to "dark",
                    BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY to "true",
                    BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATION_LABEL_KEY to "Restored label",
                    BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to
                        """[{"normalizedAddress":"+15552220002","displayAddress":"+1 555-222-0002","displayName":"Restored Vault Contact","createdAtMillis":5000}]""",
                ),
        ) { }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun createPersistentRestoreStore(
        application: Application,
        database: PrivateSmsDatabase,
    ): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = null,
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = FakeTelephonyProviderGateway(),
            attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    tempFolder.newFolder("vault_settings_crypto"),
                    PassThroughMasterKeyWrapper(),
                ),
            externalPreferencesContributors = emptySet(),
        )

    private suspend fun restoreVaultSettingsArchive(
        restoreManager: BackupRestoreManager,
        archiveFile: File,
        recoveryKey: RecoveryKey,
        stagingDirName: String,
        includeProtectedVault: Boolean,
    ): RestoreOutcome =
        restoreManager.restoreFromArchiveStream(
            openArchiveStream = { FileInputStream(archiveFile) },
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
            conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
            stagingDirectory = tempFolder.newFolder(stagingDirName),
            contentSelection =
                RestoreContentSelection(
                    includeSettings = true,
                    includeProtectedVault = includeProtectedVault,
                ),
        )

    private suspend fun assertVaultMetadataState(
        database: PrivateSmsDatabase,
        contactsStore: VaultPreRegisteredContactsStore,
        expectedDiscreetEnabled: String,
        expectedLabel: String,
        expectedContactAddresses: Set<String>,
    ) {
        assertEquals(
            expectedDiscreetEnabled,
            database
                .appMetadataDao()
                .getByKey(BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY)
                ?.metadataValue,
        )
        assertEquals(
            expectedLabel,
            database
                .appMetadataDao()
                .getByKey(BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATION_LABEL_KEY)
                ?.metadataValue,
        )
        assertEquals(
            expectedContactAddresses,
            contactsStore.getContacts().map { it.normalizedAddress }.toSet(),
        )
    }

    private fun buildMixedVaultMetadataArchive(
        recoveryKey: RecoveryKey,
        simRecord: SimSubscriptionBackupRecord,
    ): File =
        buildEncryptedPsmsbk01Archive(
            recoveryKey = recoveryKey,
            simSubscriptions = listOf(simRecord),
            settings = mapOf("theme_preference" to "dark"),
        ) { writeRecord ->
            writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550007777", "Public viewer message", 1_765_000_040_000L)))
            writeRecord(
                NdjsonArchiveRecord.VaultTrashSms(
                    vaultSmsRecord(
                        id = 41L,
                        address = "+15550008888",
                        displayTitle = "ViewerVaultContact",
                        body = "VIEWER_VAULT_SECRET_SMS",
                        storageState = "VAULT_OWNED",
                        timestampMillis = 1_765_000_050_000L,
                    ),
                ),
            )
            writeRecord(NdjsonArchiveRecord.VaultTrashMms(vaultMmsWithAttachmentRecord()))
            writeRecord(
                NdjsonArchiveRecord.Rule(
                    SenderRuleRecord(
                        senderPattern = "BANK",
                        targetCategory = "FINANCE",
                        updatedAtEpochMs = 1_765_000_000_000L,
                    ),
                ),
            )
            writeRecord(
                NdjsonArchiveRecord.Reminder(
                    ReminderRecord(id = "rem-1", title = "Pay bill", dueEpochMs = 1_765_100_000_000L),
                ),
            )
        }

    private suspend fun previewArchive(
        archiveFile: File,
        recoveryKey: RecoveryKey,
        includeProtected: Boolean,
    ): RestoreArchivePreview {
        val restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), PrivacySafeLogger())
        val outcome =
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { FileInputStream(archiveFile) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                stagingDirectory = tempFolder.newFolder("staging_${UUID.randomUUID()}"),
                requirePreview = true,
                includeProtectedVaultInPreview = includeProtected,
            ) as RestoreOutcome.PreviewReady
        outcome.pendingSession?.close()
        return outcome.preview
    }

    private fun buildEncryptedPsmsbk01Archive(
        recoveryKey: RecoveryKey,
        simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList(),
        settings: Map<String, String> = emptyMap(),
        writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
    ): File {
        val archiveFile = tempFolder.newFile("vault_gate_${UUID.randomUUID()}.psmsbak")
        val backupId = UUID.randomUUID()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = FileOutputStream(archiveFile)

                override fun openInputStream(): InputStream = FileInputStream(archiveFile)
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = "vault-gating-test-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = 1_765_000_000_000L,
                    backupId = backupId.toString(),
                    appVersion = "1.0.0",
                    simSubscriptions = simSubscriptions,
                    settings = settings,
                ),
            )
            writeRecords(writer::writeRecord)
            writer.flush()
        }
        return archiveFile
    }
}

private fun publicSms(
    address: String,
    body: String,
    timestampEpochMs: Long,
): SmsMessageRecord =
    SmsMessageRecord(
        address = address,
        body = body,
        timestampEpochMs = timestampEpochMs,
        isIncoming = true,
    )

private fun trashedVaultMmsRecord(): VaultTrashMmsRecord =
    VaultTrashMmsRecord(
        originalMessageMetaId = 22L,
        threadId = 22L,
        address = "+15550004444",
        storageState = "TRASH_OWNED",
        originBeforeTrash = "VAULT_OWNED",
        timestampMillis = 1_765_000_005_000L,
        displayTitle = "TrashedVaultMmsContact",
        previewSummary = "TRASHED_VAULT_MMS_SECRET",
        createdAtMillis = 1_765_000_005_000L,
        updatedAtMillis = 1_765_000_005_000L,
        pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = 1_765_000_005L),
    )

private fun vaultMmsWithAttachmentRecord(): VaultTrashMmsRecord =
    VaultTrashMmsRecord(
        originalMessageMetaId = 42L,
        threadId = 42L,
        address = "+15550009999",
        storageState = "VAULT_OWNED",
        timestampMillis = 1_765_000_060_000L,
        displayTitle = "VaultMmsContact",
        previewSummary = "VAULT_MMS_PHOTO",
        createdAtMillis = 1_765_000_060_000L,
        updatedAtMillis = 1_765_000_060_000L,
        pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = 1_765_000_060L),
        parts =
            listOf(
                ArchivedMmsPartRecord(
                    seqOrder = 0,
                    seq = 0,
                    contentType = "image/jpeg",
                    fileName = "secret.jpg",
                    plaintextByteSize = 1024L,
                ),
            ),
    )

@Suppress("LongParameterList")
private fun vaultSmsRecord(
    id: Long,
    address: String,
    displayTitle: String,
    body: String,
    storageState: String,
    timestampMillis: Long,
    originBeforeTrash: String? = null,
): VaultTrashSmsRecord =
    VaultTrashSmsRecord(
        originalMessageMetaId = id,
        threadId = id,
        address = address,
        storageState = storageState,
        originBeforeTrash = originBeforeTrash,
        timestampMillis = timestampMillis,
        displayTitle = displayTitle,
        previewSummary = body,
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
        body = body,
    )

private fun tombstoneRecord(
    metaId: Long,
    ownershipState: String,
): SuppressionTombstoneRecord =
    SuppressionTombstoneRecord(
        originalMessageMetaId = metaId,
        protocol = "SMS",
        suppressedProviderId = metaId + 1_000L,
        suppressedProviderUri = "content://sms/${metaId + 1_000L}",
        envelopeFingerprint = "fp-$metaId",
        ownershipState = ownershipState,
        createdAtMillis = 1_765_000_050_000L,
    )

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN630VaultRestoreGatingRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun vaultLockDuringSingleVaultThreadPreview_blocksRestoreInsteadOfWideningToFullArchive() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val recoveryKey = RecoveryKey.generate()
                val archiveFile = buildPublicAndVaultArchive(recoveryKey)
                val store = InMemorySmsRestoreStore()
                val vaultAuth = createUnlockedVaultAuth()
                val viewModel = createTestViewModel(dispatcher, store, archiveFile, vaultAuth)
                advanceUntilIdle()

                openUnlockedRestorePreview(viewModel, recoveryKey)
                advanceUntilIdle()

                val pending = viewModel.uiState.value.pendingRestorePreview
                assertNotNull(pending)
                viewModel.onUpdateRestorePreviewSelection(
                    RestoreContentSelection(
                        includeSms = true,
                        includeMmsAttachments = true,
                        includeRules = false,
                        includeReminders = false,
                        includeFinance = false,
                        includeSettings = false,
                        selectedConversationKeys = setOf("+15550009999"),
                        includeProtectedVault = true,
                    ),
                )

                vaultAuth.lockVaultSession()
                viewModel.onVaultAccessStateChanged()

                val sanitized =
                    viewModel.uiState.value.pendingRestorePreview
                        ?.selection
                assertNotNull(sanitized)
                assertTrue(sanitized!!.selectedConversationKeys.isEmpty())
                assertFalse(sanitized.includeSms)
                assertFalse(sanitized.includeMmsAttachments)
                assertFalse(sanitized.includeProtectedVault)
                assertFalse(sanitized.hasAnySelection)

                viewModel.onConfirmRestorePreview()
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.isRestoring)
                assertTrue(store.currentMessages().isEmpty())
                assertTrue(store.restoredVaultTrashSms().isEmpty())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun onConfirmRestorePreview_rechecksVaultAccessAndBlocksRaceBeforeStateCallback() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val recoveryKey = RecoveryKey.generate()
                val archiveFile = buildPublicAndVaultArchive(recoveryKey)
                val store = InMemorySmsRestoreStore()
                val vaultAuth = createUnlockedVaultAuth()
                val viewModel = createTestViewModel(dispatcher, store, archiveFile, vaultAuth)
                advanceUntilIdle()

                openUnlockedRestorePreview(viewModel, recoveryKey)
                advanceUntilIdle()

                viewModel.onUpdateRestorePreviewSelection(
                    RestoreContentSelection(
                        includeSms = true,
                        includeMmsAttachments = true,
                        includeRules = false,
                        includeReminders = false,
                        includeFinance = false,
                        includeSettings = false,
                        selectedConversationKeys = setOf("+15550009999"),
                        includeProtectedVault = true,
                    ),
                )

                // Lock without calling onVaultAccessStateChanged() first to verify confirm-time re-check.
                vaultAuth.lockVaultSession()
                viewModel.onConfirmRestorePreview()
                advanceUntilIdle()

                val sanitized =
                    viewModel.uiState.value.pendingRestorePreview
                        ?.selection
                assertNotNull(sanitized)
                assertFalse(sanitized!!.includeSms)
                assertFalse(sanitized.includeMmsAttachments)
                assertFalse(sanitized.includeProtectedVault)
                assertFalse(sanitized.hasAnySelection)
                assertFalse(viewModel.uiState.value.isRestoring)
                assertTrue(store.currentMessages().isEmpty())
                assertTrue(store.restoredVaultTrashSms().isEmpty())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun mixedVaultAndPublicSelection_whenVaultLocks_keepsPublicThreadAndExcludesProtectedVault() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val recoveryKey = RecoveryKey.generate()
                val archiveFile = buildPublicAndVaultArchive(recoveryKey)
                val store = InMemorySmsRestoreStore()
                val vaultAuth = createUnlockedVaultAuth()
                val viewModel = createTestViewModel(dispatcher, store, archiveFile, vaultAuth)
                advanceUntilIdle()

                openUnlockedRestorePreview(viewModel, recoveryKey)
                advanceUntilIdle()

                viewModel.onUpdateRestorePreviewSelection(
                    RestoreContentSelection(
                        includeSms = true,
                        includeMmsAttachments = false,
                        includeRules = false,
                        includeReminders = false,
                        includeFinance = false,
                        includeSettings = false,
                        selectedConversationKeys = setOf("+15550001111", "+15550009999"),
                        includeProtectedVault = true,
                    ),
                )

                vaultAuth.lockVaultSession()
                viewModel.onVaultAccessStateChanged()

                val sanitized =
                    viewModel.uiState.value.pendingRestorePreview
                        ?.selection
                assertNotNull(sanitized)
                assertEquals(setOf("+15550001111"), sanitized!!.selectedConversationKeys)
                assertTrue(sanitized.includeSms)
                assertFalse(sanitized.includeProtectedVault)

                viewModel.onConfirmRestorePreview()
                advanceUntilIdle()

                assertNull(viewModel.uiState.value.pendingRestorePreview)
                assertEquals(listOf("+15550001111"), store.currentMessages().map { it.address })
                assertTrue(store.restoredVaultTrashSms().isEmpty())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun lockedArchiveViewerHandoff_disablesSmsForHiddenVaultThreadAndAllowsPublicThread() {
        val template =
            PendingRestorePreview(
                archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                displayName = "archive.psmsbak",
                verifiedPayloadSha256 = "abc",
                preview =
                    RestoreArchivePreview(
                        smsCount = 1,
                        attachmentCount = 1,
                        vaultAndTrashCount = 1,
                        protectedVaultCount = 1,
                        includesProtectedVault = true,
                        conversations =
                            listOf(
                                RestoreConversationSummary("+15550007777", "Public", 1, 1_000L, 1_000L, "Public msg", false),
                                RestoreConversationSummary("+15550008888", "VaultContact", 1, 2_000L, 2_000L, "SECRET", true),
                            ),
                    ),
            )

        val hiddenVaultHandoff =
            buildSingleConversationRestorePreview(
                template = template,
                conversationKey = "+15550008888",
                includeProtectedVault = false,
            )
        assertTrue(hiddenVaultHandoff.selection.selectedConversationKeys.isEmpty())
        assertFalse(hiddenVaultHandoff.selection.includeSms)
        assertFalse(hiddenVaultHandoff.selection.includeMmsAttachments)
        assertFalse(hiddenVaultHandoff.selection.includeProtectedVault)
        assertFalse(hiddenVaultHandoff.selection.hasAnySelection)

        val publicHandoff =
            buildSingleConversationRestorePreview(
                template = template,
                conversationKey = "+15550007777",
                includeProtectedVault = false,
            )
        assertEquals(setOf("+15550007777"), publicHandoff.selection.selectedConversationKeys)
        assertTrue(publicHandoff.selection.includeSms)
        assertTrue(publicHandoff.selection.includeMmsAttachments)
        assertFalse(publicHandoff.selection.includeProtectedVault)
        assertTrue(publicHandoff.selection.hasAnySelection)
    }

    @Test
    fun backupRestoreManager_filtersProtectedVaultAndTombstonesWhenIncludeProtectedVaultIsFalse() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile = buildFullVaultAndTrashArchive(recoveryKey)

            val lockedDelegate = InMemorySmsRestoreStore()
            val lockedStore = RecordingVaultRestoreStore(lockedDelegate)
            val lockedOutcome =
                BackupRestoreManager(lockedStore, PrivacySafeLogger()).restoreFromArchiveStream(
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    stagingDirectory = tempFolder.newFolder("staging_locked_${UUID.randomUUID()}"),
                    contentSelection = RestoreContentSelection(includeProtectedVault = false),
                ) as RestoreOutcome.Completed

            assertEquals(listOf("+15550001111"), lockedDelegate.currentMessages().map { it.address })
            assertEquals(listOf(100L), lockedDelegate.restoredVaultTrashSms().map { it.originalMessageMetaId })
            assertTrue(lockedDelegate.restoredVaultTrashMms().isEmpty())
            assertTrue(lockedStore.vaultedThreads.isEmpty())
            assertEquals(listOf(100L), lockedStore.tombstones.map { it.originalMessageMetaId })
            assertEquals(0, lockedOutcome.summary.vaultItemsRestored)
            assertEquals(1, lockedOutcome.summary.trashItemsRestored)
            assertEquals(0, lockedOutcome.summary.vaultedThreadsRestored)
            assertEquals(1, lockedOutcome.summary.tombstonesRestored)

            val unlockedDelegate = InMemorySmsRestoreStore()
            val unlockedStore = RecordingVaultRestoreStore(unlockedDelegate)
            val unlockedOutcome =
                BackupRestoreManager(unlockedStore, PrivacySafeLogger()).restoreFromArchiveStream(
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    stagingDirectory = tempFolder.newFolder("staging_unlocked_${UUID.randomUUID()}"),
                    contentSelection = RestoreContentSelection(),
                ) as RestoreOutcome.Completed

            assertEquals(listOf(100L, 101L, 102L), unlockedDelegate.restoredVaultTrashSms().map { it.originalMessageMetaId })
            assertEquals(listOf(42L), unlockedDelegate.restoredVaultTrashMms().map { it.originalMessageMetaId })
            assertEquals(1, unlockedStore.vaultedThreads.size)
            assertEquals(setOf(100L, 101L, 102L, 42L), unlockedStore.tombstones.map { it.originalMessageMetaId }.toSet())
            assertEquals(4, unlockedOutcome.summary.tombstonesRestored)
        }

    private fun createUnlockedVaultAuth(): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            pbkdf2Iterations = 1_000,
        ).apply {
            configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
            lockVaultSession()
            assertTrue(unlockVaultWithPin("123456".toCharArray()))
        }

    private fun createTestViewModel(
        dispatcher: CoroutineDispatcher,
        store: InMemorySmsRestoreStore,
        archiveFile: File,
        vaultAuth: VaultAuthSessionManager,
    ): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = dispatcher
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
            }
        val prefs = context.getSharedPreferences("wave_n630_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val configRepo = SharedPrefsBackupConfigRepository(context = context, prefs = prefs, registerErasureHook = false)
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), PrivacySafeLogger())
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = configRepo,
                        safStorage = safStorage,
                        driveSyncClient = NoOpDriveSyncClient,
                        logger = PrivacySafeLogger(),
                        dispatcherProvider = dispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = store,
                        logger = PrivacySafeLogger(),
                        dispatcherProvider = dispatchers,
                    ),
                archiveStreamOpener = BackupArchiveStreamOpener { FileInputStream(archiveFile) },
                dispatcherProvider = dispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        ioDispatcher = dispatcher,
                        estimateDebounceMs = 0L,
                        requireRestorePreview = true,
                    ),
                vaultAuthSessionManager = vaultAuth,
            ),
        )
    }

    private fun openUnlockedRestorePreview(
        viewModel: BackupSettingsViewModel,
        recoveryKey: RecoveryKey,
    ) {
        viewModel.onRestoreArchiveUriSelected(
            uriString = "content://docs/vault-lock-test.psmsbak",
            displayName = "vault-lock-test.psmsbak",
        )
        viewModel.onUnlockAndRestore(BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode))
    }

    private fun buildPublicAndVaultArchive(recoveryKey: RecoveryKey): File =
        buildEncryptedArchive(recoveryKey) { writeRecord ->
            writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550001111", "Public hello", 1_765_000_001_000L)))
            writeRecord(
                NdjsonArchiveRecord.VaultTrashSms(
                    vaultSmsRecord(
                        id = 10L,
                        address = "+15550009999",
                        displayTitle = "VaultContact",
                        body = "VAULT_SECRET",
                        storageState = "VAULT_OWNED",
                        timestampMillis = 1_765_000_002_000L,
                    ),
                ),
            )
        }

    private fun buildFullVaultAndTrashArchive(recoveryKey: RecoveryKey): File =
        buildEncryptedArchive(recoveryKey) { writeRecord ->
            writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550001111", "Public hello", 1_765_000_001_000L)))
            writeRecord(
                NdjsonArchiveRecord.VaultTrashSms(
                    vaultSmsRecord(
                        100L,
                        "+15550002222",
                        "RegularTrash",
                        "Regular trash SMS",
                        "TRASH_OWNED",
                        1_765_000_002_000L,
                        "PROVIDER_BACKED",
                    ),
                ),
            )
            writeRecord(NdjsonArchiveRecord.SuppressionTombstone(tombstoneRecord(100L, "TRASH_OWNED")))
            writeRecord(
                NdjsonArchiveRecord.VaultTrashSms(
                    vaultSmsRecord(101L, "+15550009999", "VaultSms", "Vault SMS secret", "VAULT_OWNED", 1_765_000_003_000L),
                ),
            )
            writeRecord(NdjsonArchiveRecord.SuppressionTombstone(tombstoneRecord(101L, "VAULT_OWNED")))
            writeRecord(
                NdjsonArchiveRecord.VaultTrashSms(
                    vaultSmsRecord(
                        102L,
                        "+15550003333",
                        "TrashedVault",
                        "Trashed Vault SMS",
                        "TRASH_OWNED",
                        1_765_000_004_000L,
                        "VAULT_OWNED",
                    ),
                ),
            )
            writeRecord(NdjsonArchiveRecord.SuppressionTombstone(tombstoneRecord(102L, "TRASH_OWNED")))
            writeRecord(NdjsonArchiveRecord.VaultTrashMms(vaultMmsWithAttachmentRecord()))
            writeRecord(NdjsonArchiveRecord.SuppressionTombstone(tombstoneRecord(42L, "VAULT_OWNED")))
            writeRecord(
                NdjsonArchiveRecord.VaultedThread(
                    VaultedThreadRecord(threadId = 99L, normalizedAddressKey = "+15550009999", lockedAtMillis = 1_765_000_005_000L),
                ),
            )
        }

    private fun buildEncryptedArchive(
        recoveryKey: RecoveryKey,
        writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
    ): File {
        val archiveFile = tempFolder.newFile("wave_n630_${UUID.randomUUID()}.psmsbak")
        val backupId = UUID.randomUUID()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = FileOutputStream(archiveFile)

                override fun openInputStream(): InputStream = FileInputStream(archiveFile)
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = "wave-n630-test-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = 1_765_000_000_000L,
                    backupId = backupId.toString(),
                    appVersion = "1.0.0",
                ),
            )
            writeRecords(writer::writeRecord)
            writer.flush()
        }
        return archiveFile
    }
}

private class RecordingVaultRestoreStore(
    private val delegate: InMemorySmsRestoreStore,
) : SmsRestoreStore by delegate {
    val vaultedThreads = mutableListOf<VaultedThreadRecord>()
    val tombstones = mutableListOf<SuppressionTombstoneRecord>()

    override suspend fun restoreVaultedThread(
        record: VaultedThreadRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Boolean {
        vaultedThreads.add(record)
        return delegate.restoreVaultedThread(record, resolveThreadIdByNormalizedAddress)
    }

    override suspend fun restoreSuppressionTombstone(
        record: SuppressionTombstoneRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): Boolean {
        tombstones.add(record)
        return delegate.restoreSuppressionTombstone(record, resolveSmsProviderId)
    }

    override suspend fun restoreVaultedThreadsAndTombstonesBatch(
        vaultedThreads: List<VaultedThreadRecord>,
        tombstones: List<SuppressionTombstoneRecord>,
        resolveSmsProviderId: (String) -> Long?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Pair<Int, Int> {
        this.vaultedThreads.addAll(vaultedThreads)
        this.tombstones.addAll(tombstones)
        return delegate.restoreVaultedThreadsAndTombstonesBatch(
            vaultedThreads = vaultedThreads,
            tombstones = tombstones,
            resolveSmsProviderId = resolveSmsProviderId,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
        )
    }
}
