package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupClutterExclusionUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @get:Rule(order = 2)
    val tempFolder = TemporaryFolder()

    @Test
    fun `BackupScopeFilterSection renders multi-select clutter chips with 48dp targets and TalkBack selection semantics`() {
        var latestSelection = BackupContentSelection()
        composeRule.setContent {
            var selection by remember { mutableStateOf(BackupContentSelection()) }
            MySmsTheme(themePreference = ThemePreference.DARK, dynamicColor = false) {
                BackupScopeFilterSection(
                    selection = selection,
                    onSelectDateRangePreset = { preset -> selection = selection.copy(dateRangePreset = preset) },
                    onOpenConversationPicker = {},
                    onUpdateSelection = { updated ->
                        selection = updated
                        latestSelection = updated
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val tags =
            listOf(
                BackupScopeTestTags.EXCLUDE_OTP_CHIP,
                BackupScopeTestTags.EXCLUDE_PROMOTIONS_CHIP,
                BackupScopeTestTags.EXCLUDE_SPAM_CHIP,
            )
        tags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node
                .assertIsDisplayed()
                .assertIsNotSelected()
                .assertHeightIsAtLeast(48.dp)
            assertNull(
                "Chip must not duplicate selected state text via contentDescription",
                node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
            )
        }

        composeRule.onNodeWithTag(BackupScopeTestTags.EXCLUDE_OTP_CHIP).performClick()
        composeRule.onNodeWithTag(BackupScopeTestTags.EXCLUDE_SPAM_CHIP).performClick()
        composeRule.waitForIdle()

        assertTrue(latestSelection.excludeOtp)
        assertFalse(latestSelection.excludePromotions)
        assertTrue(latestSelection.excludeSpam)
        composeRule.onNodeWithTag(BackupScopeTestTags.EXCLUDE_OTP_CHIP).assertIsSelected()
        composeRule.onNodeWithTag(BackupScopeTestTags.EXCLUDE_PROMOTIONS_CHIP).assertIsNotSelected()
        composeRule.onNodeWithTag(BackupScopeTestTags.EXCLUDE_SPAM_CHIP).assertIsSelected()
    }

    @Test
    fun `toggling clutter exclusion immediately refreshes pre-backup estimate and updates polite live region`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val viewModelStore = ViewModelStore()
            val estimateCalls = AtomicInteger(0)
            val configRepo = UiClutterConfigRepo()
            val viewModel = buildUiTestViewModel(configRepo, tempFolder, dispatcher, estimateCalls)
            try {
                composeRule.setContent {
                    val uiState by viewModel.uiState.collectAsState()
                    MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                        BackupContentSelectionCard(
                            selection = uiState.contentSelection,
                            onUpdateSelection = viewModel::onUpdateContentSelection,
                            preBackupEstimate = uiState.preBackupEstimate,
                            isCalculatingEstimate = uiState.isCalculatingEstimate,
                            preBackupEstimateError = uiState.preBackupEstimateError,
                        )
                    }
                }
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertEquals(1, estimateCalls.get())
                composeRule
                    .onNodeWithText("100 SMS", substring = true)
                    .assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

                composeRule.onNodeWithTag(BackupScopeTestTags.EXCLUDE_OTP_CHIP).performClick()
                testScheduler.runCurrent()
                composeRule.waitForIdle()

                assertEquals(2, estimateCalls.get())
                assertTrue(configRepo.getContentSelection().excludeOtp)
                composeRule
                    .onNodeWithText("70 SMS", substring = true)
                    .assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            } finally {
                viewModelStore.clear()
                Dispatchers.resetMain()
            }
        }
}

private fun buildUiTestViewModel(
    configRepo: BackupConfigRepository,
    tempFolder: TemporaryFolder,
    dispatcher: CoroutineDispatcher,
    estimateCalls: AtomicInteger,
): BackupSettingsViewModel {
    val dispatchers = testDispatchers(dispatcher)
    val safStorage =
        SafBackupStorage(
            gateway = DirectoryBackedSafTreeGateway(tempFolder.newFolder("ui_clutter_saf")),
            logger = PrivacySafeLogger(),
        )
    val fakeEstimator =
        object : BackupPreEstimator {
            override suspend fun estimateBackup(
                selection: BackupContentSelection,
                nowEpochMs: Long,
            ): BackupPreEstimate {
                estimateCalls.incrementAndGet()
                val smsCount =
                    100 -
                        (if (selection.excludeOtp) 30 else 0) -
                        (if (selection.excludePromotions) 20 else 0) -
                        (if (selection.excludeSpam) 10 else 0)
                return BackupPreEstimate(
                    smsCount = smsCount,
                    estimatedTotalArchiveBytes = smsCount.toLong() * 512L,
                    isScopeFiltered = selection.hasScopeFilters,
                )
            }
        }
    return BackupSettingsViewModel(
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
        options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher, estimateDebounceMs = 500L),
        preEstimator = fakeEstimator,
    )
}

private fun testDispatchers(dispatcher: CoroutineDispatcher): DispatcherProvider =
    object : DispatcherProvider {
        override val main: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
    }

private class UiClutterConfigRepo : BackupConfigRepository {
    private var selection = BackupContentSelection()
    private var schedule = BackupScheduleConfig()
    private var driveStatus = DriveSyncStatus()
    private val recoveryKey = RecoveryKey.generate().printableCode

    override fun getSafFolderConfig(): SafFolderConfig? = null

    override fun updateSafFolderConfig(config: SafFolderConfig?) = Unit

    override fun getScheduleConfig(): BackupScheduleConfig = schedule

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        schedule = config
    }

    override fun getPassphraseChars(): CharArray = "test-passphrase".toCharArray()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override fun getContentSelection(): BackupContentSelection = selection

    override fun updateContentSelection(selection: BackupContentSelection) {
        this.selection = selection
    }

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())
}
