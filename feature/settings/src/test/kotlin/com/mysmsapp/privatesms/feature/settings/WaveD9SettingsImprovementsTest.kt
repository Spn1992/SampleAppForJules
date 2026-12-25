package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveD9SettingsImprovementsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `matchesSettingsSearch supports multi-word, reordered tokens, partial prefixes, and localized fields`() {
        // Blank / whitespace queries always match
        assertTrue(matchesSettingsSearch("", "appearance theme"))
        assertTrue(matchesSettingsSearch("   \t  ", "appearance theme"))

        // Multi-word queries where tokens are not contiguous in keywords
        assertTrue(matchesSettingsSearch("dark theme", "appearance theme dark light amoled font text size"))
        assertTrue(matchesSettingsSearch("font size", "appearance theme dark light amoled font text size"))
        assertTrue(matchesSettingsSearch("pin lock", "app lock pin biometric security"))

        // Reordered tokens and extra whitespace
        assertTrue(matchesSettingsSearch("  size   font ", "appearance theme dark light amoled font text size"))
        assertTrue(matchesSettingsSearch("lock pin", "app lock pin biometric security"))

        // Partial token prefixes
        assertTrue(matchesSettingsSearch("dark th", "appearance theme dark light amoled"))
        assertTrue(matchesSettingsSearch("batt exem", "battery optimization exemption reliability"))
        assertFalse(matchesSettingsSearch("dark xyz", "appearance theme dark light amoled"))

        // Localized titles and subtitles
        assertTrue(
            matchesSettingsSearch(
                query = "tema oscuro",
                keywords = "appearance theme dark light",
                "Apariencia",
                "Elige el tema oscuro o claro para tus mensajes",
            ),
        )
        assertTrue(
            matchesSettingsSearch(
                query = "schnellantworten vorlagen",
                keywords = "quick replies templates",
                "Schnellantworten",
                "Vorlagen für schnelle SMS-Antworten verwalten",
            ),
        )
        assertTrue(
            matchesSettingsSearch(
                query = "बैटरी छूट",
                keywords = "battery exemption reliability",
                "बैटरी छूट और विश्वसनीयता",
                "रिमाइंडर समय पर चलाने के लिए",
            ),
        )
    }

    @Test
    fun `SettingsScreen search finds multi-word queries and new Wave D9 cards`() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
                batteryOptimizationStatus = BatteryOptimizationStatus.RESTRICTED,
            )
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppLockClick = {},
                )
            }
        }

        // Multi-word non-contiguous query matches Appearance result and navigates to card
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("dark theme")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("appearance")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.BATTERY_EXEMPTION_CARD).assertDoesNotExist()

        // Return to Hub and search for Battery Exemption card
        composeRule.navigateBackSettingsSubScreen()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("battery reminders")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("battery_exemption")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsWaveD9TestTags.BATTERY_EXEMPTION_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertDoesNotExist()

        // Return to Hub and search for Quick Replies dedicated sub-screen
        composeRule.navigateBackSettingsSubScreen()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("quick replies")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("quick_replies")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsWaveD9TestTags.QUICK_REPLIES_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.BATTERY_EXEMPTION_CARD).assertDoesNotExist()
    }

    @Test
    fun `SettingsViewModel creates custom folders with trim and duplicate validation`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val viewModel =
                    createTestViewModel(
                        context = context,
                        testScheduler = testScheduler,
                        customFolderDao = db.customFolderDao(),
                    )

                // Reject empty / whitespace folder name
                viewModel.onCreateCustomFolder("   ")
                assertTrue(db.customFolderDao().getAllFolders().isEmpty())
                assertEquals(
                    "Enter a folder name before creating.",
                    viewModel.uiState.value.snackbarEvent
                        ?.message,
                )

                // Create valid folder with surrounding whitespace
                viewModel.onCreateCustomFolder("  Travel Receipts  ")
                val foldersAfterCreate = db.customFolderDao().getAllFolders()
                assertEquals(1, foldersAfterCreate.size)
                assertEquals("Travel Receipts", foldersAfterCreate.first().displayName)
                assertEquals("travel receipts", foldersAfterCreate.first().normalizedName)
                assertEquals(
                    "Custom folder \"Travel Receipts\" created.",
                    viewModel.uiState.value.snackbarEvent
                        ?.message,
                )

                // Reject case-insensitive duplicate
                viewModel.onCreateCustomFolder("travel receipts")
                assertEquals(1, db.customFolderDao().getAllFolders().size)
                assertEquals(
                    "A folder named \"travel receipts\" already exists.",
                    viewModel.uiState.value.snackbarEvent
                        ?.message,
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun `SettingsSmartSortingCard create folder dialog validates empty and duplicate names`() {
        val createdFolders = mutableListOf<String>()
        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = emptyList(),
                    customFolders = listOf(CustomFolderSummary(folderId = "f1", displayName = "Receipts")),
                    onDeleteMoveRule = {},
                    onDeleteCustomFolder = { _, _ -> },
                    onRenameCustomFolder = { _, _ -> },
                    onResortAllMessages = {},
                    onCreateCustomFolder = { createdFolders += it },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON).performClick()

        // Empty submission shows validation error
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithText("Enter a folder name before creating.").assertIsDisplayed()
        assertTrue(createdFolders.isEmpty())

        // Duplicate submission shows duplicate error
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextInput("receipts")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithText("A folder with this name already exists.").assertIsDisplayed()
        assertTrue(createdFolders.isEmpty())

        // Valid name creates trimmed folder and closes dialog
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextInput("  Work  ")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).performClick()
        assertEquals(listOf("Work"), createdFolders)
    }

    @Test
    fun `BatteryOptimizationChecker, IntentFactory, OEM guidance, and ViewModel status refresh work as expected`() =
        runTest {
            assertEquals(
                BatteryOptimizationStatus.EXEMPTED,
                AndroidBatteryOptimizationChecker.evaluate { true },
            )
            assertEquals(
                BatteryOptimizationStatus.RESTRICTED,
                AndroidBatteryOptimizationChecker.evaluate { false },
            )
            assertEquals(
                BatteryOptimizationStatus.UNKNOWN,
                AndroidBatteryOptimizationChecker.evaluate { null },
            )
            assertEquals(
                BatteryOptimizationStatus.UNKNOWN,
                AndroidBatteryOptimizationChecker.evaluate {
                    error("PowerManager unavailable")
                },
            )

            val primaryIntent = BatteryOptimizationIntentFactory.buildBatteryOptimizationSettingsIntent()
            assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, primaryIntent.action)

            val fallbackIntent = BatteryOptimizationIntentFactory.buildFallbackAppDetailsIntent("com.mysmsapp.privatesms")
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fallbackIntent.action)

            OemSkin.entries.forEach { skin ->
                assertTrue(
                    "Expected battery guidance for $skin",
                    OemBatteryGuidance.stepsFor(ApplicationProvider.getApplicationContext(), skin).isNotEmpty(),
                )
            }

            var currentStatus = BatteryOptimizationStatus.RESTRICTED
            val context = ApplicationProvider.getApplicationContext<Context>()
            val viewModel =
                createTestViewModel(
                    context = context,
                    testScheduler = testScheduler,
                    batteryOptimizationChecker =
                        object : BatteryOptimizationChecker {
                            override fun checkStatus(): BatteryOptimizationStatus = currentStatus
                        },
                )

            assertEquals(BatteryOptimizationStatus.RESTRICTED, viewModel.uiState.value.batteryOptimizationStatus)

            viewModel.onOpenBatteryOptimizationSettingsClicked()
            assertEquals(SettingsEffect.OpenBatteryOptimizationSettings, viewModel.effects.first())

            currentStatus = BatteryOptimizationStatus.EXEMPTED
            viewModel.onForegroundResume()
            assertEquals(BatteryOptimizationStatus.EXEMPTED, viewModel.uiState.value.batteryOptimizationStatus)

            viewModel.onBatteryOptimizationSettingsUnavailable()
            assertEquals(
                "Battery optimization settings are not available on this device.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun `SettingsBatteryExemptionCard renders status, OEM tabs, and triggers settings shortcut`() {
        var selectedSkin = OemSkin.XIAOMI
        var openSettingsClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SettingsBatteryExemptionCard(
                    status = BatteryOptimizationStatus.RESTRICTED,
                    selectedOemSkin = selectedSkin,
                    onSelectOemSkin = { selectedSkin = it },
                    onOpenBatteryOptimizationSettingsClick = { openSettingsClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.BATTERY_EXEMPTION_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.BATTERY_STATUS_BADGE).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.batteryOemOption(OemSkin.SAMSUNG)).performClick()
        assertEquals(OemSkin.SAMSUNG, selectedSkin)

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.BATTERY_OPEN_SETTINGS_BUTTON).performClick()
        assertEquals(1, openSettingsClicks)
    }

    @Test
    fun `CustomQuickRepliesStore persists add, edit, delete, reset, and validates edge cases`() =
        runTest {
            val dao = InMemoryAppMetadataDao()
            val store = CustomQuickRepliesStore(dao)

            // Defaults returned when key not set
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, store.getTemplates())
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, store.observeTemplates().first())

            // Add trimmed template
            val addResult = store.addTemplate("  I will text you later  ")
            assertTrue(addResult.isSuccess)
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES + "I will text you later", addResult.templates)
            assertEquals(addResult.templates, store.observeTemplates().first())

            // Reject empty and duplicate
            assertEquals(CustomQuickReplyValidationError.EMPTY, store.addTemplate("   ").error)
            assertEquals(
                CustomQuickReplyValidationError.DUPLICATE,
                store.addTemplate("i will text you later").error,
            )
            assertEquals(
                CustomQuickReplyValidationError.TOO_LONG,
                store.addTemplate("a".repeat(CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH + 1)).error,
            )

            // Edit template
            val editResult = store.updateTemplate(0, "On my way now!")
            assertTrue(editResult.isSuccess)
            assertEquals("On my way now!", editResult.templates.first())
            assertEquals(CustomQuickReplyValidationError.EMPTY, store.updateTemplate(0, " ").error)
            assertEquals(
                CustomQuickReplyValidationError.DUPLICATE,
                store.updateTemplate(0, "I will text you later").error,
            )

            // Delete template
            val afterDelete = store.deleteTemplate(0)
            assertFalse(afterDelete.contains("On my way now!"))

            // Reset to defaults
            val reset = store.resetToDefaults()
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, reset)
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, store.observeTemplates().first())

            // Malformed JSON falls back to defaults safely
            dao.upsertValue(CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES, "{not-valid-json", 1L)
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, store.getTemplates())
        }

    @Test
    fun `SettingsViewModel and SettingsCustomQuickRepliesCard manage custom quick replies`() =
        runTest {
            val dao = InMemoryAppMetadataDao()
            val store = CustomQuickRepliesStore(dao)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val viewModel =
                createTestViewModel(
                    context = context,
                    testScheduler = testScheduler,
                    customQuickRepliesStore = store,
                )

            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, viewModel.uiState.value.quickReplyTemplates)

            viewModel.onAddQuickReply("Reached safely")
            assertTrue(
                viewModel.uiState.value.quickReplyTemplates
                    .contains("Reached safely"),
            )
            assertEquals(
                "Quick reply added.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )

            val lastIdx = viewModel.uiState.value.quickReplyTemplates.lastIndex
            viewModel.onEditQuickReply(lastIdx, "Reached home safely")
            assertEquals("Reached home safely", viewModel.uiState.value.quickReplyTemplates[lastIdx])
            assertEquals(
                "Quick reply updated.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )

            viewModel.onDeleteQuickReply(lastIdx)
            assertFalse(
                viewModel.uiState.value.quickReplyTemplates
                    .contains("Reached home safely"),
            )
            assertEquals(
                "Quick reply deleted.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )

            viewModel.onResetQuickRepliesToDefaults()
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, viewModel.uiState.value.quickReplyTemplates)
            assertEquals(
                "Quick replies reset to defaults.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun `SettingsViewModel maps empty, duplicate, and too long quick reply errors for add and edit`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val viewModel =
                createTestViewModel(
                    context = context,
                    testScheduler = testScheduler,
                    customQuickRepliesStore = CustomQuickRepliesStore(InMemoryAppMetadataDao()),
                )

            val emptyMessage = context.getString(R.string.settings_status_quick_reply_empty)
            viewModel.onAddQuickReply("   ")
            val emptyAddEvent = requireNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(emptyMessage, emptyAddEvent.message)
            viewModel.onEditQuickReply(index = 0, newText = " \t ")
            val emptyEditEvent = requireNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(emptyMessage, emptyEditEvent.message)
            assertTrue(emptyEditEvent.id != emptyAddEvent.id)

            val duplicateMessage = context.getString(R.string.settings_status_quick_reply_duplicate)
            val templates = viewModel.uiState.value.quickReplyTemplates
            viewModel.onAddQuickReply(templates[0].uppercase())
            val duplicateAddEvent = requireNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(duplicateMessage, duplicateAddEvent.message)
            viewModel.onEditQuickReply(index = 0, newText = templates[1].lowercase())
            val duplicateEditEvent = requireNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(duplicateMessage, duplicateEditEvent.message)
            assertTrue(duplicateEditEvent.id != duplicateAddEvent.id)

            val tooLongMessage =
                context.getString(
                    R.string.settings_status_quick_reply_too_long_format,
                    CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH,
                )
            val oversizedText = "x".repeat(CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH + 1)
            viewModel.onAddQuickReply(oversizedText)
            val tooLongAddEvent = requireNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(tooLongMessage, tooLongAddEvent.message)
            viewModel.onEditQuickReply(index = 0, newText = oversizedText)
            val tooLongEditEvent = requireNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(tooLongMessage, tooLongEditEvent.message)
            assertTrue(tooLongEditEvent.id != tooLongAddEvent.id)
        }

    @Test
    fun `SettingsViewModel maps limit reached and preserves snackbar on invalid index for quick replies`() =
        runTest {
            val dao = InMemoryAppMetadataDao()
            val store = CustomQuickRepliesStore(dao)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val viewModel =
                createTestViewModel(
                    context = context,
                    testScheduler = testScheduler,
                    customQuickRepliesStore = store,
                )

            // INVALID_INDEX when no snackbar exists leaves snackbarEvent null
            val initialTemplates = viewModel.uiState.value.quickReplyTemplates
            viewModel.onEditQuickReply(index = -1, newText = "Valid text")
            assertEquals(initialTemplates, viewModel.uiState.value.quickReplyTemplates)
            assertNull(viewModel.uiState.value.snackbarEvent)

            // LIMIT_REACHED: add at max capacity
            var suffix = 1
            while (viewModel.uiState.value.quickReplyTemplates.size < CustomQuickRepliesStore.MAX_TEMPLATES_COUNT) {
                viewModel.onAddQuickReply("Extra template $suffix")
                suffix++
            }
            assertEquals(CustomQuickRepliesStore.MAX_TEMPLATES_COUNT, viewModel.uiState.value.quickReplyTemplates.size)

            val limitMessage =
                context.getString(
                    R.string.settings_status_quick_reply_limit_reached_format,
                    CustomQuickRepliesStore.MAX_TEMPLATES_COUNT,
                )
            viewModel.onAddQuickReply("One beyond limit")
            assertEquals(
                limitMessage,
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
            assertEquals(CustomQuickRepliesStore.MAX_TEMPLATES_COUNT, viewModel.uiState.value.quickReplyTemplates.size)

            // INVALID_INDEX when a snackbar already exists preserves current.snackbarEvent without emitting a new one
            val priorSnackbar = viewModel.uiState.value.snackbarEvent
            val fullTemplates = viewModel.uiState.value.quickReplyTemplates
            viewModel.onEditQuickReply(index = 999, newText = "Out of bounds update")
            assertEquals(priorSnackbar, viewModel.uiState.value.snackbarEvent)
            assertEquals(fullTemplates, viewModel.uiState.value.quickReplyTemplates)
        }

    @Test
    fun `SettingsCustomQuickRepliesCard UI adds, edits, deletes, and resets templates`() {
        val added = mutableListOf<String>()
        val edited = mutableListOf<Pair<Int, String>>()
        val deleted = mutableListOf<Int>()
        var resetCount = 0

        composeRule.setContent {
            MySmsTheme {
                SettingsCustomQuickRepliesCard(
                    templates = listOf("On my way", "Call you back"),
                    onAddQuickReply = { added += it },
                    onEditQuickReply = { index, text -> edited += index to text },
                    onDeleteQuickReply = { deleted += it },
                    onResetQuickRepliesToDefaults = { resetCount++ },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_MANAGE_BUTTON).performClick()

        // Add dialog validates empty & duplicate before saving
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_SAVE_BUTTON).performClick()
        composeRule.onNodeWithText("Enter quick reply text before saving.").assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).performTextInput("on my way")
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_SAVE_BUTTON).performClick()
        composeRule.onNodeWithText("This quick reply already exists.").assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).performTextInput("Running late")
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_SAVE_BUTTON).performClick()
        assertEquals(listOf("Running late"), added)

        // Edit first item
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.quickReplyEditButton(0)).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).performTextInput("Almost there")
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_SAVE_BUTTON).performClick()
        assertEquals(listOf(0 to "Almost there"), edited)

        // Delete second item and reset (guarded by confirmation dialogs)
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.quickReplyDeleteButton(1)).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_BUTTON).performClick()
        assertEquals(listOf(1), deleted)

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_BUTTON).performClick()
        assertEquals(1, resetCount)
    }

    private fun createTestViewModel(
        context: Context,
        testScheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        customFolderDao: com.mysmsapp.privatesms.core.database.CustomFolderDao? = null,
        batteryOptimizationChecker: BatteryOptimizationChecker? = null,
        customQuickRepliesStore: CustomQuickRepliesStore? = null,
    ): SettingsViewModel {
        val onboarding =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboarding,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboarding, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 1)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            customFolderDao = customFolderDao,
            batteryOptimizationChecker = batteryOptimizationChecker,
            customQuickRepliesStore = customQuickRepliesStore,
        )
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }
}
