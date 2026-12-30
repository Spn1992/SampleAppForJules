package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupConversationPickerSheet
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleDialog
import com.mysmsapp.privatesms.feature.backup.ui.BackupScopeTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.robolectric.shadows.ShadowDialog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN638BackupPickerAndDiscardGuardsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun viewModel_conversationLoadErrorSetsLocalizedMessageAndRecoversOnRetryAndClearsOnDismiss() =
        runTest {
            val viewModelStore = ViewModelStore()
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                var shouldFail = true
                val estimator = buildFakeEstimator(shouldFailProvider = { shouldFail })
                val viewModel = buildViewModel(dispatcher, estimator, viewModelStore)
                advanceUntilIdle()

                viewModel.onOpenConversationPicker()
                advanceUntilIdle()
                val failedState = viewModel.uiState.value
                assertFalse(failedState.isLoadingConversations)
                assertNotNull(failedState.conversationLoadError)
                assertFalse(failedState.conversationLoadError.orEmpty().contains("SECRET_RAW_DB_ERROR"))
                assertTrue(failedState.availableConversations.isEmpty())

                shouldFail = false
                viewModel.onRetryLoadConversations()
                assertTrue(viewModel.uiState.value.isLoadingConversations)
                assertNull(viewModel.uiState.value.conversationLoadError)
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.isLoadingConversations)
                assertNull(viewModel.uiState.value.conversationLoadError)
                assertEquals(1, viewModel.uiState.value.availableConversations.size)

                shouldFail = true
                viewModel.onRetryLoadConversations()
                advanceUntilIdle()
                assertNotNull(viewModel.uiState.value.conversationLoadError)

                viewModel.onDismissConversationPicker()
                assertFalse(viewModel.uiState.value.showConversationPickerSheet)
                assertNull(viewModel.uiState.value.conversationLoadError)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun conversationPickerSheet_errorStateShowsPoliteLiveRegionRetryAndDisablesApplyUntilLoaded() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val errorText = app.getString(R.string.backup_scope_conversation_load_error)
        val emptyText = app.getString(R.string.backup_scope_conversation_empty)
        var isLoading by mutableStateOf(true)
        var errorMessage by mutableStateOf<String?>(null)
        var conversations by mutableStateOf<List<BackupConversationSummary>>(emptyList())
        var retryClicks = 0

        composeRule.setContent {
            MySmsTheme {
                BackupConversationPickerSheet(
                    conversations = conversations,
                    selectedThreadIds = emptySet(),
                    searchQuery = "",
                    isLoading = isLoading,
                    errorMessage = errorMessage,
                    onRetry = { retryClicks++ },
                    onUpdateSearchQuery = {},
                    onApplySelection = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).assertIsNotEnabled()

        isLoading = false
        errorMessage = errorText
        composeRule.waitForIdle()

        composeRule.onNodeWithText(emptyText).assertDoesNotExist()
        composeRule
            .onNodeWithText(errorText)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).assertIsNotEnabled()
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CONVERSATION_RETRY_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryClicks)

        errorMessage = null
        conversations = listOf(BackupConversationSummary(10L, "Alice", "+14155550101", 3, 1_760_000_000_000L))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).assertIsEnabled()
        composeRule.onNodeWithTag("backup_conversation_item_10").assertIsDisplayed()
    }

    @Test
    fun backupScheduleDialog_closesImmediatelyWhenCleanAndPromptsBeforeDiscardingDirtyEdits() {
        var dismissCount = 0
        var showDialog by mutableStateOf(true)
        val initialConfig = BackupScheduleConfig(ScheduleFrequency.DAILY, 21, 30, chargingOnly = false, wifiOnlyForDriveMirror = true)

        composeRule.setContent {
            MySmsTheme {
                if (showDialog) {
                    BackupScheduleDialog(
                        scheduleConfig = initialConfig,
                        isDriveSupportedInFlavor = true,
                        isDriveSyncEnabled = true,
                        is24Hour = true,
                        onDismiss = {
                            dismissCount++
                            showDialog = false
                        },
                        onSaveSchedule = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Clean Back press closes immediately without discard dialog
        pressBackOnLatestDialog()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()

        // Reopen, edit a field -> Back press opens discard dialog
        showDialog = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()

        pressBackOnLatestDialog()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()

        // Keep editing preserves draft toggle
        composeRule
            .onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).performScrollTo().assertIsDisplayed()

        // Back press again -> Confirm Discard closes dialog
        pressBackOnLatestDialog()
        composeRule
            .onNodeWithTag(UnsavedChangesDiscardDialogTestTags.CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun setBackupPassphraseDialog_closesWhenCleanAndGuardsDirtyDismissAndClearsOnConfirm() {
        var dismissCount = 0
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPassphraseDialog = showDialog),
                    onDismissPassphraseDialog = {
                        dismissCount++
                        showDialog = false
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Clean swipe-down closes immediately without discard dialog
        composeRule.onNodeWithTag("set_passphrase_dialog").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()

        // Reopen and type into confirm field -> swipe-down opens discard dialog
        showDialog = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_passphrase_input").performTextInput("DraftPass!2026")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("set_passphrase_dialog").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()

        // Keep editing keeps sheet open and preserves input
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("set_passphrase_dialog").assertIsDisplayed()

        // Cancel button while dirty also prompts; confirming Discard closes sheet
        composeRule.onNodeWithTag("cancel_passphrase_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)

        // Reopening starts with empty passphrase inputs
        showDialog = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_passphrase_input").assertTextContains("", substring = false)
    }

    private fun pressBackOnLatestDialog() {
        val dialog =
            checkNotNull(ShadowDialog.getShownDialogs().lastOrNull { it.isShowing }) {
                "Expected an active showing dialog"
            }
        composeRule.runOnUiThread {
            @Suppress("DEPRECATION")
            dialog.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    private fun buildFakeEstimator(shouldFailProvider: () -> Boolean): BackupPreEstimator =
        object : BackupPreEstimator {
            override suspend fun estimateBackup(
                selection: BackupContentSelection,
                nowEpochMs: Long,
            ): BackupPreEstimate = BackupPreEstimate(smsCount = 1, mmsCount = 0)

            override suspend fun listConversations(includeVaultAndTrash: Boolean): List<BackupConversationSummary> {
                if (shouldFailProvider()) {
                    throw IllegalStateException("SECRET_RAW_DB_ERROR")
                }
                return listOf(BackupConversationSummary(10L, "Alice", "+14155550101", 3, 1_760_000_000_000L))
            }
        }

    private fun buildViewModel(
        dispatcher: CoroutineDispatcher,
        estimator: BackupPreEstimator,
        viewModelStore: ViewModelStore,
    ): BackupSettingsViewModel {
        val testDispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = dispatcher
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
            }
        val configRepo = FakeBackupConfigRepository()
        val safStorage =
            SafBackupStorage(
                gateway = DirectoryBackedSafTreeGateway(tempFolder.newFolder("wave_n638_saf")),
                logger = PrivacySafeLogger(),
            )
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
                        dispatcherProvider = testDispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = InMemorySmsRestoreStore(),
                        logger = PrivacySafeLogger(),
                        dispatcherProvider = testDispatchers,
                    ),
                dispatcherProvider = testDispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        ioDispatcher = dispatcher,
                        estimateDebounceMs = 0L,
                    ),
                preEstimator = estimator,
            ),
        )
    }
}
