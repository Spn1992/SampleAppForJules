package com.mysmsapp.privatesms.core.designsystem.component

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveI1SheetsA11yTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<android.app.Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
                assertEquals(
                    ComponentActivity::class.java.name,
                    app.packageManager.getActivityInfo(ComponentName(app, ComponentActivity::class.java), 0).name,
                )
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun scheduleSendBottomSheet_presetRowsExposeRadioButtonRoleSelectedStateAndSelectableGroup() {
        composeRule.setContent {
            var selected by remember { mutableStateOf(ScheduleSendPreset.LATER_TODAY) }
            MySmsTheme {
                ScheduleSendBottomSheet(
                    selectedPreset = selected,
                    customScheduledEpochMillis = null,
                    simAndPartSummary = "SIM 1 · 1 SMS part",
                    canScheduleExactAlarms = true,
                    onSelectPreset = { selected = it },
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmClick = {},
                    onCancelClick = {},
                )
            }
        }

        val groupNodes =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
        assertTrue("ScheduleSendBottomSheet presets must be wrapped in selectableGroup()", groupNodes.isNotEmpty())

        val tags = ScheduleSendSheetTestTags.Default
        listOf(tags.presetLaterToday, tags.presetTomorrowMorning, tags.presetCustom).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        composeRule.onNodeWithTag(tags.presetLaterToday).assertIsSelected()
        composeRule.onNodeWithTag(tags.presetTomorrowMorning).assertIsNotSelected()

        composeRule.onNodeWithTag(tags.presetTomorrowMorning).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(tags.presetTomorrowMorning).assertIsSelected()
        composeRule.onNodeWithTag(tags.presetLaterToday).assertIsNotSelected()
    }

    @Test
    fun scheduleSendBottomSheet_isScrollableAndHandlesBackPress() {
        var cancelled = false
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxWidth().height(260.dp)) {
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.CUSTOM,
                        customScheduledEpochMillis = 1_800_000_000_000L,
                        simAndPartSummary = "SIM 1 · 1 SMS part",
                        canScheduleExactAlarms = false,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> },
                        onConfirmClick = {},
                        onCancelClick = { cancelled = true },
                    )
                }
            }
        }

        val scrollableNodes = composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        assertTrue("ScheduleSendBottomSheet must be vertically scrollable", scrollableNodes.isNotEmpty())

        composeRule
            .onNodeWithTag(ScheduleSendSheetTestTags.Default.cancelButton)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertTrue("Back press must invoke onCancelClick", cancelled)
    }

    @Test
    fun scheduleSendBottomSheet_handleBackPressFalseDoesNotInterceptBackPress() {
        var cancelled = false
        var fallbackHandled = false
        composeRule.setContent {
            MySmsTheme {
                BackHandler(enabled = true) {
                    fallbackHandled = true
                }
                ScheduleSendBottomSheet(
                    selectedPreset = ScheduleSendPreset.LATER_TODAY,
                    customScheduledEpochMillis = null,
                    simAndPartSummary = "SIM 1 · 1 SMS part",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmClick = {},
                    onCancelClick = { cancelled = true },
                    handleBackPress = false,
                )
            }
        }

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse("Disabled back handler must not invoke onCancelClick", cancelled)
        assertTrue("Back press must fall through when handleBackPress is false", fallbackHandled)
    }

    @Test
    fun sharedVaultPinSheet_isScrollableAndHandlesBackPress() {
        var closed = false
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxWidth().height(280.dp)) {
                    SharedVaultPinSheet(
                        isPinConfigured = true,
                        remainingThrottleSeconds = 0L,
                        errorMessage = null,
                        isBusy = false,
                        onClose = { closed = true },
                        onRequestBiometricUnlock = {},
                        onRequestDeviceLockRecovery = {},
                        onSubmitPinForUnlock = {},
                        onConfigureNewPin = {},
                    )
                }
            }
        }

        val scrollableNodes = composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        assertTrue("SharedVaultPinSheet must be vertically scrollable by default", scrollableNodes.isNotEmpty())

        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertTrue("Back press must close SharedVaultPinSheet", closed)
    }

    @Test
    fun sharedVaultPinSheet_handleBackPressFalseDoesNotInterceptBackPress() {
        var closed = false
        var fallbackHandled = false
        composeRule.setContent {
            MySmsTheme {
                BackHandler(enabled = true) {
                    fallbackHandled = true
                }
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = { closed = true },
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                    handleBackPress = false,
                )
            }
        }

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse("Disabled back handler must not close SharedVaultPinSheet", closed)
        assertTrue("Back press must fall through when handleBackPress is false", fallbackHandled)
    }

    @Test
    fun sheets_renderWithoutCrashingInsideOuterVerticalScrollColumn() {
        composeRule.setContent {
            MySmsTheme {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                ) {
                    SharedVaultPinSheet(
                        isPinConfigured = true,
                        remainingThrottleSeconds = 0L,
                        errorMessage = null,
                        isBusy = false,
                        onClose = {},
                        onRequestBiometricUnlock = {},
                        onRequestDeviceLockRecovery = {},
                        onSubmitPinForUnlock = {},
                        onConfigureNewPin = {},
                    )
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.LATER_TODAY,
                        customScheduledEpochMillis = null,
                        simAndPartSummary = "SIM 1 · 1 SMS part",
                        canScheduleExactAlarms = true,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> },
                        onConfirmClick = {},
                        onCancelClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.sheet).performScrollTo().assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun scheduleSendModalBottomSheet_rendersInDialogAndDismissesOnEscape() {
        var cancelled = false
        composeRule.setContent {
            MySmsTheme {
                ScheduleSendModalBottomSheet(
                    selectedPreset = ScheduleSendPreset.LATER_TODAY,
                    customScheduledEpochMillis = null,
                    simAndPartSummary = "SIM 1 · 1 SMS part",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmClick = {},
                    onCancelClick = { cancelled = true },
                    modalTestTag = "schedule_modal_host",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag(ScheduleSendSheetTestTags.Default.sheet) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        composeRule.onNodeWithTag("schedule_modal_host").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertTrue("Escape must dismiss ScheduleSendModalBottomSheet", cancelled)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun sharedVaultPinModalSheet_enforcesFlagSecureAndDismissesOnEscape() {
        var closed = false
        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinModalSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = { closed = true },
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                    securePolicy = SecureFlagPolicy.SecureOn,
                    modalTestTag = "vault_pin_modal_host",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNode(hasTestTag("vault_pin_dots") and hasAnyAncestor(isDialog())).assertIsDisplayed()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Expected active dialog for SharedVaultPinModalSheet", dialog)
        val flags = dialog.window?.attributes?.flags ?: 0
        assertTrue(
            "Expected FLAG_SECURE on SharedVaultPinModalSheet window",
            (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )

        composeRule.onNodeWithTag("vault_pin_modal_host").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertTrue("Escape must dismiss SharedVaultPinModalSheet", closed)
    }

    @Test
    fun scheduleSendTimeCalculator_usesSystemDefaultLocaleDynamically() {
        val originalLocale = Locale.getDefault()
        val utc = ZoneId.of("UTC")
        val epochMillis = ZonedDateTime.of(2026, 2, 11, 18, 30, 0, 0, utc).toInstant().toEpochMilli()
        try {
            Locale.setDefault(Locale.US)
            val usFormatted = ScheduleSendTimeCalculator.formatDateTime(epochMillis, utc)
            val expectedUs =
                Instant
                    .ofEpochMilli(epochMillis)
                    .atZone(utc)
                    .format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US))
            assertEquals(expectedUs, usFormatted)

            Locale.setDefault(Locale.FRANCE)
            val frFormatted = ScheduleSendTimeCalculator.formatDateTime(epochMillis, utc)
            val expectedFr =
                Instant
                    .ofEpochMilli(epochMillis)
                    .atZone(utc)
                    .format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.FRANCE))
            assertEquals(expectedFr, frFormatted)
            assertNotEquals(usFormatted, frFormatted)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun sheets_resolveLocalizedResourcesByDefault() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.CUSTOM,
                        customScheduledEpochMillis = 1_800_000_000_000L,
                        simAndPartSummary = "SIM 1 · 1 SMS part",
                        canScheduleExactAlarms = true,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> },
                        onConfirmClick = {},
                        onCancelClick = {},
                    )
                    SharedVaultPinSheet(
                        isPinConfigured = false,
                        remainingThrottleSeconds = 0L,
                        errorMessage = null,
                        isBusy = false,
                        isBiometricAvailable = false,
                        onClose = {},
                        onRequestBiometricUnlock = {},
                        onRequestDeviceLockRecovery = {},
                        onSubmitPinForUnlock = {},
                        onConfigureNewPin = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.schedule_send_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.schedule_send_pick_date_time))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.schedule_send_exact_timing_enabled))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.vault_pin_title_create))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.vault_pin_submit_continue))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
