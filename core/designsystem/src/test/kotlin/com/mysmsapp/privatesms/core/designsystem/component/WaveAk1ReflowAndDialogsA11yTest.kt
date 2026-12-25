package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.mysmsapp.privatesms.core.model.OemSkin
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
    fun destructiveActionConfirmDialog_rendersExtraContentAndPreservesTalkBackSemanticsAt200PercentScale() {
        var confirmed = false
        var dismissed = false
        var extraActionClicked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    DestructiveActionConfirmDialog(
                        title = "Remove quarantined messages?",
                        impactSummary = "2 messages will be moved to the Recycle Bin.",
                        confirmLabel = "Move 2 to Recycle Bin",
                        onConfirm = { confirmed = true },
                        onDismiss = { dismissed = true },
                        extraContent = {
                            PrivateSmsOutlinedButton(
                                onClick = { extraActionClicked = true },
                                modifier = Modifier.testTag("destructive_dialog_extra_action"),
                            ) {
                                Text("Delete permanently…")
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Remove quarantined messages?")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("2 messages will be moved to the Recycle Bin.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("destructive_dialog_extra_action")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Move 2 to Recycle Bin: Remove quarantined messages?"),
                ),
            ).performClick()
        composeRule
            .onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(extraActionClicked)
        assertTrue(confirmed)
        assertTrue(dismissed)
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

    @Test
    fun accessibleStatusBanner_reflowsTrailingContentAt320dpAnd200PercentScale() {
        var clicked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        AccessibleStatusBanner(
                            message = "Default SMS access is required to send messages.",
                            severity = AccessibleStatusBannerSeverity.Warning,
                            liveRegionMode = LiveRegionMode.Polite,
                            trailingContent = {
                                TextButton(
                                    onClick = { clicked = true },
                                    modifier = Modifier.testTag("banner_trailing_action"),
                                ) {
                                    Text("Enable")
                                }
                            },
                            modifier = Modifier.testTag("narrow_banner"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("narrow_banner").assertIsDisplayed()
        composeRule
            .onNodeWithText("Default SMS access is required to send messages.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("banner_trailing_action").assertIsDisplayed().performClick()
        assertTrue(clicked)
    }

    @Test
    fun accessibleStatusBanner_keepsTrailingInlineAt326dpDefaultScale_andStacksBelow300dpOrAt200PercentScale() {
        val messageText = "Google Drive sign-in expires in 2 days."
        var bannerWidthDp by mutableStateOf(326.dp)
        var bannerFontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = bannerFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(bannerWidthDp)) {
                        AccessibleStatusBanner(
                            message = messageText,
                            severity = AccessibleStatusBannerSeverity.Warning,
                            trailingContent = {
                                TextButton(onClick = {}, modifier = Modifier.testTag("threshold_trailing_action")) {
                                    Text("Reconnect")
                                }
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        fun messageBounds() = composeRule.onNodeWithText(messageText, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        fun trailingBounds() =
            composeRule.onNodeWithTag("threshold_trailing_action", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        // Standard 390dp phone inside padded card (~326dp) at 1.0f fontScale: trailing stays inline.
        val inlineMsg = messageBounds()
        val inlineTrailing = trailingBounds()
        assertTrue(
            "Expected inline trailing at 326.dp/1.0f (trailing=$inlineTrailing, message=$inlineMsg)",
            inlineTrailing.left >= inlineMsg.right && inlineTrailing.top < inlineMsg.bottom,
        )

        // WCAG 320dp screen with 16dp horizontal padding (288dp inner width) at 1.0f fontScale: stacks below.
        bannerWidthDp = 288.dp
        composeRule.waitForIdle()
        val narrowMsg = messageBounds()
        val narrowTrailing = trailingBounds()
        assertTrue(
            "Expected stacked trailing at 288.dp (< 300.dp) (trailing=$narrowTrailing, message=$narrowMsg)",
            narrowTrailing.top >= narrowMsg.bottom,
        )

        // 326dp width at 2.0f fontScale: stacks below.
        bannerWidthDp = 326.dp
        bannerFontScale = 2.0f
        composeRule.waitForIdle()
        val scaledMsg = messageBounds()
        val scaledTrailing = trailingBounds()
        assertTrue(
            "Expected stacked trailing at fontScale 2.0f (trailing=$scaledTrailing, message=$scaledMsg)",
            scaledTrailing.top >= scaledMsg.bottom,
        )
    }

    @Test
    fun signaturePreviewRow_andSelectionTopBar_reflowCleanlyAt320dpAnd200PercentScale() {
        var disabledClicked = false
        var deleteClicked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    androidx.compose.foundation.layout.Column(modifier = Modifier.width(320.dp)) {
                        PrivateSmsSelectionTopBar(
                            selectedCount = 12,
                            onCloseSelection = {},
                            actions = {
                                IconButton(
                                    onClick = { deleteClicked = true },
                                    modifier = Modifier.testTag("selection_delete_btn"),
                                ) {
                                    Icon(imageVector = Icons.Outlined.Delete, contentDescription = "Delete")
                                }
                            },
                        )
                        SignaturePreviewRow(
                            previewText = "Sent from MySMSApp on my personal phone",
                            disableActionLabel = "Hide",
                            previewTestTag = "sig_preview_row",
                            disableButtonTestTag = "sig_hide_btn",
                            onDisableSignatureClick = { disabledClicked = true },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("12 selected").assertIsDisplayed()
        composeRule.onNodeWithTag("selection_delete_btn").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sig_preview_row").assertIsDisplayed()
        composeRule
            .onNodeWithTag("sig_hide_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(deleteClicked)
        assertTrue(disabledClicked)
    }

    @Test
    fun unlockGuideOemToggle_exposesStateDescriptionAndPlainLanguageLabel() {
        composeRule.setContent {
            var expanded by remember { mutableStateOf(false) }
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    RestrictedSettingsUnlockChecklistContent(
                        appName = "MySMSApp",
                        phase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
                        selectedOemSkin = OemSkin.PIXEL,
                        isOemGuideExpanded = expanded,
                        statusAnnouncement = null,
                        onToggleOemGuide = { expanded = !expanded },
                        onSelectOemSkin = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val toggle = composeRule.onNodeWithTag(UnlockGuideTestTags.OEM_TOGGLE_BUTTON)
        toggle
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        composeRule.onNodeWithText("Steps for your phone", substring = true).assertIsDisplayed()

        toggle.performClick()
        composeRule.waitForIdle()

        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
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
