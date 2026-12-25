package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h892dp-xxhdpi")
class WaveN604BlockingDiscardGuardsAndPlainCopyTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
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

    @Test
    fun overlayState_addRuleTracksBaselineAndDetectsPatternOrKindEdits() {
        val cleanDefault = BlockingOverlayState.AddRule()
        assertFalse(cleanDefault.hasUnsavedChanges)

        val cleanPrefilled =
            BlockingOverlayState.AddRule(
                draftRuleType = BlockRuleType.HEADER,
                draftPattern = "VM-SPAMCO-P",
                draftRuleKind = BlockingRuleKind.HEADER,
                initialKind = BlockingRuleKind.HEADER,
                initialPattern = "VM-SPAMCO-P",
            )
        assertFalse(cleanPrefilled.hasUnsavedChanges)

        val editedPattern = cleanPrefilled.copy(draftPattern = "VM-SPAMCO-Q")
        assertTrue(editedPattern.hasUnsavedChanges)

        val changedKind = cleanPrefilled.copy(draftRuleKind = BlockingRuleKind.KEYWORD)
        assertTrue(changedKind.hasUnsavedChanges)

        val reverted = editedPattern.copy(draftPattern = "VM-SPAMCO-P")
        assertFalse(reverted.hasUnsavedChanges)
    }

    @Test
    fun overlayState_report1909TracksPrefilledBaselineAndDetectsEdits() {
        val baseline =
            Report1909Draft(
                senderAddress = "VM-SPAMCO",
                messageExcerpt = "Instant loan approved today",
            )
        val cleanPrefilled =
            BlockingOverlayState.Report1909(
                draft = baseline,
                initialDraft = baseline,
            )
        assertFalse(cleanPrefilled.hasUnsavedChanges)

        val editedSender =
            cleanPrefilled.copy(
                draft = baseline.copy(senderAddress = "VM-OTHER"),
            )
        assertTrue(editedSender.hasUnsavedChanges)

        val editedExcerpt =
            cleanPrefilled.copy(
                draft = baseline.copy(messageExcerpt = "Updated complaint details"),
            )
        assertTrue(editedExcerpt.hasUnsavedChanges)

        val reverted = editedExcerpt.copy(draft = baseline)
        assertFalse(reverted.hasUnsavedChanges)
    }

    @Test
    fun addBlockRuleOverlay_cleanDismissesImmediatelyWithoutDiscardDialog() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleKind = BlockingRuleKind.SENDER,
                                    draftPattern = "",
                                    initialKind = BlockingRuleKind.SENDER,
                                    initialPattern = "",
                                ),
                        ),
                    onDismissAddRule = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("add_block_rule_cancel").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("add_block_rule_discard_dialog").assertDoesNotExist()
    }

    @Test
    fun addBlockRuleOverlay_dirtyDismissShowsDialog_keepEditingRetainsDraft_discardClosesSheet() {
        var dismissCount = 0
        val previewState = samplePreviewMatches()
        var overlay by mutableStateOf<BlockingOverlayState>(
            BlockingOverlayState.AddRule(
                draftRuleKind = BlockingRuleKind.SENDER,
                draftPattern = "",
                initialKind = BlockingRuleKind.SENDER,
                initialPattern = "",
                previewState = previewState,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(contentState = BlockingContentState.Empty, activeOverlay = overlay),
                    onDraftPatternChanged = { updated ->
                        overlay = (overlay as BlockingOverlayState.AddRule).copy(draftPattern = updated)
                    },
                    onDismissAddRule = {
                        dismissCount++
                        overlay = BlockingOverlayState.None
                    },
                )
            }
        }

        composeRule.onNodeWithTag("add_block_rule_input").performTextInput("+919876543210")
        composeRule.onNodeWithTag("add_block_rule_cancel").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("add_block_rule_discard_dialog").assertIsDisplayed()

        composeRule.onNodeWithTag("add_block_rule_discard_keep_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_block_rule_discard_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("add_block_rule_overlay").assertIsDisplayed()
        assertEquals("+919876543210", (overlay as BlockingOverlayState.AddRule).draftPattern)
        assertEquals(previewState, (overlay as BlockingOverlayState.AddRule).previewState)

        composeRule.onNodeWithTag("add_block_rule_overlay").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_block_rule_discard_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("add_block_rule_discard_confirm_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("add_block_rule_discard_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("add_block_rule_overlay").assertDoesNotExist()
    }

    @Test
    fun report1909Overlay_unmodifiedPrefilledDismissesImmediately() {
        var dismissCount = 0
        val prefilled =
            Report1909Draft(
                senderAddress = "VM-SPAMCO",
                messageExcerpt = "Instant loan approved today",
            )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft = prefilled,
                                    initialDraft = prefilled,
                                ),
                        ),
                    onDismissReport1909 = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("report_1909_cancel_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("report_1909_discard_dialog").assertDoesNotExist()
    }

    @Test
    fun report1909Overlay_editedDraftGuardsDismiss_keepEditingRetainsDraft_discardClosesSheet() {
        var dismissCount = 0
        val prefilled =
            Report1909Draft(
                senderAddress = "VM-SPAMCO",
                messageExcerpt = "Instant loan",
            )
        var overlay by mutableStateOf<BlockingOverlayState>(
            BlockingOverlayState.Report1909(
                draft = prefilled,
                initialDraft = prefilled,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay = overlay,
                        ),
                    onUpdateReport1909Excerpt = { updated ->
                        val active = overlay as BlockingOverlayState.Report1909
                        overlay = active.copy(draft = active.draft.copy(messageExcerpt = updated))
                    },
                    onDismissReport1909 = {
                        dismissCount++
                        overlay = BlockingOverlayState.None
                    },
                )
            }
        }

        composeRule.onNodeWithTag("report_1909_excerpt_input").performTextInput(" scam link")
        composeRule.waitForIdle()

        // Cancel triggers discard confirmation
        composeRule.onNodeWithTag("report_1909_cancel_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("report_1909_discard_dialog").assertIsDisplayed()

        // Keep editing closes dialog and retains edited excerpt
        composeRule.onNodeWithTag("report_1909_discard_keep_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("report_1909_discard_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_overlay").assertIsDisplayed()
        assertTrue((overlay as BlockingOverlayState.Report1909).draft.messageExcerpt.contains("scam link"))

        // Escape triggers discard confirmation and Discard closes both
        composeRule.onNodeWithTag("report_1909_overlay").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("report_1909_discard_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_discard_confirm_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("report_1909_discard_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_overlay").assertDoesNotExist()
    }

    @Test
    fun report1909Overlay_whileSubmittingRemainsNonDismissibleWithoutDiscardDialog() {
        var dismissCount = 0
        val prefilled =
            Report1909Draft(
                senderAddress = "VM-SPAMCO",
                messageExcerpt = "Instant loan",
            )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft = prefilled.copy(messageExcerpt = "Instant loan edited"),
                                    initialDraft = prefilled,
                                    isSubmitting = true,
                                ),
                        ),
                    onDismissReport1909 = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("report_1909_cancel_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("report_1909_overlay").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("report_1909_discard_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_overlay").assertIsDisplayed()
    }

    @Test
    fun patternCopy_usesPlainLanguageWithoutRegexJargon_andPreservesStorageAndValidation() {
        assertEquals("REGEX", BlockingRuleKind.REGEX.storageType)
        assertEquals("Advanced pattern", BlockingRuleKind.REGEX.fallbackDisplayLabel)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val stringsToVerify =
            listOf(
                context.getString(R.string.blocking_rule_type_regex),
                context.getString(R.string.blocking_placeholder_regex),
                context.getString(R.string.blocking_hint_regex),
                context.getString(R.string.blocking_error_regex_too_long),
                context.getString(R.string.blocking_error_regex_unsafe),
                context.getString(R.string.blocking_error_regex_syntax),
            )
        val forbiddenTerms = listOf("regex", "regular expression", "nested quantifiers", "backreferences", "lookarounds")
        stringsToVerify.forEach { copy ->
            forbiddenTerms.forEach { jargon ->
                assertFalse("Expected plain copy without '$jargon', got: $copy", copy.lowercase().contains(jargon))
            }
        }

        val unsafeResult =
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.REGEX, "(a+)+")
                as ExtendedRuleValidationResult.Invalid
        val syntaxResult =
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.REGEX, "[unclosed")
                as ExtendedRuleValidationResult.Invalid
        val tooLongResult =
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.REGEX, "a".repeat(121))
                as ExtendedRuleValidationResult.Invalid

        listOf(unsafeResult.message, syntaxResult.message, tooLongResult.message).forEach { msg ->
            forbiddenTerms.forEach { jargon ->
                assertFalse("Expected plain fallback without '$jargon', got: $msg", msg.lowercase().contains(jargon))
            }
        }
    }

    @Test
    fun addBlockRuleOverlay_displaysPlainLanguagePatternLabelAndError() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unsafeResult =
            ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.REGEX, "(a+)+")
                as ExtendedRuleValidationResult.Invalid

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleKind = BlockingRuleKind.REGEX,
                                    draftPattern = "(a+)+",
                                    draftError = unsafeResult.message,
                                    draftErrorRes = unsafeResult.messageRes,
                                ),
                        ),
                )
            }
        }

        composeRule
            .onNodeWithTag("draft_rule_type_REGEX")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Advanced pattern")
        composeRule
            .onNodeWithTag("add_block_rule_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains(context.getString(R.string.blocking_error_regex_unsafe))
    }

    private fun samplePreviewMatches(): DraftRulePreviewState.Matches =
        DraftRulePreviewState.Matches(
            totalMatchCount = 1,
            scannedMessageCount = 5,
            legitimateMatchCount = 0,
            sampleMessages =
                listOf(
                    DraftRulePreviewMessage(
                        smsId = "sms:1",
                        senderAddress = "+919876543210",
                        bodyPreview = "Urgent loan offer",
                        timestampEpochMillis = 1_000L,
                        category = SmsCategory.PROMOTIONS.name,
                    ),
                ),
        )
}
