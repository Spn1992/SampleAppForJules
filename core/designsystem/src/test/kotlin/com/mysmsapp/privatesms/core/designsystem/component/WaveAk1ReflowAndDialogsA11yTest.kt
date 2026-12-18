package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w640dp-h360dp-land-xxhdpi")
class WaveAk1ReflowAndDialogsA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privateSmsAlertDialog_scrollsLongBody_wrapsThreeActions_andMarksTitleAsHeadingAt200PercentScale() {
        var confirmClicked = false
        var dismissClicked = false
        var neutralClicked = false
        val longBody =
            List(20) { index ->
                "Line ${index + 1}: This action permanently removes archived messages from local encrypted storage."
            }.joinToString("\n")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    PrivateSmsAlertDialog(
                        onDismissRequest = {},
                        title = "Confirm permanent archive deletion",
                        text = { Text(text = longBody) },
                        confirmButton = {
                            TextButton(onClick = { confirmClicked = true }, modifier = Modifier.testTag("dialog_confirm")) {
                                Text("Delete all")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { dismissClicked = true }, modifier = Modifier.testTag("dialog_dismiss")) {
                                Text("Cancel")
                            }
                        },
                        neutralButton = {
                            TextButton(onClick = { neutralClicked = true }, modifier = Modifier.testTag("dialog_neutral")) {
                                Text("Export first")
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Confirm permanent archive deletion")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        listOf("dialog_confirm", "dialog_dismiss", "dialog_neutral").forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        assertTrue(confirmClicked && dismissClicked && neutralClicked)
    }

    @Test
    fun destructiveActionConfirmDialog_exposesTitleHeadingAndActionsAt200PercentScale() {
        var confirmed = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    DestructiveActionConfirmDialog(
                        title = "Delete conversation?",
                        impactSummary = "This removes all messages in this thread from your device.",
                        confirmLabel = "Delete",
                        onConfirm = { confirmed = true },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Delete conversation?")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(confirmed)
    }

    @Test
    fun simPermissionRationaleDialog_exposesTitleHeadingAndAllowActionAt200PercentScale() {
        var simAllowed = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    SimPermissionRationaleDialog(
                        onConfirm = { simAllowed = true },
                        onDismiss = {},
                        dialogTestTag = "sim_permission_dialog",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Choose which SIM sends your SMS")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Allow")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(simAllowed)
    }

    @Test
    fun sharedVaultPinSheet_keypadDigitsAreAccessibleAndClickableAt200PercentScaleLandscape() {
        var submittedPin = ""

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    SharedVaultPinSheet(
                        isPinConfigured = true,
                        remainingThrottleSeconds = 0L,
                        errorMessage = null,
                        isBusy = false,
                        onClose = {},
                        onRequestBiometricUnlock = {},
                        onRequestDeviceLockRecovery = {},
                        onSubmitPinForUnlock = { submittedPin = it.concatToString() },
                        onConfigureNewPin = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        (1..4).forEach { digit ->
            val keyNode = composeRule.onNodeWithTag("vault_pin_key_$digit")
            keyNode.performScrollTo()
            keyNode.assertHasClickAction()
            keyNode.assertHeightIsAtLeast(56.dp)
            keyNode.performClick()
        }
        composeRule
            .onNodeWithTag("vault_pin_key_0")
            .performScrollTo()
            .assertHasClickAction()
            .assertHeightIsAtLeast(56.dp)
        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .performScrollTo()
            .assertHasClickAction()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("1234", submittedPin)
    }

    @Test
    fun scheduleSendBottomSheet_customButtonsWrapWithoutClippingAndMeet48dpAt200PercentScaleLandscape() {
        var adjustCount = 0
        var confirmed = false
        val tags = ScheduleSendSheetTestTags.Default

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.CUSTOM,
                        customScheduledEpochMillis = 1_760_000_000_000L,
                        simAndPartSummary = "SIM 1 · 1 SMS",
                        canScheduleExactAlarms = true,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> adjustCount += 1 },
                        onConfirmClick = { confirmed = true },
                        onCancelClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val adjustTags =
            listOf(
                tags.customMinusDay,
                tags.customPlusDay,
                tags.customMinus15Min,
                tags.customPlusHour,
            )
        adjustTags.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        composeRule
            .onNodeWithTag(tags.confirmButton)
            .performScrollTo()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(4, adjustCount)
        assertTrue("Expected confirm callback to fire", confirmed)
    }

    @Test
    fun scheduleSendBottomSheet_interactiveLabeledControlsComplyWithWcag253LabelInName() {
        val tags = ScheduleSendSheetTestTags.Default

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendBottomSheet(
                    selectedPreset = ScheduleSendPreset.CUSTOM,
                    customScheduledEpochMillis = 1_760_000_000_000L,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmClick = {},
                    onCancelClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val expectedOffsets =
            mapOf(
                tags.customMinusDay to ("-1 Day" to "-1 Day, subtract one day"),
                tags.customPlusDay to ("+1 Day" to "+1 Day, add one day"),
                tags.customMinus15Min to ("-15m" to "-15m, subtract fifteen minutes"),
                tags.customPlusHour to ("+1 Hr" to "+1 Hr, add one hour"),
            )
        expectedOffsets.forEach { (tag, expected) ->
            val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            val visibleLabel =
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    ?.joinToString(" ") { it.text }
                    .orEmpty()
            val accessibleName =
                node.config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    ?.joinToString(" ")
                    .orEmpty()
            assertEquals("Visible label mismatch for $tag", expected.first, visibleLabel)
            assertEquals("Accessible name mismatch for $tag", expected.second, accessibleName)
        }

        val interactiveNodes =
            composeRule
                .onAllNodes(SemanticsMatcher("clickable") { SemanticsActions.OnClick in it.config })
                .fetchSemanticsNodes()
        assertTrue("Expected interactive nodes in ScheduleSendBottomSheet", interactiveNodes.isNotEmpty())
        interactiveNodes.forEach(::assertNodeCompliesWithLabelInName)

        composeRule
            .onNodeWithTag(tags.exactAlarmNotice)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun accessibleStatusBanner_marksTitleAsHeadingAndReflowsActionsAt200PercentScaleLandscape() {
        var primaryClicked = false
        var secondaryClicked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    AccessibleStatusBanner(
                        message = "Review sender details before replying or tapping links in this conversation.",
                        severity = AccessibleStatusBannerSeverity.SecurityAlert,
                        title = "Security check required",
                        actionsContent = {
                            PrivateSmsOutlinedButton(
                                onClick = { primaryClicked = true },
                                modifier = Modifier.testTag("banner_action_primary"),
                            ) {
                                Text("Review sender")
                            }
                            PrivateSmsOutlinedButton(
                                onClick = { secondaryClicked = true },
                                modifier = Modifier.testTag("banner_action_secondary"),
                            ) {
                                Text("Report phishing")
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Security check required")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("banner_action_primary")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("banner_action_secondary")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(primaryClicked && secondaryClicked)
    }

    @Test
    fun accessibleStatePlaceholder_scrollsVerticallyInLandscapeAt200PercentFontScale() {
        var ctaClicked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    AccessibleStatePlaceholder(
                        kind = AccessibleStatePlaceholderKind.Empty,
                        message = "Messages you archive stay encrypted on this device and can be restored anytime.",
                        title = "No messages archived yet",
                        icon = Icons.Outlined.Info,
                        titleIsHeading = true,
                        modifier = Modifier.fillMaxSize(),
                        actionContent = {
                            PrivateSmsPrimaryButton(
                                onClick = { ctaClicked = true },
                                modifier = Modifier.testTag("placeholder_cta"),
                            ) {
                                Text("Explore inbox")
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("No messages archived yet")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("placeholder_cta")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(ctaClicked)
    }

    @Test
    fun lockedRebootReadyStrip_exposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                LockedRebootReadyStrip()
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduleStatusTestTags.DIRECT_BOOT_STRIP)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun assertNodeCompliesWithLabelInName(node: SemanticsNode) {
        val visibleTexts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                ?.map { it.text.trim().replace(Regex("\\s+"), " ") }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        val contentDescriptions =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.map { it.trim().replace(Regex("\\s+"), " ") }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        if (visibleTexts.isEmpty() || contentDescriptions.isEmpty()) return

        val accessibleName = contentDescriptions.joinToString(" ").lowercase()
        val primaryVisibleLabel = visibleTexts.first().lowercase()
        assertTrue(
            "WCAG 2.5.3 violation: accessible name '$accessibleName' must start with visible label '$primaryVisibleLabel'",
            accessibleName.startsWith(primaryVisibleLabel),
        )
        visibleTexts.forEach { label ->
            assertTrue(
                "WCAG 2.5.3 violation: accessible name '$accessibleName' must contain visible text '${label.lowercase()}'",
                accessibleName.contains(label.lowercase()),
            )
        }
    }
}
