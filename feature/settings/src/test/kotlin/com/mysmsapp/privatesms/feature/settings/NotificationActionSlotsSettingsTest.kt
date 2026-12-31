package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationActionSlotsSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `SettingsExperiencePreferencesStore persists custom slots, mute duration, and resets to defaults`() =
        runBlocking {
            val store = SettingsExperiencePreferencesStore(db.appMetadataDao())

            val defaults = store.observePreferences().first().notificationActionSlots
            assertEquals(NotificationActionSlotsConfig.DEFAULT, defaults)

            val custom =
                NotificationActionSlotsConfig(
                    slot1 = NotificationActionSlotOption.REPLY,
                    slot2 = NotificationActionSlotOption.ARCHIVE,
                    slot3 = NotificationActionSlotOption.MUTE,
                    defaultMuteDuration = NotificationShadeMuteDuration.EIGHT_HOURS,
                )
            store.setNotificationActionSlots(custom)
            store.setNotificationShadeMuteDuration(NotificationShadeMuteDuration.EIGHT_HOURS)

            val persisted = store.observePreferences().first().notificationActionSlots
            assertEquals(custom, persisted)

            store.resetNotificationActionSlots()
            val reset = store.observePreferences().first().notificationActionSlots
            assertEquals(NotificationActionSlotsConfig.DEFAULT, reset)
        }

    @Test
    fun `SettingsNotificationActionSlotsSection renders preview, slot rows, picker sheet, and mute duration`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)
        var selectedDurationUpdate: NotificationShadeMuteDuration? = null
        var resetClicked = false

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = config,
                        onSelectSlotAction = { slotIndex, action ->
                            config = config.assignSlot(slotIndex, action).config
                        },
                        onSelectShadeMuteDuration = { duration ->
                            selectedDurationUpdate = duration
                            config = config.copy(defaultMuteDuration = duration)
                        },
                        onResetToDefaults = { resetClicked = true },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION)
            .performScrollTo()
            .assertIsDisplayed()

        assertDefaultPreviewAndSlotRows()
        assignMuteToSlotThreeAndVerifyMuteDuration()
        assertEquals(NotificationShadeMuteDuration.EIGHT_HOURS, selectedDurationUpdate)
        assertEquals(false, resetClicked)
    }

    private fun assignMuteToSlotThreeAndVerifyMuteDuration() {
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(2))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.DELETE))
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.MUTE))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.MUTE),
                useUnmergedTree = true,
            ).performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeMuteDurationOption(NotificationShadeMuteDuration.EIGHT_HOURS),
            ).performScrollTo()
            .performClick()
    }

    private fun assertDefaultPreviewAndSlotRows() {
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.MARK_AS_READ),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.DELETE),
                useUnmergedTree = true,
            ).assertIsDisplayed()

        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(0))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Reply", substring = true)
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(1))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Mark as read", substring = true)
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(2))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Delete", substring = true)
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET)
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeMuteDurationOption(NotificationShadeMuteDuration.ONE_HOUR),
            ).assertDoesNotExist()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun `Slot picker shows swap indicator for options on other slots and updates preview on swap`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = config,
                        onSelectSlotAction = { slotIndex, action ->
                            config = config.assignSlot(slotIndex, action).config
                        },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        // Tap Button 1 -> Mark as read (on Button 2) and Delete (on Button 3) show swap indicators.
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(0))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.MARK_AS_READ),
                useUnmergedTree = true,
            ).assertIsDisplayed()
            .assertTextContains("Button 2", substring = true)
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.DELETE),
                useUnmergedTree = true,
            ).assertIsDisplayed()
            .assertTextContains("Button 3", substring = true)
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertDoesNotExist()

        // Selecting Mark as read swaps Button 1 and Button 2 and updates the live preview.
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(0, NotificationActionSlotOption.MARK_AS_READ))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.MARK_AS_READ),
                useUnmergedTree = true,
            ).performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertIsDisplayed()
    }

    @Test
    fun `Live preview omits NONE slots and hides mute duration when Mute is cleared`() {
        val configWithNone =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.NONE,
                slot3 = NotificationActionSlotOption.ARCHIVE,
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = configWithNone,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.NONE),
                useUnmergedTree = true,
            ).assertDoesNotExist()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.ARCHIVE),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
            .assertDoesNotExist()
    }

    @Test
    fun `Preview card exposes polite live region, merged summary, and hides decorative dot`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = config,
                        onSelectSlotAction = { slotIndex, action ->
                            config = config.assignSlot(slotIndex, action).config
                        },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        val previewCard =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertContentDescriptionContains("Reply, Mark as read, Delete", substring = true)

        val mergedTexts =
            previewCard
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertFalse("Expected decorative middle dot to be excluded from merged preview text", mergedTexts.contains("·"))
        composeRule.onNodeWithText("·", useUnmergedTree = true).assertDoesNotExist()

        val hiddenNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertTrue("Expected decorative middle dot to be marked hidden from accessibility", hiddenNodes.isNotEmpty())

        config =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.NONE,
                slot2 = NotificationActionSlotOption.NONE,
                slot3 = NotificationActionSlotOption.NONE,
            )
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertContentDescriptionContains(
                context.getString(R.string.settings_notification_actions_preview_no_actions),
                substring = true,
            )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h1180dp-xxhdpi")
    fun `Slot rows render side by side without ellipsis clipping at 1_0x font scale`() {
        val config =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.MARK_AS_READ,
                slot2 = NotificationActionSlotOption.BLOCK_SENDER,
                slot3 = NotificationActionSlotOption.DELETE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(412.dp)) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsNotificationActionSlotsSection(
                            config = config,
                            onSelectSlotAction = { _, _ -> },
                            onSelectShadeMuteDuration = {},
                            onResetToDefaults = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val rowBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(1))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(52.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val slotLabelNode = composeRule.onNodeWithText("Button 2", useUnmergedTree = true).assertIsDisplayed()
        val actionLabelNode =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.Text,
                        listOf(AnnotatedString("Block sender")),
                    ),
                    useUnmergedTree = true,
                )
        val slotActionTextNode =
            actionLabelNode.fetchSemanticsNodes().first { node ->
                node.boundsInRoot.top >= rowBounds.top - 1f && node.boundsInRoot.bottom <= rowBounds.bottom + 1f
            }

        assertTextWrapsWithoutEllipsis(slotLabelNode, "Button 2 at 1.0x")
        val slotLabelBounds = slotLabelNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected action label to the right of slot label at 1.0x",
            slotActionTextNode.boundsInRoot.left >= slotLabelBounds.right - 1f,
        )
        assertTrue(
            "Expected slot label and action label on same row at 1.0x",
            slotActionTextNode.boundsInRoot.top < slotLabelBounds.bottom &&
                slotLabelBounds.top < slotActionTextNode.boundsInRoot.bottom,
        )
        assertNodeTextWrapsWithoutEllipsis(slotActionTextNode, "Block sender at 1.0x")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun `Slot rows stack cleanly without ellipsis clipping at 2_0x font scale`() {
        val config =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.MARK_AS_READ,
                slot2 = NotificationActionSlotOption.BLOCK_SENDER,
                slot3 = NotificationActionSlotOption.DELETE,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            SettingsNotificationActionSlotsSection(
                                config = config,
                                onSelectSlotAction = { _, _ -> },
                                onSelectShadeMuteDuration = {},
                                onResetToDefaults = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        listOf(
            Triple(0, "Button 1", "Mark as read"),
            Triple(1, "Button 2", "Block sender"),
        ).forEach { (slotIndex, slotLabelText, actionLabelText) ->
            assertStackedSlotRowAtLargeFontScale(slotIndex, slotLabelText, actionLabelText)
        }
    }

    private fun assertStackedSlotRowAtLargeFontScale(
        slotIndex: Int,
        slotLabelText: String,
        actionLabelText: String,
    ) {
        val rowBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(slotIndex))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(52.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        val slotLabelNode = composeRule.onNodeWithText(slotLabelText, useUnmergedTree = true).assertIsDisplayed()
        assertTextWrapsWithoutEllipsis(slotLabelNode, "$slotLabelText at 2.0x")

        val slotActionTextNode =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.Text,
                        listOf(AnnotatedString(actionLabelText)),
                    ),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
                .first { node ->
                    node.boundsInRoot.top >= rowBounds.top - 1f && node.boundsInRoot.bottom <= rowBounds.bottom + 1f
                }
        assertNodeTextWrapsWithoutEllipsis(slotActionTextNode, "$actionLabelText at 2.0x")

        val slotLabelBounds = slotLabelNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected $actionLabelText to stack below $slotLabelText at 2.0x",
            slotActionTextNode.boundsInRoot.top >= slotLabelBounds.bottom - 1f,
        )
        assertTrue(
            "Expected $actionLabelText to stay within row bounds at 2.0x",
            slotActionTextNode.boundsInRoot.right <= rowBounds.right + 1f,
        )
    }

    private fun assertTextWrapsWithoutEllipsis(
        node: SemanticsNodeInteraction,
        label: String,
    ) {
        assertNodeTextWrapsWithoutEllipsis(node.fetchSemanticsNode(), label)
    }

    private fun assertNodeTextWrapsWithoutEllipsis(
        node: SemanticsNode,
        label: String,
    ) {
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action for $label", action != null)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult for $label", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertTrue("Expected $label to allow multi-line wrapping", layout.layoutInput.maxLines > 1)
        assertFalse(
            "Expected $label not to use TextOverflow.Ellipsis",
            layout.layoutInput.overflow == TextOverflow.Ellipsis,
        )
        val lastLine = (layout.lineCount - 1).coerceAtLeast(0)
        assertFalse("Expected $label not to ellipsize on line $lastLine", layout.isLineEllipsized(lastLine))
    }

    @Test
    fun `Reset button is enabled when slots or mute duration differ from defaults`() {
        var resetClicked = false
        val customized =
            NotificationActionSlotsConfig.DEFAULT.assignSlot(2, NotificationActionSlotOption.MUTE).config

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = customized,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = { resetClicked = true },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(true, resetClicked)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `SettingsViewModel emits swap-specific snackbar on swap and single-slot snackbar otherwise`() =
        runTest {
            val viewModel = createSettingsViewModel(UnconfinedTestDispatcher(testScheduler))

            // Non-swap update: Button 3 -> Mute
            viewModel.onSelectNotificationActionSlot(2, NotificationActionSlotOption.MUTE)
            val nonSwapMessage =
                viewModel.uiState.value.snackbarEvent
                    ?.message
            assertNotNull(nonSwapMessage)
            assertEquals("Notification button 3 set to Mute.", nonSwapMessage)

            // Swap update: Button 1 (Reply) -> Mark as read (currently on Button 2)
            viewModel.onSelectNotificationActionSlot(0, NotificationActionSlotOption.MARK_AS_READ)
            val swapMessage =
                viewModel.uiState.value.snackbarEvent
                    ?.message
            assertNotNull(swapMessage)
            assertTrue(
                "Expected swap snackbar naming Button 1 and Button 2, got: $swapMessage",
                swapMessage!!.contains("Button 1") &&
                    swapMessage.contains("Mark as read") &&
                    swapMessage.contains("Button 2") &&
                    swapMessage.contains("Reply"),
            )
            assertEquals(
                listOf(
                    NotificationActionSlotOption.MARK_AS_READ,
                    NotificationActionSlotOption.REPLY,
                    NotificationActionSlotOption.MUTE,
                ),
                viewModel.uiState.value.notificationActionSlots.orderedSlots,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Snooze slot option renders in picker, updates preview without mute duration, and persists`() =
        runTest {
            var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)
            composeRule.setContent {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsNotificationActionSlotsSection(
                            config = config,
                            onSelectSlotAction = { slotIndex, action ->
                                config = config.assignSlot(slotIndex, action).config
                            },
                            onSelectShadeMuteDuration = {},
                            onResetToDefaults = {},
                        )
                    }
                }
            }

            composeRule
                .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(2))
                .performScrollTo()
                .performClick()
            composeRule
                .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.SNOOZE))
                .performScrollTo()
                .assertTextContains("Snooze", substring = true)
                .performClick()
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(
                    SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.SNOOZE),
                    useUnmergedTree = true,
                ).performScrollTo()
                .assertIsDisplayed()
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
                .assertDoesNotExist()

            val viewModel = createSettingsViewModel(UnconfinedTestDispatcher(testScheduler))
            viewModel.onSelectNotificationActionSlot(2, NotificationActionSlotOption.SNOOZE)
            assertEquals(
                "Notification button 3 set to Snooze.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
            val persisted = SettingsExperiencePreferencesStore(db.appMetadataDao()).observePreferences().first()
            assertEquals(NotificationActionSlotOption.SNOOZE, persisted.notificationActionSlots.slot3)
        }

    @Test
    fun `Preview card renders full text and masked OTP with actions for SHOW_FULL_PREVIEWS and HIDE_OTP_CODES`() {
        var privacyMode by mutableStateOf(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = NotificationActionSlotsConfig.DEFAULT,
                        previewPrivacyMode = privacyMode,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        // SHOW_FULL_PREVIEWS: full text, sender, configured actions, no paused notice
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PRIVACY_NOTICE)
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_sender), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_body), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertContentDescriptionContains("Full previews", substring = true)
            .assertContentDescriptionContains("Reply, Mark as read, Delete", substring = true)

        // HIDE_OTP_CODES: masked verification code, sender, configured actions, no paused notice
        privacyMode = NotificationPreviewPrivacyMode.HIDE_OTP_CODES
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PRIVACY_NOTICE)
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_body_hide_otp), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .assertContentDescriptionContains("Hide verification codes", substring = true)
            .assertContentDescriptionContains("Reply, Mark as read, Delete", substring = true)
    }

    @Test
    fun `Preview card hides actions and shows inline notice for SHOW_SENDER_ONLY while keeping slots editable`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = config,
                        previewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY,
                        onSelectSlotAction = { slotIndex, action ->
                            config = config.assignSlot(slotIndex, action).config
                        },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PRIVACY_NOTICE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Sender name only", substring = true)
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_sender), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_body_redacted), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertDoesNotExist()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertContentDescriptionContains("Sender name only", substring = true)
            .assertContentDescriptionContains(
                context.getString(R.string.settings_notification_actions_preview_actions_paused),
                substring = true,
            )

        // Slot rows remain enabled so users can still pre-configure saved slots
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(2))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.ARCHIVE))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(NotificationActionSlotOption.ARCHIVE, config.slot3)
    }

    @Test
    fun `Preview card renders generic alert with hidden actions and inline notice for HIDE_SENDER_AND_CONTENT`() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = NotificationActionSlotsConfig.DEFAULT,
                        previewPrivacyMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PRIVACY_NOTICE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Hide sender and content", substring = true)
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_sender_hidden), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_sender), useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_notification_actions_preview_body_redacted), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertDoesNotExist()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertContentDescriptionContains("Hide sender and content", substring = true)
            .assertContentDescriptionContains(
                context.getString(R.string.settings_notification_actions_preview_actions_paused),
                substring = true,
            )
    }

    private fun createSettingsViewModel(ioDispatcher: kotlinx.coroutines.CoroutineDispatcher): SettingsViewModel {
        val onboarding =
            object : OnboardingStateStore {
                private val state = MutableStateFlow(OnboardingCompletionState.Completed)
                override val completionState: StateFlow<OnboardingCompletionState> = state

                override fun completionStateSync(): OnboardingCompletionState = state.value

                override suspend fun markOnboardingCompleted() {
                    state.value = OnboardingCompletionState.Completed
                }
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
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
                ioDispatcher = ioDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 1)

                override fun detectOemSkin(): OemSkin = OemSkin.SAMSUNG
            }
        return SettingsViewModel(
            context = context,
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            settingsExperiencePreferencesStore = SettingsExperiencePreferencesStore(db.appMetadataDao()),
        )
    }
}
