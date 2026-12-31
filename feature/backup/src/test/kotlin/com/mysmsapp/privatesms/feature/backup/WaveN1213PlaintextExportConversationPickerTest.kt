package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1213PlaintextExportConversationPickerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exporter_filtersIncludedThreadIdsAcrossAllSixFormatsWithOtpRedaction() =
        runTest {
            val exporter = PlaintextMessageExporter()
            val dataSource = buildRichMultiThreadDataSource()
            val selected = setOf(THREAD_ALICE, THREAD_VAULT)

            for (format in PlaintextExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val expectedCount = if (format == PlaintextExportFormat.XML) 4 else 2
                val counted =
                    exporter.countMatchingMessages(
                        dataSource = dataSource,
                        format = format,
                        includeVaultAndTrash = true,
                        includedThreadIds = selected,
                    )
                assertEquals("count mismatch for $format", expectedCount, counted)

                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        includeVaultAndTrash = true,
                        includedThreadIds = selected,
                    )
                assertEquals("export count mismatch for $format", expectedCount, result.exportedCount)
                assertFalse(result.abortedNoMatches)
                assertExportedFormatOutput(format, out.toString(Charsets.UTF_8.name()))
            }
        }

    @Test
    fun exporter_usesLightweightCountForIncludedThreadIdsAndFallsBackForSenderThreadKey() =
        runTest {
            val lightweightCalls = AtomicInteger(0)
            val dataSource = buildRichMultiThreadDataSource(onLightweightCount = { lightweightCalls.incrementAndGet() })
            val exporter = PlaintextMessageExporter()

            val allCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    includedThreadIds = emptySet(),
                )
            assertEquals(99, allCount)
            assertEquals(1, lightweightCalls.get())

            val filteredCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    includedThreadIds = setOf(THREAD_ALICE),
                )
            assertEquals(99, filteredCount)
            assertEquals(2, lightweightCalls.get())

            val senderKeyFilteredCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    threadKey = "+14155550101",
                )
            assertEquals(1, senderKeyFilteredCount)
            assertEquals(2, lightweightCalls.get())
        }

    @Test
    fun preEstimator_listConversations_omitsVaultAndTrashWhenIncludeVaultAndTrashIsFalse() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                seedTelephonyAndVaultDb(db)
                val vaultAuth =
                    VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000).apply {
                        configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
                        lockVaultSession()
                        assertTrue(unlockVaultWithPin("123456".toCharArray()))
                    }
                val estimator =
                    DeviceBackupPreEstimator(
                        context = context,
                        databaseProvider = Provider { db },
                        dispatcherProvider = fixedDispatchers(StandardTestDispatcher(testScheduler)),
                        requireReadSmsPermissionCheck = false,
                        vaultAuthSessionManager = vaultAuth,
                    )

                val withoutVault = estimator.listConversations(includeVaultAndTrash = false).map { it.threadId }.toSet()
                assertEquals(setOf(THREAD_ALICE), withoutVault)

                val withVaultUnlocked = estimator.listConversations(includeVaultAndTrash = true).map { it.threadId }.toSet()
                assertEquals(setOf(THREAD_ALICE, THREAD_VAULT, THREAD_TRASH), withVaultUnlocked)

                vaultAuth.lockVaultSession()
                val withVaultLocked = estimator.listConversations(includeVaultAndTrash = true).map { it.threadId }.toSet()
                assertEquals(setOf(THREAD_ALICE, THREAD_TRASH), withVaultLocked)
            } finally {
                db.close()
            }
        }

    @Test
    fun viewModel_zeroMatchSelectedConversationBlocksPickerAndShowsConversationNotice() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val store = ViewModelStore()
            try {
                val harness = createViewModelHarness(dispatcher, store, vaultLocked = false)
                harness.viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                harness.viewModel.onOpenPlaintextConversationPicker(includeVaultAndTrash = false)
                advanceUntilIdle()
                harness.viewModel.onApplyPlaintextSelectedConversations(setOf(THREAD_EMPTY))

                var pickerLaunched = false
                harness.viewModel.onConfirmPlaintextExportWithPrecheck(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = ExportDateRangeFilter.allMessages(),
                    includedThreadIds = setOf(THREAD_EMPTY),
                    onReadyToLaunchPicker = { pickerLaunched = true },
                )
                advanceUntilIdle()

                assertFalse(pickerLaunched)
                assertEquals(0, harness.viewModel.uiState.value.plaintextExportPreviewCount)
                assertTrue(
                    harness.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("selected conversations"),
                )
            } finally {
                tearDownBackupViewModelTest(viewModelStore = store)
            }
        }

    @Test
    fun viewModel_vaultLockPrunesVaultOnlySelectionsAndRecalculatesMatchCountFailClosed() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val store = ViewModelStore()
            try {
                val harness = createViewModelHarness(dispatcher, store, vaultLocked = false)
                harness.viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                harness.viewModel.onOpenPlaintextConversationPicker(includeVaultAndTrash = true)
                advanceUntilIdle()
                assertEquals(
                    setOf(THREAD_ALICE, THREAD_BOB, THREAD_VAULT),
                    harness.viewModel.uiState.value.plaintextAvailableConversations
                        .map { it.threadId }
                        .toSet(),
                )

                harness.viewModel.onApplyPlaintextSelectedConversations(setOf(THREAD_ALICE, THREAD_VAULT))
                harness.viewModel.onUpdatePlaintextExportPreview(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = true,
                    dateRange = ExportDateRangeFilter.allMessages(),
                    includedThreadIds = setOf(THREAD_ALICE, THREAD_VAULT),
                )
                advanceUntilIdle()
                assertEquals(2, harness.viewModel.uiState.value.plaintextExportPreviewCount)

                harness.vaultAuth.lockVaultSession()
                harness.viewModel.onVaultAccessStateChanged()
                advanceUntilIdle()

                assertEquals(setOf(THREAD_ALICE), harness.viewModel.uiState.value.plaintextExportIncludedThreadIds)
                assertEquals(1, harness.viewModel.uiState.value.plaintextExportPreviewCount)
            } finally {
                tearDownBackupViewModelTest(viewModelStore = store)
            }
        }

    @Test
    fun viewModel_plaintextSelectionIsIsolatedFromEncryptedBackupAndResetsOnDialogClose() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val store = ViewModelStore()
            try {
                val harness = createViewModelHarness(dispatcher, store, vaultLocked = false)
                advanceUntilIdle()
                harness.viewModel.onApplySelectedConversations(setOf(THREAD_BOB))
                advanceUntilIdle()
                assertEquals(setOf(THREAD_BOB), harness.viewModel.uiState.value.contentSelection.includedThreadIds)

                harness.viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                harness.viewModel.onOpenPlaintextConversationPicker(includeVaultAndTrash = false)
                advanceUntilIdle()
                harness.viewModel.onApplyPlaintextSelectedConversations(setOf(THREAD_ALICE))
                advanceUntilIdle()

                assertEquals(setOf(THREAD_ALICE), harness.viewModel.uiState.value.plaintextExportIncludedThreadIds)
                assertEquals(setOf(THREAD_BOB), harness.viewModel.uiState.value.contentSelection.includedThreadIds)

                harness.viewModel.onCancelPlaintextExportAuth()
                assertTrue(
                    harness.viewModel.uiState.value.plaintextExportIncludedThreadIds
                        .isEmpty(),
                )
                assertEquals(setOf(THREAD_BOB), harness.viewModel.uiState.value.contentSelection.includedThreadIds)
            } finally {
                tearDownBackupViewModelTest(viewModelStore = store)
            }
        }

    private fun assertExportedFormatOutput(
        format: PlaintextExportFormat,
        rendered: String,
    ) {
        assertTrue("$format should include Alice msg", rendered.contains("Alice hello"))
        assertTrue("$format should include Vault msg", rendered.contains("Vault secret"))
        assertFalse("$format should exclude Bob msg", rendered.contains("Bob excluded"))
        assertFalse("$format should redact Alice OTP", rendered.contains("482910"))
        assertFalse("$format should redact Vault OTP", rendered.contains("739104"))
        if (format == PlaintextExportFormat.XML) {
            assertTrue("XML should include Alice MMS", rendered.contains("Alice MMS body"))
            assertTrue("XML should include Vault MMS", rendered.contains("Vault MMS body"))
            assertFalse("XML should exclude Bob MMS", rendered.contains("Bob MMS excluded"))
        }
    }

    private fun createViewModelHarness(
        dispatcher: CoroutineDispatcher,
        store: ViewModelStore,
        vaultLocked: Boolean,
    ): ViewModelHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vaultAuth =
            VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000).apply {
                configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
                lockVaultSession()
                if (!vaultLocked) {
                    assertTrue(unlockVaultWithPin("123456".toCharArray()))
                }
            }
        val fakeEstimator = buildFakeEstimator(vaultAuth)
        val dataSource = buildRichMultiThreadDataSource()
        val prefs = context.getSharedPreferences("n1213_vm_${System.nanoTime()}", Context.MODE_PRIVATE)
        val baseRepo = SharedPrefsBackupConfigRepository(context = context, prefs = prefs, registerErasureHook = false)
        val configRepo =
            object : BackupConfigRepository by baseRepo {
                override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
            }
        val safStorage =
            SafBackupStorage(
                gateway = DirectoryBackedSafTreeGateway(tempFolder.newFolder("n1213_saf_${System.nanoTime()}")),
                logger = PrivacySafeLogger(),
            )
        val dispatchers = fixedDispatchers(dispatcher)
        val vm =
            registerBackupViewModelInStore(
                store,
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
                            store = InMemorySmsRestoreStore(),
                            logger = PrivacySafeLogger(),
                            dispatcherProvider = dispatchers,
                        ),
                    dispatcherProvider = dispatchers,
                    vaultAuthSessionManager = vaultAuth,
                    preEstimator = fakeEstimator,
                    options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher, estimateDebounceMs = 0L),
                ),
            )
        return ViewModelHarness(vm, vaultAuth)
    }

    private fun buildFakeEstimator(vaultAuth: VaultAuthSessionManager): BackupPreEstimator =
        object : BackupPreEstimator {
            override suspend fun estimateBackup(
                selection: BackupContentSelection,
                nowEpochMs: Long,
            ): BackupPreEstimate = BackupPreEstimate(smsCount = 2)

            override suspend fun listConversations(includeVaultAndTrash: Boolean): List<BackupConversationSummary> {
                val base =
                    listOf(
                        BackupConversationSummary(THREAD_ALICE, "Alice", "+14155550101", 1, BASE_TS),
                        BackupConversationSummary(THREAD_BOB, "Bob", "+14155550202", 1, BASE_TS - 1_000L),
                    )
                return if (includeVaultAndTrash && vaultAuth.isUnlocked.value) {
                    base + BackupConversationSummary(THREAD_VAULT, "Vault Contact", "+14155550999", 1, BASE_TS)
                } else {
                    base
                }
            }
        }

    private fun buildRichMultiThreadDataSource(onLightweightCount: (() -> Unit)? = null): StreamingBackupDataSource =
        MultiThreadTestBackupDataSource(
            buildSampleSmsRecords(),
            mapOf(1L to THREAD_ALICE, 2L to THREAD_BOB),
            buildSampleMmsRecords(),
            buildSampleVaultSmsRecords(),
            buildSampleVaultMmsRecords(),
            onLightweightCount,
        )

    private fun buildSampleSmsRecords(): List<SmsMessageRecord> =
        listOf(
            SmsMessageRecord(
                providerMessageId = 1L,
                address = "+14155550101",
                timestampEpochMs = BASE_TS,
                body = "Alice hello OTP is 482910",
                isIncoming = true,
                category = "Personal",
            ),
            SmsMessageRecord(
                providerMessageId = 2L,
                address = "+14155550202",
                timestampEpochMs = BASE_TS + 1_000L,
                body = "Bob excluded OTP is 111222",
                isIncoming = true,
                category = "Personal",
            ),
        )

    private fun buildSampleMmsRecords(): List<MmsMessageBackupSource> =
        listOf(
            MmsMessageBackupSource(
                timestampEpochMs = BASE_TS + 2_000L,
                messageBox = 1,
                providerMessageId = 101L,
                threadId = THREAD_ALICE,
                addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550101")),
                parts = listOf(MmsPartBackupSource(contentType = "text/plain", inlineText = "Alice MMS body OTP is 333444")),
            ),
            MmsMessageBackupSource(
                timestampEpochMs = BASE_TS + 3_000L,
                messageBox = 1,
                providerMessageId = 102L,
                threadId = THREAD_BOB,
                addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550202")),
                parts = listOf(MmsPartBackupSource(contentType = "text/plain", inlineText = "Bob MMS excluded")),
            ),
        )

    private fun buildSampleVaultSmsRecords(): List<VaultTrashSmsRecord> =
        listOf(
            VaultTrashSmsRecord(
                originalMessageMetaId = 201L,
                threadId = THREAD_VAULT,
                originalThreadId = THREAD_VAULT,
                address = "+14155550999",
                body = "Vault secret OTP is 739104",
                timestampMillis = BASE_TS + 4_000L,
                storageState = MessageStorageState.VAULT_OWNED.name,
                createdAtMillis = BASE_TS + 4_000L,
                updatedAtMillis = BASE_TS + 4_000L,
                smsType = 1,
            ),
        )

    private fun buildSampleVaultMmsRecords(): List<VaultTrashMmsBackupSource> =
        listOf(
            VaultTrashMmsBackupSource(
                originalMessageMetaId = 301L,
                threadId = THREAD_VAULT,
                address = "+14155550999",
                timestampMillis = BASE_TS + 5_000L,
                storageState = MessageStorageState.VAULT_OWNED.name,
                createdAtMillis = BASE_TS + 5_000L,
                updatedAtMillis = BASE_TS + 5_000L,
                pdu = ArchivedMmsPduRecord(dateSeconds = (BASE_TS + 5_000L) / 1_000L, originalThreadId = THREAD_VAULT),
                addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+14155550999", addrType = 137)),
                parts = listOf(VaultTrashMmsPartBackupSource(seqOrder = 0, contentType = "text/plain", textContent = "Vault MMS body")),
            ),
        )

    private suspend fun seedTelephonyAndVaultDb(db: PrivateSmsDatabase) {
        val smsProvider = SingleThreadSmsTestProvider(THREAD_ALICE, "+14155550101", BASE_TS)
        val mmsProvider = EmptyMmsTestProvider()
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = THREAD_VAULT,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                address = "+14155550999",
                timestampMillis = BASE_TS,
                isRead = true,
                displayTitle = "Vault Contact",
                previewSummary = "Vault",
                createdAtMillis = BASE_TS,
                updatedAtMillis = BASE_TS,
            ),
        )
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = THREAD_TRASH,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.TRASH_OWNED,
                address = "+14155550888",
                timestampMillis = BASE_TS,
                isRead = true,
                displayTitle = "Trashed Contact",
                previewSummary = "Trash",
                createdAtMillis = BASE_TS,
                updatedAtMillis = BASE_TS,
            ),
        )
    }

    private fun fixedDispatchers(dispatcher: CoroutineDispatcher): DispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = dispatcher
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
        }

    private data class ViewModelHarness(
        val viewModel: BackupSettingsViewModel,
        val vaultAuth: VaultAuthSessionManager,
    )

    companion object {
        private const val THREAD_ALICE = 10L
        private const val THREAD_BOB = 20L
        private const val THREAD_VAULT = 30L
        private const val THREAD_TRASH = 40L
        private const val THREAD_EMPTY = 999L
        private const val BASE_TS = 1_760_000_000_000L
    }
}

