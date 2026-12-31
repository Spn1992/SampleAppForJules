package com.mysmsapp.privatesms.feature.backup.ui

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1252BackupSafPickerGuardTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var context: Context

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
        }

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    private fun createViewModel(): BackupSettingsViewModel {
        val configRepo = FakeBackupConfigRepository()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        val restoreManager =
            BackupRestoreManager(
                store = InMemorySmsRestoreStore(),
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                dispatcherProvider = testDispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = testDispatcher),
            ),
        )
    }

    @Test
    fun plaintextExportPickerLaunch_activityNotFound_resetsStateCancelsAuthAndShowsErrorBanner() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onPlaintextExportAuthenticated()
            assertTrue(viewModel.uiState.value.showPlaintextExportDialog)

            var isLaunchingPlaintextExportPicker = true
            var pendingPlaintextExport: PendingPlaintextExportRequest? =
                PendingPlaintextExportRequest(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = ExportDateRangeFilter(),
                    includeMmsMedia = false,
                    includedThreadIds = emptySet(),
                )
            val expectedMessage = context.getString(R.string.backup_document_picker_unavailable_error)

            val launchResult =
                launchSafPickerWithFallback(
                    launch = { throw ActivityNotFoundException("No DocumentsUI") },
                    onFailure = {
                        isLaunchingPlaintextExportPicker = false
                        pendingPlaintextExport = null
                        viewModel.onCancelPlaintextExportAuth()
                        viewModel.onDocumentPickerLaunchFailed(expectedMessage)
                    },
                )

            assertEquals(ActivityLaunchResult.Unavailable, launchResult)
            assertFalse(isLaunchingPlaintextExportPicker)
            assertNull(pendingPlaintextExport)
            assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
            assertEquals(expectedMessage, viewModel.uiState.value.statusMessage)
            assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
            assertNull(viewModel.uiState.value.failedOperation)
        }

    @Test
    fun plaintextExportPickerLaunch_securityDenied_resetsStateCancelsAuthAndShowsErrorBanner() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onPlaintextExportAuthenticated()
            assertTrue(viewModel.uiState.value.showPlaintextExportDialog)

            var isLaunchingPlaintextExportPicker = true
            var pendingPlaintextExport: PendingPlaintextExportRequest? =
                PendingPlaintextExportRequest(
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = false,
                    dateRange = ExportDateRangeFilter(),
                    includeMmsMedia = false,
                    includedThreadIds = emptySet(),
                )
            val expectedMessage = context.getString(R.string.backup_document_picker_unavailable_error)

            val launchResult =
                launchSafPickerWithFallback(
                    launch = { throw SecurityException("Restricted profile") },
                    onFailure = {
                        isLaunchingPlaintextExportPicker = false
                        pendingPlaintextExport = null
                        viewModel.onCancelPlaintextExportAuth()
                        viewModel.onDocumentPickerLaunchFailed(expectedMessage)
                    },
                )

            assertEquals(ActivityLaunchResult.SecurityDenied, launchResult)
            assertFalse(isLaunchingPlaintextExportPicker)
            assertNull(pendingPlaintextExport)
            assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
            assertEquals(expectedMessage, viewModel.uiState.value.statusMessage)
            assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
        }

    @Test
    fun safPickerLaunch_success_doesNotInvokeFailureCallback() {
        var failureInvoked = false
        val result =
            launchSafPickerWithFallback(
                launch = { /* no-op happy path */ },
                onFailure = { failureInvoked = true },
            )

        assertEquals(ActivityLaunchResult.LaunchedPrimary, result)
        assertTrue(result.isSuccess)
        assertFalse(failureInvoked)
    }
}
