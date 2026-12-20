package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@Suppress("LargeClass", "LongMethod")
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreAndSyncFixesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: ThreadAwareFakeSmsContentProvider
    private lateinit var mmsProvider: FixesFakeMmsThreadContentProvider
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
        smsProvider = Robolectric.setupContentProvider(ThreadAwareFakeSmsContentProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(FixesFakeMmsThreadContentProvider::class.java, "mms")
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

    // -------------------------------------------------------------------------
    // Issue 1: Canonical sms:<id> classification_audit_records round-trip &
    // backward-compatible bare numeric ID import
    // -------------------------------------------------------------------------

    @Test
    fun canonicalSmsAuditKey_roundTripsCategoryCustomFolderAndOtpLabels() =
        runBlocking {
            smsProvider.insertRow(
                address = "AX-HDFCBK-S",
                body = "Your OTP is 482910 for HDFC Bank login",
                date = 1_766_100_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 10L,
            )
            val originalSmsId = smsProvider.rows.single().id
            database.classificationAuditDao().upsertAll(
                listOf(
                    sampleAudit(
                        messageId = "sms:$originalSmsId",
                        category = SmsCategory.TRANSACTIONS.name,
                        customFolderName = "Banking",
                        labelsCsv = "OTP,BANKING",
                        evaluatedAtEpochMs = 1_766_100_001_000L,
                    ),
                ),
            )

            // Verify legacy DeviceBackupPayloadProvider.collectPayload also resolves canonical sms:<id>
            val payloadProvider = DeviceBackupPayloadProvider(application, Provider { database })
            val collected = payloadProvider.collectPayload(1_766_100_005_000L)
            assertEquals(SmsCategory.TRANSACTIONS.name, collected.messages.single().category)
            assertEquals(listOf("OTP", "BANKING"), collected.messages.single().labels)

            val safDir = tempFolder.newFolder("issue1_canonical")
            val archiveFile = runBackupToSaf(safDir, FakeTelephonyProviderGateway())

            // Simulate target device with fresh DB and shifted SMS provider IDs
            smsProvider.rows.clear()
            smsProvider.nextId = 500L
            database.clearAllTables()

            val outcome = restoreFromSafArchive(archiveFile, safDir, FakeTelephonyProviderGateway())
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)

            val restoredSmsId = smsProvider.rows.single().id
            assertNotEquals(originalSmsId, restoredSmsId)

            val canonicalAudit = database.classificationAuditDao().getByMessageId("sms:$restoredSmsId")
            assertNotNull("Expected audit stored under canonical sms:$restoredSmsId key", canonicalAudit)
            assertEquals(SmsCategory.TRANSACTIONS.name, canonicalAudit!!.category)
            assertEquals("Banking", canonicalAudit.customFolderName)
            assertEquals("BANKING,OTP", canonicalAudit.labelsCsv)
            assertNull(
                "Bare numeric key must not be written for newly restored audit",
                database.classificationAuditDao().getByMessageId(restoredSmsId.toString()),
            )
        }

    @Test
    fun legacyBareNumericAuditKey_exportsAndCanonicalizesOnRestore() =
        runBlocking {
            smsProvider.insertRow(
                address = "+919800001122",
                body = "Legacy bare-key OTP 123456",
                date = 1_766_100_010_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 20L,
            )
            val originalSmsId = smsProvider.rows.single().id
            // Seed legacy bare numeric key in source DB
            database.classificationAuditDao().upsertAll(
                listOf(
                    sampleAudit(
                        messageId = originalSmsId.toString(),
                        category = SmsCategory.PROMOTIONS.name,
                        customFolderName = "Deals",
                        labelsCsv = "OTP",
                        evaluatedAtEpochMs = 1_766_100_010_000L,
                    ),
                ),
            )

            val safDir = tempFolder.newFolder("issue1_legacy")
            val archiveFile = runBackupToSaf(safDir, FakeTelephonyProviderGateway())

            // On target device, keep existing SMS row and seed a legacy bare-ID audit row to verify merge+canonicalize
            database.clearAllTables()
            database.classificationAuditDao().upsertAll(
                listOf(
                    sampleAudit(
                        messageId = originalSmsId.toString(),
                        category = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        labelsCsv = "EXISTING_TAG",
                        evaluatedAtEpochMs = 1_766_100_010_000L,
                    ),
                ),
            )

            val outcome =
                restoreFromSafArchive(
                    archiveUri = archiveFile,
                    safDir = safDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                )
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)

            val canonicalAudit = database.classificationAuditDao().getByMessageId("sms:$originalSmsId")
            assertNotNull("Expected merged audit under canonical sms:$originalSmsId", canonicalAudit)
            assertEquals(SmsCategory.PROMOTIONS.name, canonicalAudit!!.category)
            assertEquals("Deals", canonicalAudit.customFolderName)
            assertEquals("EXISTING_TAG,OTP", canonicalAudit.labelsCsv)
        }

    // -------------------------------------------------------------------------
    // Issue 2: Streaming restore Pass 2 transaction atomicity & rollback
    // -------------------------------------------------------------------------

    @Test
    fun streamingRestorePass2_rollsBackRoomTransactionOnMidwayIoErrorCancellationAndTamper() =
        runBlocking {
            val passphrase = "pass2-atomicity-passphrase".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val engine = StreamingBackupEngine()
            val archiveFile = tempFolder.newFile("pass2_atomic.psmsbak")
            val fileStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }

            engine.createAndVerifyBackup(
                destinationStore = fileStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = 1_766_200_000_000L,
            ) { out ->
                val writer = BackupArchiveNdjsonCodec.openWriter(out)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 15,
                        backupId = UUID.randomUUID().toString(),
                        createdAtEpochMs = 1_766_200_000_000L,
                        settings = mapOf("default_inbox_tab" to "TRANSACTIONS"),
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.CustomFolder(
                        CustomFolderBackupRecord(
                            folderId = "folder-atomic-1",
                            displayName = "Receipts",
                            normalizedName = "receipts",
                            createdAtEpochMillis = 1_766_200_000_000L,
                            updatedAtEpochMillis = 1_766_200_000_000L,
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
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )
            val txRunner =
                object : SuspendRestoreTransactionRunner {
                    override suspend fun <T> runInTransaction(block: suspend () -> T): T = restoreStore.runInRestoreTransaction(block)
                }

            // 1. Midway IOException -> Room transaction must roll back
            val ioPrepared =
                engine.beginRestorePass1Suspend(
                    sourceStore = fileStore,
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    stagingDirectory = tempFolder.newFolder("stage_io"),
                ) { _, _ -> Unit }
            try {
                var ioFailed = false
                try {
                    ioPrepared.executePass2Suspend(transactionRunner = txRunner) { _, _ ->
                        restoreStore.restoreCustomFoldersBatch(
                            listOf(
                                CustomFolderBackupRecord(
                                    folderId = "folder-midway-io",
                                    displayName = "PartialIO",
                                    normalizedName = "partialio",
                                    createdAtEpochMillis = 1L,
                                    updatedAtEpochMillis = 1L,
                                ),
                            ),
                        )
                        throw IOException("Simulated midway I/O failure")
                    }
                } catch (_: IOException) {
                    ioFailed = true
                }
                assertTrue("Expected IOException to propagate", ioFailed)
                assertTrue(
                    "Database must roll back partial writes on midway IOException",
                    database.customFolderDao().getAllFolders().isEmpty(),
                )
            } finally {
                ioPrepared.close()
            }

            // 2. Coroutine CancellationException -> Room transaction must roll back
            val cancelPrepared =
                engine.beginRestorePass1Suspend(
                    sourceStore = fileStore,
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    stagingDirectory = tempFolder.newFolder("stage_cancel"),
                ) { _, _ -> Unit }
            try {
                var cancelled = false
                try {
                    cancelPrepared.executePass2Suspend(transactionRunner = txRunner) { _, _ ->
                        restoreStore.restoreCustomFoldersBatch(
                            listOf(
                                CustomFolderBackupRecord(
                                    folderId = "folder-midway-cancel",
                                    displayName = "PartialCancel",
                                    normalizedName = "partialcancel",
                                    createdAtEpochMillis = 1L,
                                    updatedAtEpochMillis = 1L,
                                ),
                            ),
                        )
                        throw CancellationException("Simulated cancellation midway through Pass 2")
                    }
                } catch (_: CancellationException) {
                    cancelled = true
                }
                assertTrue("Expected CancellationException to propagate", cancelled)
                assertTrue(
                    "Database must roll back partial writes on CancellationException",
                    database.customFolderDao().getAllFolders().isEmpty(),
                )
            } finally {
                cancelPrepared.close()
            }

            // 3. Ciphertext tamper between Pass 1 and Pass 2 -> Room transaction must roll back
            val originalBytes = archiveFile.readBytes()
            val openCount = AtomicInteger(0)
            val mutatingStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream() = throw UnsupportedOperationException()

                    override fun openInputStream(): InputStream {
                        val attempt = openCount.incrementAndGet()
                        val bytes = originalBytes.copyOf()
                        if (attempt >= 2) {
                            // Corrupt the trailing ciphertext bytes so Pass 2 fails AEAD/EOF verification
                            bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
                        }
                        return ByteArrayInputStream(bytes)
                    }
                }
            val tamperPrepared =
                engine.beginRestorePass1Suspend(
                    sourceStore = mutatingStore,
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    stagingDirectory = tempFolder.newFolder("stage_tamper"),
                ) { _, _ -> Unit }
            try {
                var tamperDetected = false
                try {
                    tamperPrepared.executePass2Suspend(transactionRunner = txRunner) { verifiedStream, _ ->
                        // Write a DB row BEFORE draining the tampered stream to EOF
                        restoreStore.restoreCustomFoldersBatch(
                            listOf(
                                CustomFolderBackupRecord(
                                    folderId = "folder-before-tamper",
                                    displayName = "BeforeTamper",
                                    normalizedName = "beforetamper",
                                    createdAtEpochMillis = 1L,
                                    updatedAtEpochMillis = 1L,
                                ),
                            ),
                        )
                        // Drain remaining stream to trigger Tink AEAD / finishAndVerify failure
                        verifiedStream.readBytes()
                    }
                } catch (_: GeneralSecurityException) {
                    tamperDetected = true
                } catch (_: IOException) {
                    // Tink StreamingAead throws IOException wrapping GeneralSecurityException on corrupted segment
                    tamperDetected = true
                }
                assertTrue("Expected tampered Pass 2 ciphertext to fail verification", tamperDetected)
                assertTrue(
                    "Database must roll back partial writes on ciphertext tamper",
                    database.customFolderDao().getAllFolders().isEmpty(),
                )
            } finally {
                tamperPrepared.close()
            }
        }

    // -------------------------------------------------------------------------
    // Issue 3: Passbook custom categories & merchant rules metadata keys
    // -------------------------------------------------------------------------

    @Test
    fun passbookCustomCategoriesAndMerchantRules_allowedAndRoundTrippedEvenFinanceOnly() =
        runBlocking {
            assertTrue(BackupSettingsAllowlist.isAllowedKey(BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY))
            assertTrue(
                BackupSettingsAllowlist.isAllowedKey(BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY),
            )
            assertFalse(BackupSettingsAllowlist.isAllowedKey("vault_pin_hash"))

            val customCategoriesJson =
                """[{"id":"pets","label":"Pets","createdAtEpochMillis":1766300000000}]"""
            val merchantRulesJson =
                """{"pawsome_vet":"custom:pets","blue_tokai":"DINING"}"""

            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY,
                    metadataValue = customCategoriesJson,
                    createdAtEpochMillis = 1_766_300_001_000L,
                    updatedAtEpochMillis = 1_766_300_001_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
                    metadataValue = merchantRulesJson,
                    createdAtEpochMillis = 1_766_300_002_000L,
                    updatedAtEpochMillis = 1_766_300_002_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "default_inbox_tab",
                    metadataValue = "TRANSACTIONS",
                    createdAtEpochMillis = 1_766_300_003_000L,
                    updatedAtEpochMillis = 1_766_300_003_000L,
                ),
            )

            // Export with finance-only selection (includeSettings = false, includeFinance = true)
            val safDir = tempFolder.newFolder("issue3_passbook")
            val archiveFile =
                runBackupToSaf(
                    safDir = safDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                )

            database.clearAllTables()

            // Restore with finance-only selection (includeSettings = false, includeFinance = true)
            val outcome =
                restoreFromSafArchive(
                    archiveUri = archiveFile,
                    safDir = safDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    restoreSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                )
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)

            assertEquals(
                customCategoriesJson,
                database
                    .appMetadataDao()
                    .getByKey(BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY)
                    ?.metadataValue,
            )
            assertEquals(
                merchantRulesJson,
                database
                    .appMetadataDao()
                    .getByKey(BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY)
                    ?.metadataValue,
            )
            assertNull(
                "Non-passbook setting should not be exported when includeSettings=false",
                database.appMetadataDao().getByKey("default_inbox_tab"),
            )
        }

    @Test
    fun passbookMetadataKeys_excludedOnExportAndRestoreWhenIncludeSettingsTrueAndIncludeFinanceFalse() =
        runBlocking {
            val remoteCategoriesJson = """[{"id":"remote","label":"Remote","createdAtEpochMillis":1}]"""
            val remoteRulesJson = """{"coffee_shop":"DINING"}"""

            // Part 1: Export opt-out (includeSettings = true, includeFinance = false)
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY,
                    metadataValue = remoteCategoriesJson,
                    createdAtEpochMillis = 1_766_310_001_000L,
                    updatedAtEpochMillis = 1_766_310_001_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
                    metadataValue = remoteRulesJson,
                    createdAtEpochMillis = 1_766_310_002_000L,
                    updatedAtEpochMillis = 1_766_310_002_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "default_inbox_tab",
                    metadataValue = "PROMOTIONS",
                    createdAtEpochMillis = 1_766_310_003_000L,
                    updatedAtEpochMillis = 1_766_310_003_000L,
                ),
            )

            val exportOptOutDir = tempFolder.newFolder("issue3_export_opt_out")
            val exportOptOutArchive =
                runBackupToSaf(
                    safDir = exportOptOutDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                )

            database.clearAllTables()

            val exportOptOutOutcome =
                restoreFromSafArchive(
                    archiveUri = exportOptOutArchive,
                    safDir = exportOptOutDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    restoreSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = true,
                        ),
                )
            assertTrue("Expected Completed outcome, got $exportOptOutOutcome", exportOptOutOutcome is RestoreOutcome.Completed)
            assertEquals("PROMOTIONS", database.appMetadataDao().getByKey("default_inbox_tab")?.metadataValue)
            assertNull(
                "Passbook custom categories must not be exported when includeFinance=false",
                database.appMetadataDao().getByKey(BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY),
            )
            assertNull(
                "Passbook merchant rules must not be exported when includeFinance=false",
                database.appMetadataDao().getByKey(BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY),
            )

            // Part 2: Restore opt-out (includeSettings = true, includeFinance = false) must not overwrite local Passbook metadata
            database.clearAllTables()
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY,
                    metadataValue = remoteCategoriesJson,
                    createdAtEpochMillis = 1_766_320_001_000L,
                    updatedAtEpochMillis = 1_766_320_001_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
                    metadataValue = remoteRulesJson,
                    createdAtEpochMillis = 1_766_320_002_000L,
                    updatedAtEpochMillis = 1_766_320_002_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "default_inbox_tab",
                    metadataValue = "PROMOTIONS",
                    createdAtEpochMillis = 1_766_320_003_000L,
                    updatedAtEpochMillis = 1_766_320_003_000L,
                ),
            )

            val fullBackupDir = tempFolder.newFolder("issue3_restore_opt_out")
            val fullBackupArchive =
                runBackupToSaf(
                    safDir = fullBackupDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    contentSelection =
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = true,
                        ),
                )

            val localCategoriesJson = """[{"id":"local","label":"Local","createdAtEpochMillis":2}]"""
            val localRulesJson = """{"local_grocer":"GROCERIES"}"""
            database.clearAllTables()
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY,
                    metadataValue = localCategoriesJson,
                    createdAtEpochMillis = 1_766_330_001_000L,
                    updatedAtEpochMillis = 1_766_330_001_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
                    metadataValue = localRulesJson,
                    createdAtEpochMillis = 1_766_330_002_000L,
                    updatedAtEpochMillis = 1_766_330_002_000L,
                ),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "default_inbox_tab",
                    metadataValue = "PERSONAL",
                    createdAtEpochMillis = 1_766_330_003_000L,
                    updatedAtEpochMillis = 1_766_330_003_000L,
                ),
            )

            val restoreOptOutOutcome =
                restoreFromSafArchive(
                    archiveUri = fullBackupArchive,
                    safDir = fullBackupDir,
                    providerGateway = FakeTelephonyProviderGateway(),
                    restoreSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = true,
                        ),
                )
            assertTrue("Expected Completed outcome, got $restoreOptOutOutcome", restoreOptOutOutcome is RestoreOutcome.Completed)
            assertEquals("PROMOTIONS", database.appMetadataDao().getByKey("default_inbox_tab")?.metadataValue)
            assertEquals(
                "Local Passbook custom categories must not be overwritten when includeFinance=false",
                localCategoriesJson,
                database.appMetadataDao().getByKey(BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY)?.metadataValue,
            )
            assertEquals(
                "Local Passbook merchant rules must not be overwritten when includeFinance=false",
                localRulesJson,
                database.appMetadataDao().getByKey(BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY)?.metadataValue,
            )
        }

    // -------------------------------------------------------------------------
    // Issue 4: MMS-only and group MMS thread preferences survive restore
    // without colliding with 1:1 chats
    // -------------------------------------------------------------------------

    @Test
    fun mmsOnlyAndGroupMmsThreadPreferences_roundTripWithoutCollidingWithOneToOneChats() =
        runBlocking {
            // Source device threads:
            // - thread 101: 1:1 SMS chat with Alice (+15551112222)
            // - thread 202: MMS-only 1:1 chat with Carol (+15553334444)
            // - thread 303: Group MMS chat with Alice (+15551112222) & Bob (+15552223333)
            smsProvider.insertRow(
                address = "+1 555-111-2222",
                body = "Hi Alice 1:1",
                date = 1_766_400_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 101L,
            )
            val sourceGateway = ExplicitMmsTelephonyGateway()
            sourceGateway.seedExplicitMms(
                threadId = 202L,
                addresses = listOf("+1 (555) 333-4444", "insert-address-token"),
                text = "MMS-only 1:1 with Carol",
                dateSeconds = 1_766_400_002L,
            )
            sourceGateway.seedExplicitMms(
                threadId = 303L,
                addresses = listOf("+1 555-222-3333", "insert-address-token", "+1 555-111-2222"),
                text = "Group MMS with Alice and Bob",
                dateSeconds = 1_766_400_003L,
            )

            // Seed thread triage + notification preferences for all 3 threads
            database.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:101",
                        isPinned = false,
                        pinnedAtMillis = 0L,
                        isStarred = false,
                        isArchived = false,
                        isMuted = false,
                        updatedAtMillis = 1_766_400_010_000L,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:202",
                        isPinned = true,
                        pinnedAtMillis = 1_766_400_011_000L,
                        isStarred = false,
                        isArchived = false,
                        isMuted = true,
                        updatedAtMillis = 1_766_400_011_000L,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:303",
                        isPinned = true,
                        pinnedAtMillis = 1_766_400_012_000L,
                        isStarred = false,
                        isArchived = true,
                        isMuted = true,
                        updatedAtMillis = 1_766_400_012_000L,
                    ),
                ),
            )
            database.conversationNotificationPreferenceDao().upsertAll(
                listOf(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:202",
                        alertLevel = "SILENT",
                        isMuted = true,
                        soundUri = "content://sounds/carol",
                        vibrationEnabled = false,
                        bypassDnd = false,
                        customChannelId = "ch_carol",
                        updatedAtEpochMillis = 1_766_400_011_000L,
                    ),
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:303",
                        alertLevel = "PRIORITY",
                        isMuted = false,
                        soundUri = "content://sounds/group",
                        vibrationEnabled = true,
                        bypassDnd = true,
                        customChannelId = "ch_group",
                        updatedAtEpochMillis = 1_766_400_012_000L,
                    ),
                ),
            )

            // Verify export maps MMS-only and group MMS threads with canonical participant keys
            val exportedTriage =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = sourceGateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_766_400_020_000L,
                ).use { ds ->
                    ds.smsMessages().toList()
                    ds.mmsMessages().toList()
                    ds.threadTriageStates().toList()
                }.associateBy { it.threadKey }

            assertEquals("+15551112222", exportedTriage.getValue("thread:101").normalizedAddressKey)
            assertEquals("+15553334444", exportedTriage.getValue("thread:202").normalizedAddressKey)
            assertEquals("+15551112222,+15552223333", exportedTriage.getValue("thread:303").normalizedAddressKey)

            val safDir = tempFolder.newFolder("issue4_mms_threads")
            val archiveFile = runBackupToSaf(safDir, sourceGateway)

            // Target device has completely different thread IDs:
            // - Alice 1:1 SMS -> thread 901
            // - Carol MMS-only 1:1 -> thread 902
            // - Alice + Bob group MMS -> thread 903
            // - Bob 1:1 SMS -> thread 904 (must NOT receive group MMS preferences!)
            smsProvider.rows.clear()
            smsProvider.nextId = 900L
            smsProvider.insertRow(
                address = "+15551112222",
                body = "Hi Alice 1:1",
                date = 1_766_400_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 901L,
            )
            smsProvider.insertRow(
                address = "+15552223333",
                body = "Hi Bob 1:1",
                date = 1_766_400_005_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 904L,
            )
            mmsProvider.clear()
            mmsProvider.seedMmsThread(
                mmsId = 50L,
                threadId = 902L,
                addresses = listOf("+15553334444", "insert-address-token"),
            )
            mmsProvider.seedMmsThread(
                mmsId = 51L,
                threadId = 903L,
                addresses = listOf("+15552223333", "+15551112222", "insert-address-token"),
            )
            database.clearAllTables()

            val targetGateway = FakeTelephonyProviderGateway()
            val outcome = restoreFromSafArchive(archiveFile, safDir, targetGateway)
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)

            val restoredTriage = database.threadTriageStateDao().getAll().associateBy { it.threadKey }
            val restoredPrefs =
                database
                    .conversationNotificationPreferenceDao()
                    .observeAll(limit = 100)
                    .first()
                    .associateBy { it.threadKey }

            // 1:1 Alice thread 901 keeps its own unpinned/unarchived state (no collision with group thread 903)
            assertFalse(restoredTriage.getValue("thread:901").isPinned)
            assertFalse(restoredTriage.getValue("thread:901").isArchived)
            assertNull("Bob 1:1 thread 904 must not inherit group MMS preferences", restoredTriage["thread:904"])
            assertNull("Bob 1:1 thread 904 must not inherit group alert prefs", restoredPrefs["thread:904"])

            // MMS-only 1:1 Carol thread 902 preserved pinned + muted + custom alert
            val carolTriage = restoredTriage["thread:902"]
            assertNotNull("Expected MMS-only 1:1 thread 902 triage restored", carolTriage)
            assertTrue(carolTriage!!.isPinned)
            assertTrue(carolTriage.isMuted)
            val carolPref = restoredPrefs["thread:902"]
            assertNotNull("Expected MMS-only 1:1 thread 902 notification pref restored", carolPref)
            assertEquals("SILENT", carolPref!!.alertLevel)
            assertEquals("content://sounds/carol", carolPref.soundUri)

            // Group MMS thread 903 preserved pinned + archived + muted + custom alert
            val groupTriage = restoredTriage["thread:903"]
            assertNotNull("Expected group MMS thread 903 triage restored", groupTriage)
            assertTrue(groupTriage!!.isPinned)
            assertTrue(groupTriage.isArchived)
            assertTrue(groupTriage.isMuted)
            val groupPref = restoredPrefs["thread:903"]
            assertNotNull("Expected group MMS thread 903 notification pref restored", groupPref)
            assertEquals("PRIORITY", groupPref!!.alertLevel)
            assertEquals("content://sounds/group", groupPref.soundUri)
            assertTrue(groupPref.bypassDnd)
        }

    @Test
    fun groupMmsContentResolverUpgradeAndMixedAlphanumericEmailLookup_roundTripsPreferences() =
        runBlocking {
            // Source device ContentResolver has two MMS PDUs in the same thread 404:
            // 1) An earlier single-address PDU (e.g., undownloaded M-Notification.ind) with only AX-BANK
            // 2) A later multi-participant group PDU with AX-BANK + Alice@Example.com
            mmsProvider.clear()
            mmsProvider.seedMmsThread(
                mmsId = 10L,
                threadId = 404L,
                addresses = listOf("AX-BANK", "insert-address-token"),
            )
            mmsProvider.seedMmsThread(
                mmsId = 11L,
                threadId = 404L,
                addresses = listOf("AX-BANK", "Alice@Example.com", "insert-address-token"),
            )
            database.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:404",
                        isPinned = true,
                        pinnedAtMillis = 1_766_410_000_000L,
                        isStarred = false,
                        isArchived = false,
                        isMuted = true,
                        updatedAtMillis = 1_766_410_000_000L,
                    ),
                ),
            )

            // Verify ContentResolver fallback upgrades thread 404 from single-address AX-BANK to mixed group key
            val exportedTriage =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_766_410_010_000L,
                ).use { ds ->
                    ds.threadTriageStates().toList()
                }.associateBy { it.threadKey }

            assertEquals(
                "AX-BANK,alice@example.com",
                exportedTriage.getValue("thread:404").normalizedAddressKey,
            )

            val safDir = tempFolder.newFolder("issue4_mixed_group_mms")
            val archiveFile = runBackupToSaf(safDir, providerGateway = null)

            // Target device has the mixed alphanumeric + email group MMS thread under a new thread ID 808
            mmsProvider.clear()
            mmsProvider.seedMmsThread(
                mmsId = 99L,
                threadId = 808L,
                addresses = listOf("Alice@Example.com", "AX-BANK", "insert-address-token"),
            )
            database.clearAllTables()

            val outcome = restoreFromSafArchive(archiveFile, safDir, providerGateway = null)
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)

            val restoredTriage = database.threadTriageStateDao().getAll().associateBy { it.threadKey }
            val mixedGroupTriage = restoredTriage["thread:808"]
            assertNotNull(
                "Expected mixed alphanumeric+email group MMS thread 808 triage to resolve without lowercasing AX-BANK",
                mixedGroupTriage,
            )
            assertTrue(mixedGroupTriage!!.isPinned)
            assertTrue(mixedGroupTriage.isMuted)
        }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private suspend fun runBackupToSaf(
        safDir: File,
        providerGateway: FakeTelephonyProviderGateway?,
        contentSelection: BackupContentSelection = BackupContentSelection(),
    ): String {
        val logger = PrivacySafeLogger()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3A${safDir.name}"
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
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
                payloadProvider =
                    DeviceBackupPayloadProvider(
                        context = application,
                        databaseProvider = Provider { database },
                        dispatcherProvider = dispatcherProvider,
                        providerGateway = providerGateway,
                    ),
            )
        configRepo.updatePassphraseChars("fixes-test-passphrase".toCharArray())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = safDir.name,
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updateContentSelection(contentSelection)

        val safStorage =
            SafBackupStorage(
                gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) },
                logger = logger,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                dispatcherProvider = dispatcherProvider,
                argon2Config = fastArgon2,
            )
        orchestrator.runBackupNow(nowEpochMs = 1_766_500_000_000L)
        return safStorage.listBackups(treeUri).first().uriString
    }

    private suspend fun restoreFromSafArchive(
        archiveUri: String,
        safDir: File,
        providerGateway: FakeTelephonyProviderGateway?,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
        restoreSelection: RestoreContentSelection = RestoreContentSelection(),
    ): RestoreOutcome {
        val logger = PrivacySafeLogger()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3A${safDir.name}"
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        val safStorage =
            SafBackupStorage(
                gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) },
                logger = logger,
            )
        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
                providerGateway = providerGateway,
            )
        val manager =
            BackupRestoreManager(
                store = restoreStore,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return manager.restoreFromArchiveStream(
            openArchiveStream = { safStorage.openBackupStream(treeUri, archiveUri) },
            credential = CoreBackupUnlockCredential.Passphrase("fixes-test-passphrase".toCharArray()),
            conflictPolicy = conflictPolicy,
            blobSource = SafSidecarBlobSource(safStorage, treeUri),
            contentSelection = restoreSelection,
        )
    }

    private fun sampleAudit(
        messageId: String,
        category: String,
        customFolderName: String?,
        labelsCsv: String,
        evaluatedAtEpochMs: Long,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = category,
            customFolderName = customFolderName,
            labelsCsv = labelsCsv,
            transactionScore = 0.9,
            promotionScore = 0.05,
            confidence = 0.95,
            traiSuffix = "S",
            traiPriorWeight = 0.2,
            winningRuleId = "rule_test",
            rulePackVersion = "1.0",
            normalizedTemplateHash = "tpl-hash",
            phishingFlagged = false,
            passbookEligible = false,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = evaluatedAtEpochMs,
        )
}

