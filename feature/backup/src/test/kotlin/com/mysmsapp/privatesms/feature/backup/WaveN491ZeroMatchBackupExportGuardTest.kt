package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.export.StreamingPdfDocumentWriter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN491ZeroMatchBackupExportGuardTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()

    @Test
    fun plaintextExportDialog_showsLoadingStateAndDisablesConfirmWhileCounting() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            showPlaintextExportDialog = true,
                            isCountingPlaintextExportMatches = true,
                            plaintextExportPreviewCount = null,
                        ),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                )
            }
        }
        composeRule.waitForIdle()

        val loadingNode =
            composeRule
                .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT_LOADING)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(
            "Counting banner must expose counting text once in merged semantics",
            1,
            loadingNode.config[SemanticsProperties.Text].size,
        )
        assertNull(
            "Counting banner must not duplicate counting text via ContentDescription",
            loadingNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        val loadingDescendants =
            collectDescendants(
                composeRule
                    .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT_LOADING, useUnmergedTree = true)
                    .fetchSemanticsNode(),
            )
        assertTrue(
            "Counting spinner must not create a nested live region",
            loadingDescendants.none { it.config.getOrNull(SemanticsProperties.LiveRegion) != null },
        )
        assertTrue(
            "Counting spinner must not duplicate ContentDescription",
            loadingDescendants.none { it.config.getOrNull(SemanticsProperties.ContentDescription) != null },
        )
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun plaintextExportDialog_showsZeroMatchNoticeAndDisablesConfirm() {
        var confirmCalled = false

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            showPlaintextExportDialog = true,
                            isCountingPlaintextExportMatches = false,
                            plaintextExportPreviewCount = 0,
                        ),
                    canExportRealVault = true,
                    showVaultPlaintextExportOption = true,
                    onConfirmPlaintextExportWithDateRange = { _, _, _ -> confirmCalled = true },
                )
            }
        }
        composeRule.waitForIdle()

        val zeroMatchNode =
            composeRule
                .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_ZERO_MATCH_NOTICE)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(
            "Zero-match banner must merge warning text onto the polite live-region node",
            zeroMatchNode.config[SemanticsProperties.Text].isNotEmpty(),
        )
        assertNull(
            "Zero-match warning icon must remain decorative",
            zeroMatchNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX)
            .assertIsEnabled()
        assertFalse(confirmCalled)
    }

    @Test
    fun plaintextExportDialog_showsLiveMatchCountAndEnablesConfirm() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            showPlaintextExportDialog = true,
                            isCountingPlaintextExportMatches = false,
                            plaintextExportPreviewCount = 7,
                        ),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("7 messages match")
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN)
            .assertIsEnabled()
    }

    @Test
    fun plaintextMessageExporter_abortsWithZeroBytesOnZeroMatchDateRangeAcrossAllFormats() =
        runTest {
            val sms =
                listOf(
                    SmsMessageRecord(
                        providerMessageId = 1L,
                        address = "Alice",
                        body = "Old message",
                        timestampEpochMs = 1_700_000_000_000L,
                        isIncoming = true,
                        simSlot = 1,
                        category = "PERSONAL",
                        smsType = 1,
                    ),
                )
            val dataSource = buildDataSource(sms = sms)
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)

            for (format in PlaintextExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        startEpochMs = 1_760_000_000_000L,
                        endEpochMs = 1_765_000_000_000L,
                    )
                assertEquals("Expected 0 count for $format", 0, result.exportedCount)
                assertTrue("Expected abortedNoMatches=true for $format", result.abortedNoMatches)
                assertEquals("Expected 0 bytes written for $format", 0, out.size())
            }
        }

    @Test
    fun plaintextMessageExporter_countMatchingMessagesRespectsDateRangeVaultAuthAndXmlMms() =
        runTest {
            val vaultSmsReads = AtomicInteger(0)
            val dataSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = 1_766_000_000_000L

                    override fun smsMessages(): Flow<SmsMessageRecord> =
                        listOf(
                            SmsMessageRecord(
                                providerMessageId = 1L,
                                address = "Alice",
                                body = "Old",
                                timestampEpochMs = 1_700_000_000_000L,
                                isIncoming = true,
                                category = "PERSONAL",
                            ),
                            SmsMessageRecord(
                                providerMessageId = 2L,
                                address = "Alice",
                                body = "In range",
                                timestampEpochMs = 1_765_000_000_000L,
                                isIncoming = true,
                                category = "PERSONAL",
                            ),
                        ).asFlow()

                    override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> =
                        flow {
                            vaultSmsReads.incrementAndGet()
                            emit(
                                VaultTrashSmsRecord(
                                    originalMessageMetaId = 10L,
                                    threadId = 2L,
                                    address = "VaultUser",
                                    storageState = "VAULT",
                                    body = "Vault in range",
                                    timestampMillis = 1_765_000_050_000L,
                                    createdAtMillis = 1_765_000_050_000L,
                                    updatedAtMillis = 1_765_000_050_000L,
                                    smsType = 1,
                                ),
                            )
                        }

                    override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> =
                        listOf(
                            VaultTrashMmsBackupSource(
                                originalMessageMetaId = 11L,
                                threadId = 2L,
                                address = "VaultUser",
                                storageState = "VAULT",
                                timestampMillis = 1_765_000_060_000L,
                                createdAtMillis = 1_765_000_060_000L,
                                updatedAtMillis = 1_765_000_060_000L,
                                simSlot = 1,
                                pdu =
                                    ArchivedMmsPduRecord(
                                        msgBox = 1,
                                        dateSeconds = 1_765_000_060L,
                                        messageIdHeader = "mms-1",
                                        subject = "Subject",
                                    ),
                                addresses = listOf(ArchivedMmsAddrRecord(0, "VaultUser", 137)),
                                parts = emptyList(),
                            ),
                        ).asFlow()
                }
            val exporter = PlaintextMessageExporter()

            // Vault unauthorized -> never reads vault
            val unauthorizedCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = true,
                    startEpochMs = 1_764_000_000_000L,
                    endEpochMs = 1_766_000_000_000L,
                    isRealVaultExportAuthorized = { false },
                )
            assertEquals(1, unauthorizedCount)
            assertEquals(0, vaultSmsReads.get())

            // Vault authorized for TXT -> regular SMS + vault SMS = 2
            val authorizedTxtCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = true,
                    startEpochMs = 1_764_000_000_000L,
                    endEpochMs = 1_766_000_000_000L,
                    isRealVaultExportAuthorized = { true },
                )
            assertEquals(2, authorizedTxtCount)
            assertEquals(1, vaultSmsReads.get())

            // Vault authorized for XML -> regular SMS + vault SMS + vault MMS = 3
            val authorizedXmlCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    includeVaultAndTrash = true,
                    startEpochMs = 1_764_000_000_000L,
                    endEpochMs = 1_766_000_000_000L,
                    isRealVaultExportAuthorized = { true },
                )
            assertEquals(3, authorizedXmlCount)
        }

    @Test
    fun viewModel_onUpdatePlaintextExportPreview_cancelsPreviousInFlightJob() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val firstStreamGate = CompletableDeferred<Unit>()
                val firstCancelled = AtomicBoolean(false)
                val calls = AtomicInteger(0)
                val dataSource =
                    object : StreamingBackupDataSource {
                        override val createdAtEpochMs: Long = 1_766_000_000_000L

                        override fun smsMessages(): Flow<SmsMessageRecord> =
                            flow {
                                val callIndex = calls.incrementAndGet()
                                if (callIndex == 1) {
                                    try {
                                        firstStreamGate.await()
                                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                                        firstCancelled.set(true)
                                        throw cancel
                                    }
                                }
                                emit(
                                    SmsMessageRecord(
                                        providerMessageId = 1L,
                                        address = "Alice",
                                        body = "Match",
                                        timestampEpochMs = 1_765_000_000_000L,
                                        isIncoming = true,
                                        simSlot = 1,
                                        category = "PERSONAL",
                                        smsType = 1,
                                    ),
                                )
                            }
                    }
                val viewModel = createViewModel(dataSource = dataSource, dispatcher = dispatcher)
                advanceUntilIdle()
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)

                // Start first slow count
                viewModel.onUpdatePlaintextExportPreview(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = ExportDateRangeFilter.allMessages(),
                )
                testScheduler.runCurrent()
                assertTrue(viewModel.uiState.value.isCountingPlaintextExportMatches)

                // Trigger second count with zero-match range -> cancels first job
                viewModel.onUpdatePlaintextExportPreview(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = ExportDateRangeFilter.custom(1_800_000_000_000L, 1_810_000_000_000L),
                )
                advanceUntilIdle()

                assertTrue("First in-flight preview count job must be cancelled", firstCancelled.get())
                assertFalse(viewModel.uiState.value.isCountingPlaintextExportMatches)
                assertEquals(0, viewModel.uiState.value.plaintextExportPreviewCount)
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun viewModel_precheckBlocksPickerAndExportStreamDeletesEmptyDocWithoutReportingSuccess() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val dataSource =
                    buildDataSource(
                        sms =
                            listOf(
                                SmsMessageRecord(
                                    providerMessageId = 1L,
                                    address = "Alice",
                                    body = "Old message",
                                    timestampEpochMs = 1_700_000_000_000L,
                                    isIncoming = true,
                                    simSlot = 1,
                                    category = "PERSONAL",
                                    smsType = 1,
                                ),
                            ),
                    )
                val viewModel = createViewModel(dataSource = dataSource, dispatcher = dispatcher)
                advanceUntilIdle()
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)

                val emptyRange = ExportDateRangeFilter.custom(1_760_000_000_000L, 1_765_000_000_000L)
                val pickerLaunched = AtomicBoolean(false)
                viewModel.onConfirmPlaintextExportWithPrecheck(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = emptyRange,
                    onReadyToLaunchPicker = { pickerLaunched.set(true) },
                )
                advanceUntilIdle()

                assertFalse("SAF picker must never launch when precheck finds 0 matches", pickerLaunched.get())
                assertEquals(0, viewModel.uiState.value.plaintextExportPreviewCount)
                assertEquals(BackupStatusKind.INFO, viewModel.uiState.value.statusKind)
                assertNotEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)

                // Now test defensive guard in onExportPlaintextToStream (e.g. messages deleted after picker)
                val out = ByteArrayOutputStream()
                val deletedEmptyDoc = AtomicBoolean(false)
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = false,
                    startEpochMs = emptyRange.startEpochMs,
                    endEpochMs = emptyRange.endEpochMs,
                    openOutputStream = { out },
                    onDeleteEmptyDestination = { deletedEmptyDoc.set(true) },
                )
                advanceUntilIdle()

                assertEquals("Zero bytes must be written on zero-match export", 0, out.size())
                assertTrue("Empty SAF destination must be deleted on zero-match export", deletedEmptyDoc.get())
                assertEquals(BackupStatusKind.INFO, viewModel.uiState.value.statusKind)
                assertNotEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    private fun collectDescendants(node: SemanticsNode): List<SemanticsNode> =
        node.children.flatMap { child -> listOf(child) + collectDescendants(child) }

    private fun buildDataSource(sms: List<SmsMessageRecord>): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = 1_766_000_000_000L

            override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()
        }

    private fun createViewModel(
        dataSource: StreamingBackupDataSource,
        dispatcher: CoroutineDispatcher,
    ): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safDir = tempFolder.newFolder("saf-n491-${System.nanoTime()}")
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger)
        val repo =
            object : FakeBackupConfigRepository() {
                override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
            }
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config =
                    Argon2idConfig(
                        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                        iterations = Argon2idConfig.MIN_ITERATIONS,
                        parallelism = 1,
                    ),
            )
        val restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger)
        val dispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
                override val main: CoroutineDispatcher = dispatcher
            }
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = context.resources,
                vaultAuthSessionManager = vaultAuth,
            ),
        )
    }
}