private class MultiThreadTestBackupDataSource(
    private val sms: List<SmsMessageRecord>,
    private val threadMap: Map<Long, Long>,
    private val mms: List<MmsMessageBackupSource>,
    private val vaultSms: List<VaultTrashSmsRecord>,
    private val vaultMms: List<VaultTrashMmsBackupSource>,
    private val onLightweightCount: (() -> Unit)?,
) : StreamingBackupDataSource {
    override val createdAtEpochMs: Long = 1_760_000_000_000L

    override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()

    override fun smsThreadId(providerMessageId: Long): Long? = threadMap[providerMessageId]

    override fun mmsMessages(): Flow<MmsMessageBackupSource> = mms.asFlow()

    override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = vaultSms.asFlow()

    override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = vaultMms.asFlow()

    override suspend fun countPlaintextExportMessages(
        includeMms: Boolean,
        includeVaultAndTrash: Boolean,
        dateRangeFilter: ExportDateRangeFilter?,
        isRealVaultExportAuthorized: () -> Boolean,
        threadId: Long?,
        includedThreadIds: Set<Long>,
    ): Int? {
        onLightweightCount?.invoke()
        return if (onLightweightCount != null) 99 else null
    }
}

private class SingleThreadSmsTestProvider(
    private val threadId: Long,
    private val address: String,
    private val timestamp: Long,
) : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        MatrixCursor(arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.DATE_SENT))
            .apply { addRow(arrayOf<Any>(threadId, address, timestamp, timestamp)) }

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

private class EmptyMmsTestProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(arrayOf(Telephony.Mms.THREAD_ID, Telephony.Mms.DATE))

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