internal class ExplicitMmsTelephonyGateway : FakeTelephonyProviderGateway() {
    private val explicitMms = mutableListOf<ProviderMmsRecord>()

    fun seedExplicitMms(
        threadId: Long,
        addresses: List<String>,
        text: String,
        dateSeconds: Long,
    ) {
        val pduId = explicitMms.size.toLong() + 100L
        explicitMms.add(
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = pduId,
                        originalThreadId = threadId,
                        msgBox = 1,
                        dateSeconds = dateSeconds,
                        dateSentSeconds = dateSeconds,
                        read = true,
                        seen = true,
                        messageIdHeader = "<mms-$pduId@test>",
                        subject = null,
                        subId = 1,
                    ),
                addresses =
                    addresses.mapIndexed { idx, addr ->
                        MmsAddressEntry(
                            seqOrder = idx,
                            address = addr,
                            addrType = if (idx == 0) 137 else 151,
                            charset = 106,
                        )
                    },
                parts =
                    listOf(
                        ProviderMmsPartDescriptor(
                            partId = pduId * 10 + 1,
                            seqOrder = 0,
                            seq = 0,
                            contentType = "text/plain",
                            textContent = text,
                        ),
                    ),
            ),
        )
    }

    override fun listAllMmsRecords(): List<ProviderMmsRecord> = super.listAllMmsRecords() + explicitMms

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(listAllMmsRecords())
}

internal class ThreadAwareFakeSmsContentProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val address: String,
        val body: String,
        val date: Long,
        val type: Int,
        val threadId: Long,
    )

    var nextId: Long = 1L
    val rows = mutableListOf<Row>()

    fun insertRow(
        address: String,
        body: String,
        date: Long,
        type: Int,
        threadId: Long = 1L,
    ) {
        val id = ++nextId
        rows.add(Row(id = id, address = address, body = body, date = date, type = type, threadId = threadId))
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.LOCKED,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        for (r in rows) {
            cursor.addRow(arrayOf<Any?>(r.id, r.threadId, r.address, r.body, r.date, r.date, r.type, 1, 1, 0, 1))
        }
        return cursor
    }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val id = ++nextId
        rows.add(
            Row(
                id = id,
                address = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                date = values?.getAsLong(Telephony.Sms.DATE) ?: 0L,
                type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = values?.getAsLong(Telephony.Sms.THREAD_ID) ?: id,
            ),
        )
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
}

internal class FixesFakeMmsThreadContentProvider : ContentProvider() {
    private data class SeededMms(
        val mmsId: Long,
        val threadId: Long,
        val addresses: List<String>,
    )

    private val items = mutableListOf<SeededMms>()

    fun clear() {
        items.clear()
    }

    fun seedMmsThread(
        mmsId: Long,
        threadId: Long,
        addresses: List<String>,
    ) {
        items.add(SeededMms(mmsId = mmsId, threadId = threadId, addresses = addresses))
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val segments = uri.pathSegments
        if (segments.size == 2 && segments[1] == "addr") {
            val mmsId = segments[0].toLongOrNull()
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS))
            val match = items.firstOrNull { it.mmsId == mmsId }
            match?.addresses?.forEach { addr ->
                cursor.addRow(arrayOf<Any?>(addr))
            }
            return cursor
        }
        val cursor = MatrixCursor(arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID))
        for (item in items) {
            cursor.addRow(arrayOf<Any?>(item.mmsId, item.threadId))
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
