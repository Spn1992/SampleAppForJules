package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupPreEstimatorVaultGatingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `locked Vault omits VAULT_OWNED and vault-origin TRASH_OWNED metadata while preserving inbox and non-vault Trash`() =
        runTest {
            val fixture = createFixture(StandardTestDispatcher(testScheduler))
            try {
                val vaultAuth =
                    VaultAuthSessionManager(
                        pinStore = InMemoryVaultPinStore(),
                        pbkdf2Iterations = 1_000,
                    ).apply {
                        configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
                        lockVaultSession()
                    }
                val estimator = fixture.buildEstimator(vaultAuth)

                val conversations = estimator.listConversations()
                assertEquals(setOf(INBOX_THREAD_ID, NON_VAULT_TRASH_THREAD_ID), conversations.map { it.threadId }.toSet())
                assertFalse(conversations.any { it.threadId == VAULT_THREAD_ID })
                assertFalse(conversations.any { it.threadId == VAULT_TRASH_THREAD_ID })

                val fullEstimate = estimator.estimateBackup(BackupContentSelection(), NOW_MS)
                assertEquals(2, fullEstimate.smsCount)
                assertEquals(1, fullEstimate.mmsCount)
                assertEquals(1, fullEstimate.mmsAttachmentCount)
                assertEquals(NON_VAULT_TRASH_ATTACHMENT_BYTES, fullEstimate.estimatedAttachmentBytes)

                val vaultScopedEstimate =
                    estimator.estimateBackup(
                        BackupContentSelection(includedThreadIds = setOf(VAULT_THREAD_ID, VAULT_TRASH_THREAD_ID)),
                        NOW_MS,
                    )
                assertEquals(0, vaultScopedEstimate.smsCount)
                assertEquals(0, vaultScopedEstimate.mmsCount)
                assertEquals(0, vaultScopedEstimate.mmsAttachmentCount)
                assertEquals(0L, vaultScopedEstimate.estimatedAttachmentBytes)
            } finally {
                fixture.database.close()
            }
        }

    @Test
    fun `PIN storage read error fails closed and omits Vault metadata`() =
        runTest {
            val fixture = createFixture(StandardTestDispatcher(testScheduler))
            try {
                val failingStore =
                    object : VaultPinStore {
                        override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                        override fun read(): VaultPinRecord = throw IOException("simulated keystore read error")

                        override fun write(record: VaultPinRecord) = Unit

                        override fun clear() = Unit
                    }
                val vaultAuth =
                    VaultAuthSessionManager(
                        pinStore = failingStore,
                        pbkdf2Iterations = 1_000,
                    )
                assertTrue(vaultAuth.hasPinStorageReadError.value)
                val estimator = fixture.buildEstimator(vaultAuth)

                val conversations = estimator.listConversations()
                assertEquals(setOf(INBOX_THREAD_ID, NON_VAULT_TRASH_THREAD_ID), conversations.map { it.threadId }.toSet())

                val estimate = estimator.estimateBackup(BackupContentSelection(), NOW_MS)
                assertEquals(2, estimate.smsCount)
                assertEquals(1, estimate.mmsCount)
                assertEquals(NON_VAULT_TRASH_ATTACHMENT_BYTES, estimate.estimatedAttachmentBytes)
            } finally {
                fixture.database.close()
            }
        }

    @Test
    fun `unhydrated Vault auth state fails closed until hydration completes`() =
        runTest {
            val estimatorDispatcher = StandardTestDispatcher(testScheduler)
            val authHydrationDispatcher = StandardTestDispatcher()
            val fixture = createFixture(estimatorDispatcher)
            try {
                val vaultAuth =
                    VaultAuthSessionManager(
                        pinStore = InMemoryVaultPinStore(),
                        pbkdf2Iterations = 1_000,
                        ioDispatcher = authHydrationDispatcher,
                    )
                assertFalse(vaultAuth.isAuthStateHydrated.value)
                val estimator = fixture.buildEstimator(vaultAuth)

                val preHydrationThreads = estimator.listConversations().map { it.threadId }.toSet()
                assertEquals(setOf(INBOX_THREAD_ID, NON_VAULT_TRASH_THREAD_ID), preHydrationThreads)
                assertFalse(vaultAuth.isAuthStateHydrated.value)

                authHydrationDispatcher.scheduler.advanceUntilIdle()
                vaultAuth.awaitHydration()
                assertTrue(vaultAuth.isAuthStateHydrated.value)
                val postHydrationThreads = estimator.listConversations().map { it.threadId }.toSet()
                assertEquals(
                    setOf(INBOX_THREAD_ID, NON_VAULT_TRASH_THREAD_ID, VAULT_THREAD_ID, VAULT_TRASH_THREAD_ID),
                    postHydrationThreads,
                )
            } finally {
                fixture.database.close()
            }
        }

    @Test
    fun `unlocked Vault and unconfigured Vault continue to include VAULT_OWNED and vault-origin TRASH_OWNED metadata`() =
        runTest {
            val fixture = createFixture(StandardTestDispatcher(testScheduler))
            try {
                val unconfiguredAuth =
                    VaultAuthSessionManager(
                        pinStore = InMemoryVaultPinStore(),
                        pbkdf2Iterations = 1_000,
                    )
                val unconfiguredEstimator = fixture.buildEstimator(unconfiguredAuth)
                assertAllVaultMetadataIncluded(unconfiguredEstimator)

                val unlockedAuth =
                    VaultAuthSessionManager(
                        pinStore = InMemoryVaultPinStore(),
                        pbkdf2Iterations = 1_000,
                    ).apply {
                        configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
                        lockVaultSession()
                        assertTrue(unlockVaultWithPin("123456".toCharArray()))
                    }
                val unlockedEstimator = fixture.buildEstimator(unlockedAuth)
                assertAllVaultMetadataIncluded(unlockedEstimator)
            } finally {
                fixture.database.close()
            }
        }

    @Test
    fun `BackupSettingsViewModel refreshes estimate and picker conversations on Vault access transition`() =
        runTest {
            val viewModelStore = ViewModelStore()
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val vaultUnlocked = AtomicBoolean(false)
                val viewModel = registerBackupViewModelInStore(viewModelStore, buildVaultRefreshViewModel(dispatcher, vaultUnlocked))

                advanceUntilIdle()
                assertEquals(
                    2,
                    viewModel.uiState.value.preBackupEstimate
                        ?.smsCount,
                )

                viewModel.onOpenConversationPicker()
                advanceUntilIdle()
                assertEquals(
                    listOf(INBOX_THREAD_ID),
                    viewModel.uiState.value.availableConversations
                        .map { it.threadId },
                )

                vaultUnlocked.set(true)
                viewModel.onVaultAccessStateChanged()
                advanceUntilIdle()
                assertEquals(
                    4,
                    viewModel.uiState.value.preBackupEstimate
                        ?.smsCount,
                )
                assertEquals(
                    listOf(INBOX_THREAD_ID, VAULT_THREAD_ID),
                    viewModel.uiState.value.availableConversations
                        .map { it.threadId },
                )

                viewModel.onDismissConversationPicker()
                vaultUnlocked.set(false)
                viewModel.onVaultAccessStateChanged()
                advanceUntilIdle()
                assertEquals(
                    2,
                    viewModel.uiState.value.preBackupEstimate
                        ?.smsCount,
                )
                assertTrue(
                    viewModel.uiState.value.availableConversations
                        .isEmpty(),
                )
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun buildVaultRefreshViewModel(
        dispatcher: CoroutineDispatcher,
        vaultUnlocked: AtomicBoolean,
    ): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testDispatchers = testDispatcherProvider(dispatcher)
        val dynamicEstimator =
            object : BackupPreEstimator {
                override suspend fun estimateBackup(
                    selection: BackupContentSelection,
                    nowEpochMs: Long,
                ): BackupPreEstimate = BackupPreEstimate(smsCount = if (vaultUnlocked.get()) 4 else 2)

                override suspend fun listConversations(includeVaultAndTrash: Boolean): List<BackupConversationSummary> =
                    if (vaultUnlocked.get()) {
                        listOf(
                            BackupConversationSummary(INBOX_THREAD_ID, "Inbox", "+14155550101", 1, NOW_MS),
                            BackupConversationSummary(VAULT_THREAD_ID, "Secret", "+14155550999", 1, NOW_MS),
                        )
                    } else {
                        listOf(BackupConversationSummary(INBOX_THREAD_ID, "Inbox", "+14155550101", 1, NOW_MS))
                    }
            }
        val prefs = context.getSharedPreferences("test_vault_refresh_vm", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val configRepo = SharedPrefsBackupConfigRepository(context = context, prefs = prefs, registerErasureHook = false)
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder("vm_vault_saf")), PrivacySafeLogger())
        return BackupSettingsViewModel(
            configRepository = configRepo,
            orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = testDispatchers,
                ),
            restoreManager =
                BackupRestoreManager(
                    store = InMemorySmsRestoreStore(),
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = testDispatchers,
                ),
            dispatcherProvider = testDispatchers,
            options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher, estimateDebounceMs = 0L),
            preEstimator = dynamicEstimator,
        )
    }

    private suspend fun assertAllVaultMetadataIncluded(estimator: DeviceBackupPreEstimator) {
        val conversations = estimator.listConversations()
        assertEquals(
            setOf(INBOX_THREAD_ID, NON_VAULT_TRASH_THREAD_ID, VAULT_THREAD_ID, VAULT_TRASH_THREAD_ID),
            conversations.map { it.threadId }.toSet(),
        )
        val estimate = estimator.estimateBackup(BackupContentSelection(), NOW_MS)
        assertEquals(4, estimate.smsCount)
        assertEquals(2, estimate.mmsCount)
        assertEquals(2, estimate.mmsAttachmentCount)
        assertEquals(NON_VAULT_TRASH_ATTACHMENT_BYTES + VAULT_ATTACHMENT_BYTES, estimate.estimatedAttachmentBytes)
    }

    private suspend fun createFixture(dispatcher: CoroutineDispatcher): EstimatorFixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeTelephonyEstimateProvider.smsRows =
            listOf(arrayOf<Any?>(INBOX_THREAD_ID, "+14155550101", NOW_MS - 1_000L, NOW_MS - 1_000L))
        FakeTelephonyEstimateProvider.mmsRows = emptyList()
        FakeTelephonyEstimateProvider.partRowsByMmsId = emptyMap()
        Robolectric.buildContentProvider(FakeTelephonyEstimateProvider::class.java).create("sms")
        Robolectric.buildContentProvider(FakeTelephonyEstimateProvider::class.java).create("mms")

        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val dao = database.vaultTrashDao()
        seedHiddenSms(dao, NON_VAULT_TRASH_THREAD_ID, MessageStorageState.TRASH_OWNED, MessageStorageState.PROVIDER_BACKED, "Trash Contact")
        seedHiddenMms(
            dao = dao,
            threadId = NON_VAULT_TRASH_THREAD_ID,
            storageState = MessageStorageState.TRASH_OWNED,
            byteSize = NON_VAULT_TRASH_ATTACHMENT_BYTES,
        )
        seedHiddenSms(dao, VAULT_THREAD_ID, MessageStorageState.VAULT_OWNED, null, "Vault Contact")
        seedHiddenMms(
            dao = dao,
            threadId = VAULT_THREAD_ID,
            storageState = MessageStorageState.VAULT_OWNED,
            byteSize = VAULT_ATTACHMENT_BYTES,
        )
        seedHiddenSms(dao, VAULT_TRASH_THREAD_ID, MessageStorageState.TRASH_OWNED, MessageStorageState.VAULT_OWNED, "Vault Deleted Contact")

        return EstimatorFixture(context, database, testDispatcherProvider(dispatcher))
    }

    private suspend fun seedHiddenSms(
        dao: VaultTrashDao,
        threadId: Long,
        storageState: MessageStorageState,
        originBeforeTrash: MessageStorageState?,
        displayTitle: String,
    ) {
        dao.insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = storageState,
                originBeforeTrash = originBeforeTrash,
                address = "+1415555$threadId",
                timestampMillis = NOW_MS - 2_000L,
                isRead = true,
                displayTitle = displayTitle,
                previewSummary = displayTitle,
                createdAtMillis = NOW_MS - 2_000L,
                updatedAtMillis = NOW_MS - 2_000L,
            ),
        )
    }

    private suspend fun seedHiddenMms(
        dao: VaultTrashDao,
        threadId: Long,
        storageState: MessageStorageState,
        byteSize: Long,
    ) {
        val mmsId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = storageState,
                    originBeforeTrash = null,
                    address = "+1415555$threadId",
                    timestampMillis = NOW_MS - 1_500L,
                    isRead = true,
                    displayTitle = "Photo $threadId",
                    previewSummary = "Photo $threadId",
                    createdAtMillis = NOW_MS - 1_500L,
                    updatedAtMillis = NOW_MS - 1_500L,
                ),
            )
        dao.upsertArchivedMmsPdu(
            ArchivedMmsPduEntity.fromDomain(
                messageMetaId = mmsId,
                header =
                    MmsPduHeader(
                        originalPduId = mmsId,
                        originalThreadId = threadId,
                        msgBox = 1,
                        dateSeconds = (NOW_MS - 1_500L) / 1000L,
                        dateSentSeconds = (NOW_MS - 1_500L) / 1000L,
                        read = true,
                        seen = true,
                        messageIdHeader = "mms-$mmsId",
                        contentType = "application/vnd.wap.multipart.related",
                    ),
            ),
        )
        dao.insertArchivedMmsParts(listOf(buildEncryptedPart(mmsId, byteSize)))
    }

    private fun buildEncryptedPart(
        mmsId: Long,
        byteSize: Long,
    ): ArchivedMmsPartEntity =
        ArchivedMmsPartEntity(
            messageMetaId = mmsId,
            seqOrder = 0,
            seq = 0,
            contentType = "image/jpeg",
            name = null,
            charset = null,
            contentDisposition = null,
            fileName = null,
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = null,
            originalPartId = null,
            encryptedFileRelativePath = "vault_attachments/part_$mmsId.tink",
            plaintextSha256 = "a".repeat(64),
            ciphertextSha256 = "b".repeat(64),
            plaintextByteSize = byteSize,
            associatedData = "aad",
        )

    private fun testDispatcherProvider(dispatcher: CoroutineDispatcher): DispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = dispatcher
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
        }

    private class EstimatorFixture(
        private val context: Context,
        val database: PrivateSmsDatabase,
        private val dispatchers: DispatcherProvider,
    ) {
        fun buildEstimator(vaultAuth: VaultAuthSessionManager): DeviceBackupPreEstimator =
            DeviceBackupPreEstimator(
                context = context,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatchers,
                storageSpaceProvider = { 500L * 1024L * 1024L },
                requireReadSmsPermissionCheck = false,
                vaultAuthSessionManager = vaultAuth,
            )
    }

    private companion object {
        const val NOW_MS = 1_760_000_000_000L
        const val INBOX_THREAD_ID = 101L
        const val NON_VAULT_TRASH_THREAD_ID = 202L
        const val VAULT_THREAD_ID = 303L
        const val VAULT_TRASH_THREAD_ID = 404L
        const val NON_VAULT_TRASH_ATTACHMENT_BYTES = 1_024L
        const val VAULT_ATTACHMENT_BYTES = 8_192L
    }
}
