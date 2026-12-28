@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyDeliveryOutcome
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyLogEntry
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.DayOfWeek

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN856AwayModeSafeguardsTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `schedule editor closes immediately when unmodified and shows discard dialog when modified`() {
        var showEditor by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                if (showEditor) {
                    AwayModeScheduleEditorDialog(
                        initialRule = null,
                        onSave = {},
                        onDismiss = {
                            dismissCount += 1
                            showEditor = false
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Unmodified dialog closes immediately on Cancel
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DIALOG).assertDoesNotExist()

        // Reopen and modify label -> Cancel opens RuleEditorDiscardDialog
        showEditor = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_LABEL_INPUT).performTextInput("Focus block")
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_DIALOG).assertIsDisplayed()

        // Keep editing closes discard dialog and keeps editor open
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DIALOG).assertIsDisplayed()

        // Confirm discard closes editor
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DIALOG).assertDoesNotExist()
    }

    @Test
    fun `weekday selector shows polite live-region hint when only one day remains selected`() {
        val singleDayRule =
            AwayModeScheduleRule(
                id = "single-day",
                label = "Monday Focus",
                enabled = true,
                activeDays = setOf(DayOfWeek.MONDAY),
                startMinutesOfDay = 9 * 60,
                endMinutesOfDay = 10 * 60,
                preset = AwayModePreset.MEETING,
            )

        composeRule.setContent {
            MySmsTheme {
                AwayModeScheduleEditorDialog(
                    initialRule = singleDayRule,
                    onSave = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val hintNode =
            composeRule
                .onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_MIN_DAY_HINT)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            LiveRegionMode.Polite,
            hintNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )

        // Selecting a second day hides the min-one-day helper note
        composeRule
            .onNodeWithTag(AwayModeTestTags.scheduleEditorDay(DayOfWeek.TUESDAY))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_MIN_DAY_HINT).assertDoesNotExist()
    }

    @Test
    fun `equal start and end times show 24-hour all-day indicator in editor and rule row`() {
        val allDayRule =
            AwayModeScheduleRule(
                id = "all-day",
                label = "Vacation Day",
                enabled = true,
                activeDays = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
                startMinutesOfDay = 9 * 60,
                endMinutesOfDay = 9 * 60,
                preset = AwayModePreset.VACATION,
            )
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings =
                            AwayModeSettings(
                                isEnabled = true,
                                carrierCostAcknowledged = true,
                                scheduleRules = listOf(allDayRule),
                            ),
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Rule row displays explicit 24-hour all-day label
        composeRule
            .onNodeWithTag(AwayModeTestTags.scheduleRow(allDayRule.id))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(
                context.getString(R.string.settings_auto_reply_schedules_window_all_day),
                substring = true,
            ).performScrollTo()
            .assertIsDisplayed()

        // Opening editor for equal start/end rule displays polite all-day hint
        composeRule.onNodeWithTag(AwayModeTestTags.scheduleEditButton(allDayRule.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        val allDayHintNode =
            composeRule
                .onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_ALL_DAY_HINT)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            LiveRegionMode.Polite,
            allDayHintNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun `invalid and duplicate exclusions keep draft intact, show inline error, and never emit added snackbar`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val awayStore = AwayModePreferencesStore(appMetadataDao = metadataDao, isUserUnlocked = { true })
            val viewModel = createSettingsViewModel(awayModePreferencesStore = awayStore)
            advanceUntilIdle()

            // ViewModel returns typed outcomes and suppresses snackbar on invalid/duplicate
            assertEquals(
                AwayModeExclusionAddOutcome.INVALID,
                viewModel.onAddAwayModeDoNotReplyExclusion("not-a-phone"),
            )
            assertNull(viewModel.uiState.value.snackbarEvent)
            assertTrue(
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions
                    .isEmpty(),
            )

            assertEquals(
                AwayModeExclusionAddOutcome.ADDED,
                viewModel.onAddAwayModeDoNotReplyExclusion("+14155550199"),
            )
            advanceUntilIdle()
            val context = ApplicationProvider.getApplicationContext<Context>()
            assertEquals(
                context.getString(R.string.settings_status_auto_reply_exclusion_added),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
            val addedEventId =
                viewModel.uiState.value.snackbarEvent!!
                    .id
            viewModel.onSnackbarEventConsumed(addedEventId)

            assertEquals(
                AwayModeExclusionAddOutcome.DUPLICATE,
                viewModel.onAddAwayModeDoNotReplyExclusion("+1 (415) 555-0199"),
            )
            assertNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(listOf("+14155550199"), viewModel.uiState.value.awayModeSettings.doNotReplyExclusions)

            // UI keeps exclusionDraft intact and renders inline error on invalid and duplicate
            var addedCalls = 0
            composeRule.setContent {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsAwayModeCard(
                            settings =
                                AwayModeSettings(
                                    isEnabled = true,
                                    carrierCostAcknowledged = true,
                                    doNotReplyExclusions = listOf("+14155550199"),
                                ),
                            activeSims = emptyList(),
                            onToggleEnabled = {},
                            onConfirmCarrierCostAndEnable = {},
                            onSelectPreset = {},
                            onSavePresetMessage = { _, _ -> },
                            onSetExpiryDurationMinutes = {},
                            onSelectAudienceScope = {},
                            onAddDoNotReplyExclusion = { addedCalls += 1 },
                            onRemoveDoNotReplyExclusion = {},
                            onSelectCooldownMinutes = {},
                            onTogglePauseWhileRoaming = {},
                            onToggleSimEnabled = { _, _ -> },
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Invalid input keeps draft and shows inline error
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().performTextInput("abc")
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(0, addedCalls)
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).assertTextContains("abc")
            composeRule
                .onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextContains(context.getString(R.string.settings_auto_reply_exclusions_error_invalid))

            // Duplicate input keeps draft and shows duplicate inline error
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performTextClearance()
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performTextInput("+14155550199")
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(0, addedCalls)
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).assertTextContains("+14155550199")
            composeRule
                .onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextContains(context.getString(R.string.settings_auto_reply_exclusions_error_duplicate))

            // Valid new input clears draft and invokes callback
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performTextClearance()
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performTextInput("+14155550200")
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(1, addedCalls)
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun `deleting schedule rule and clearing reply log emit Undo snackbars that restore state and storage`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val awayStore = AwayModePreferencesStore(appMetadataDao = metadataDao, isUserUnlocked = { true })
            val rule =
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Morning Drive",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                )
            val logEntry =
                AwayModeReplyLogEntry(
                    sentAtEpochMillis = 1_750_000_000_000L,
                    normalizedSender = "+14155550199",
                    preset = AwayModePreset.DRIVING,
                    ruleLabel = "Morning Drive",
                    subscriptionId = 1,
                    outcome = AwayModeReplyDeliveryOutcome.SENT,
                )
            awayStore.setCarrierCostAcknowledged(true)
            awayStore.setScheduleRules(listOf(rule))
            awayStore.appendReplyLogEntry(logEntry)

            val viewModel = createSettingsViewModel(awayModePreferencesStore = awayStore)
            advanceUntilIdle()
            assertEquals(listOf(rule), viewModel.uiState.value.awayModeSettings.scheduleRules)
            assertEquals(listOf(logEntry), viewModel.uiState.value.awayModeReplyLog)

            // Delete schedule rule -> Undo snackbar restores rule in UI state and storage
            val context = ApplicationProvider.getApplicationContext<Context>()
            viewModel.onDeleteAwayModeScheduleRule(rule.id)
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.awayModeSettings.scheduleRules
                    .isEmpty(),
            )
            assertTrue(awayStore.loadSettings().scheduleRules.isEmpty())
            val deleteSnackbar = viewModel.uiState.value.snackbarEvent
            assertNotNull(deleteSnackbar)
            assertEquals(context.getString(R.string.vault_action_undo), deleteSnackbar!!.actionLabel)
            assertNotNull(deleteSnackbar.onAction)

            deleteSnackbar.onAction!!.invoke()
            advanceUntilIdle()
            assertEquals(listOf(rule), viewModel.uiState.value.awayModeSettings.scheduleRules)
            assertEquals(listOf(rule), awayStore.loadSettings().scheduleRules)

            // Clear reply log -> Undo snackbar restores log entries in UI state and storage
            viewModel.onClearAwayModeReplyLog()
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.awayModeReplyLog
                    .isEmpty(),
            )
            assertTrue(awayStore.loadReplyLog().isEmpty())
            val clearSnackbar = viewModel.uiState.value.snackbarEvent
            assertNotNull(clearSnackbar)
            assertEquals(context.getString(R.string.vault_action_undo), clearSnackbar!!.actionLabel)
            assertNotNull(clearSnackbar.onAction)

            clearSnackbar.onAction!!.invoke()
            advanceUntilIdle()
            assertEquals(listOf(logEntry), viewModel.uiState.value.awayModeReplyLog)
            assertEquals(listOf(logEntry), awayStore.loadReplyLog())
        }

    private fun createSettingsViewModel(awayModePreferencesStore: AwayModePreferencesStore): SettingsViewModel {
        val fakeSmsRoleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms.offline"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
            }
        val fakeOnboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val fakeTelephonyGuard =
            TelephonyAccessGuard(
                onboardingStateStore = fakeOnboardingStore,
                smsRoleController = fakeSmsRoleController,
            )
        val fakeInboxCounter =
            object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int = 0
            }
        val fakeInstallSourceDetector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = fakeInstallSourceDetector,
            smsRoleController = fakeSmsRoleController,
            backgroundInboxSorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = fakeOnboardingStore,
                    smsRoleController = fakeSmsRoleController,
                    accessGuard = fakeTelephonyGuard,
                    inboxCounter = fakeInboxCounter,
                    ioDispatcher = testDispatcher,
                ),
            activeSimProvider = EmptyActiveSimProvider,
            awayModePreferencesStore = awayModePreferencesStore,
            ioDispatcher = testDispatcher,
        )
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun upsert(entity: AppMetadataEntity) {
            state.value = state.value + (entity.metadataKey to entity)
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = keys.mapNotNull { state.value[it] }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = state.map { map -> keys.mapNotNull { map[it] } }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }
}
