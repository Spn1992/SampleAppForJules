package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.KeyGenerator
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAw5BackupKeywordRulesRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        sourceDb = PrivateSmsDatabase.buildInMemoryForTest(application)
        targetDb = PrivateSmsDatabase.buildInMemoryForTest(application)
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
    }

    @Test
    fun `BackupArchiveNdjsonCodec round-trips KeywordSortingRule record with all fields`() {
        val expected =
            KeywordSortingRuleBackupRecord(
                ruleId = "kw-1",
                keyword = "electricity bill",
                targetCategory = SmsCategory.TRANSACTIONS.name,
                customFolderName = "Utilities",
                matchMode = "EXACT_WORD",
                isEnabled = false,
                priority = 42,
                createdAtEpochMs = 1_700_000_000_111L,
                updatedAtEpochMs = 1_700_000_000_222L,
            )

        val bytes = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(bytes)
        writer.writeRecord(NdjsonArchiveRecord.KeywordSortingRule(expected))
        writer.flush()

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(bytes.toByteArray())) { decoded.add(it) }

        assertEquals(1, decoded.size)
        val record = decoded.single() as NdjsonArchiveRecord.KeywordSortingRule
        assertEquals(expected, record.record)
    }

    @Test
    fun `BackupOrchestrator and BackupRestoreManager round-trip keyword sorting rules into Room and InMemory store`() =
        runTest {
            seedSampleKeywordRules(sourceDb)
            val logger = PrivacySafeLogger()
            val (archiveBytes, passphrase) = runEncryptedKeywordRuleBackup(logger)

            val inMemoryStore = InMemorySmsRestoreStore()
            val inMemoryOutcome =
                BackupRestoreManager(
                    store = inMemoryStore,
                    logger = logger,
                    dispatcherProvider = immediateDispatchers,
                ).restoreFromArchiveStream(
                    openArchiveStream = { java.io.ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                ) as RestoreOutcome.Completed
            assertEquals(2, inMemoryOutcome.organizationCounts.keywordSortingRulesRestored)
            assertEquals(2, inMemoryStore.restoredKeywordSortingRules().size)

            val persistentStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = WaveAw5TestSmsRoleController(held = true),
                    logger = logger,
                    dispatcherProvider = immediateDispatchers,
                )
            val persistentOutcome =
                BackupRestoreManager(
                    store = persistentStore,
                    logger = logger,
                    dispatcherProvider = immediateDispatchers,
                ).restoreFromArchiveStream(
                    openArchiveStream = { java.io.ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                ) as RestoreOutcome.Completed
            assertEquals(2, persistentOutcome.organizationCounts.keywordSortingRulesRestored)

            assertRestoredKeywordRules(targetDb.keywordSortingRuleDao().getAllSnapshot())
        }

    private suspend fun seedSampleKeywordRules(db: PrivateSmsDatabase) {
        db.keywordSortingRuleDao().upsertAll(
            listOf(
                KeywordSortingRuleEntity(
                    ruleId = "kw-enabled",
                    keyword = "delivery",
                    targetCategory = SmsCategory.GENERAL.name,
                    customFolderName = "Orders",
                    matchMode = "CONTAINS",
                    isEnabled = true,
                    priority = 20,
                    createdAtEpochMs = 1_700_000_100_000L,
                    updatedAtEpochMs = 1_700_000_200_000L,
                ),
                KeywordSortingRuleEntity(
                    ruleId = "kw-disabled",
                    keyword = "promo code",
                    targetCategory = SmsCategory.PROMOTIONS.name,
                    customFolderName = null,
                    matchMode = "STARTS_WITH",
                    isEnabled = false,
                    priority = 5,
                    createdAtEpochMs = 1_700_000_300_000L,
                    updatedAtEpochMs = 1_700_000_400_000L,
                ),
            ),
        )
    }

    private suspend fun runEncryptedKeywordRuleBackup(logger: PrivacySafeLogger): Pair<ByteArray, CharArray> {
        val safDir = tempFolder.newFolder("saf_keyword_rules_backup")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val safGateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val safStorage = SafBackupStorage(safGateway, logger)

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("no_backup_kw_rules"),
                wrappingKeyProvider = { wrappingKey },
            )
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { sourceDb },
                dispatcherProvider = immediateDispatchers,
            )
        val prefs = application.getSharedPreferences("kw_rules_backup_test_prefs", Context.MODE_PRIVATE)
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                prefs = prefs,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
            )
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = safUri,
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updateContentSelection(BackupContentSelection(includeRules = true))

        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                argon2Config = testArgon2Config,
                dispatcherProvider = immediateDispatchers,
            )
        orchestrator.runBackupNow(1_764_910_000_000L)

        val archives = safStorage.listBackups(safUri)
        assertEquals(1, archives.size)
        return safStorage.openBackupStream(safUri, archives.first().uriString).use { it.readBytes() } to
            configRepo.getPassphraseChars()
    }

    private fun assertRestoredKeywordRules(restoredEntities: List<KeywordSortingRuleEntity>) {
        assertEquals(2, restoredEntities.size)
        val byId = restoredEntities.associateBy { it.ruleId }

        val restoredEnabled = requireNotNull(byId["kw-enabled"])
        assertEquals("delivery", restoredEnabled.keyword)
        assertEquals(SmsCategory.GENERAL.name, restoredEnabled.targetCategory)
        assertEquals("Orders", restoredEnabled.customFolderName)
        assertEquals("CONTAINS", restoredEnabled.matchMode)
        assertTrue(restoredEnabled.isEnabled)
        assertEquals(20, restoredEnabled.priority)
        assertEquals(1_700_000_100_000L, restoredEnabled.createdAtEpochMs)
        assertEquals(1_700_000_200_000L, restoredEnabled.updatedAtEpochMs)

        val restoredDisabled = requireNotNull(byId["kw-disabled"])
        assertEquals("promo code", restoredDisabled.keyword)
        assertEquals(SmsCategory.PROMOTIONS.name, restoredDisabled.targetCategory)
        assertEquals(null, restoredDisabled.customFolderName)
        assertEquals("STARTS_WITH", restoredDisabled.matchMode)
        assertFalse(restoredDisabled.isEnabled)
        assertEquals(5, restoredDisabled.priority)
        assertEquals(1_700_000_300_000L, restoredDisabled.createdAtEpochMs)
        assertEquals(1_700_000_400_000L, restoredDisabled.updatedAtEpochMs)
    }
}

private class WaveAw5TestSmsRoleController(
    private val held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = held

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}
