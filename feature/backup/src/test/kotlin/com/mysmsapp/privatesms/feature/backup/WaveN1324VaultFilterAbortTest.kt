package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1324VaultFilterAbortTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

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
        if (database.isOpen) database.close()
    }

    @Test
    fun corruptedVaultJson_abortsSmsMmsAndPinnedFlowsWithIoException() =
        runBlocking {
            val now = 1_771_500_000_000L
            seedCorruptedVaultAndPin(database, now)
            val dataSource = buildDataSource(application, database, now)

            assertNotNull(captureIoException { dataSource.smsMessages().toList() })
            assertNotNull(captureIoException { dataSource.mmsMessages().toList() })
            assertNotNull(captureIoException { dataSource.pinnedMessages().toList() })
        }

    @Test
    fun closedDatabase_abortsSmsMmsAndPinnedFlowsWithIoException() =
        runBlocking {
            val now = 1_771_500_100_000L
            seedCorruptedVaultAndPin(database, now, validJson = true)
            database.close()
            val dataSource = buildDataSource(application, database, now)

            assertNotNull(captureIoException { dataSource.smsMessages().toList() })
            assertNotNull(captureIoException { dataSource.mmsMessages().toList() })
            assertNotNull(captureIoException { dataSource.pinnedMessages().toList() })
        }

    @Test
    fun changeWatermark_returnsNullWhenVaultFilterThrowsIoException() =
        runBlocking {
            val now = 1_771_500_200_000L
            seedCorruptedVaultAndPin(database, now)
            val configRepo = createConfigRepo(application, "wave_n1324_watermark_test", database)

            val rawSource = buildDataSource(application, database, now)
            val streamingOnlySource =
                object : StreamingBackupDataSource by rawSource {
                    override suspend fun computeLightweightChangeWatermark(contentSelection: BackupContentSelection): String? = null
                }
            val watermark =
                configRepo.computeChangeWatermark(
                    nowEpochMs = now,
                    contentSelection = BackupContentSelection(),
                    dataSource = streamingOnlySource,
                )
            assertNull("Change watermark must fail closed (null) when Vault filter throws IOException", watermark)
        }

    @Test
    fun orchestratorAndWorker_abortWithoutOverwritingArchiveAndRetryOnVaultFilterError() =
        runBlocking {
            val now = 1_771_500_300_000L
            seedCorruptedVaultAndPin(database, now)
            val safRoot = tempFolder.newFolder("saf_n1324_abort")
            val existingArchive = File(safRoot, "existing_backup.psmsbak").apply { writeText("keep-me") }
            val safGateway = DirectoryBackedSafTreeGateway(safRoot)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AN1324"
            safGateway.grantPersistablePermission(treeUri)
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(safGateway, logger)

            val configRepo = createConfigRepo(application, "wave_n1324_orch_test", database)
            configRepo.updatePassphraseChars("test-passphrase-123".toCharArray())
            configRepo.updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "N1324",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )
            configRepo.updateScheduleConfig(
                BackupScheduleConfig(
                    frequency = ScheduleFrequency.DAILY,
                ),
            )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = logger,
                    argon2Config = fastArgon2,
                    dispatcherProvider = immediateDispatchers,
                )

            val error =
                captureIoException {
                    orchestrator.runBackupNow(
                        nowEpochMs = now,
                        trigger = BackupRunTrigger.MANUAL,
                    )
                }
            assertNotNull("BackupOrchestrator.runBackupNow must throw IOException on Vault filter failure", error)
            assertTrue("Existing valid archive must remain untouched", existingArchive.exists())
            assertEquals("keep-me", existingArchive.readText())
            assertEquals(1, safRoot.listFiles()?.count { it.name.endsWith(".psmsbak") })

            val worker =
                TestListenableWorkerBuilder<ScheduledBackupWorker>(application)
                    .setWorkerFactory(BackupWorkerFactory(orchestrator = orchestrator, clockEpochMs = { now }))
                    .build()
            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.retry(), result)
        }
}

private fun createConfigRepo(
    application: Application,
    prefsName: String,
    database: PrivateSmsDatabase,
): SharedPrefsBackupConfigRepository {
    val prefs = application.getSharedPreferences(prefsName, Application.MODE_PRIVATE)
    prefs.edit().clear().commit()
    val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val credDir = File(application.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
    val credStore = KeystoreBackupCredentialStore(noBackupDir = credDir, wrappingKeyProvider = { aesKey })
    return SharedPrefsBackupConfigRepository(
        context = application,
        prefs = prefs,
        credentialStore = credStore,
        payloadProvider = BackupPayloadProvider { BackupPayload(createdAtEpochMs = it, messages = emptyList()) },
        streamingSourceProvider = StreamingBackupSourceProvider { buildDataSource(application, database, it) },
        registerErasureHook = false,
    )
}

private suspend fun seedCorruptedVaultAndPin(
    database: PrivateSmsDatabase,
    now: Long,
    validJson: Boolean = false,
) {
    database.appMetadataDao().upsert(
        AppMetadataEntity(
            metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
            metadataValue = if (validJson) """{"version":1,"contacts":[]}""" else "{corrupted-vault-json",
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        ),
    )
    database.pinnedMessageDao().pinMessage(
        PinnedMessageEntity(
            threadId = 401L,
            messageId = "sms:901",
            previewText = "Pinned preview",
            messageTimestampEpochMillis = now - 2_000L,
            pinnedAtEpochMillis = now - 1_000L,
        ),
    )
}

private fun buildDataSource(
    application: Application,
    database: PrivateSmsDatabase,
    now: Long,
): StreamingDeviceBackupDataSource =
    StreamingDeviceBackupDataSource(
        context = application,
        database = database,
        providerGateway = FakeTelephonyProviderGateway(),
        attachmentCrypto = null,
        createdAtEpochMs = now,
    )

private suspend fun captureIoException(block: suspend () -> Unit): IOException? =
    try {
        block()
        null
    } catch (e: IOException) {
        e
    }
