package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.Locale
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN653InboxBannerLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun conversationUndoBanner_scopesLiveRegionToMessageAndKeepsButtonsSeparate() {
        var undoClicks = 0
        var dismissClicks = 0
        val action =
            ConversationUndoAction.BatchStar(
                messageIds = setOf("msg-1"),
                appliedStarred = true,
                summaryMessage = "1 message starred.",
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationUndoBanner(
                    action = action,
                    onUndo = { undoClicks += 1 },
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_undo_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("1 message starred.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_undo_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule
            .onNodeWithTag("conversation_undo_dismiss_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, undoClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun conversationSnoozeBanner_scopesLiveRegionToMessageAndKeepsUnsnoozeButtonSeparate() {
        var unsnoozeClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationSnoozeBanner(
                    snoozedUntilEpochMillis = 1_760_086_400_000L,
                    onUnsnooze = { unsnoozeClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_snooze_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Notifications snoozed until", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_unsnooze_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, unsnoozeClicks)
    }

    @Test
    @Config(sdk = [34], qualifiers = "fr-rFR-w390dp-h844dp-xxhdpi")
    fun conversationSnoozeBanner_formatsTimeUsingLocalLocaleAndRecomposesOnLocaleChange() {
        val snoozedUntilMs = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val expectedFr = formatScheduleTargetTime(epochMillis = snoozedUntilMs, locale = Locale.FRANCE)
        val expectedUs = formatScheduleTargetTime(epochMillis = snoozedUntilMs, locale = Locale.US)
        assertNotEquals(expectedFr, expectedUs)

        var overrideLocaleTag by mutableStateOf<String?>(null)
        composeRule.setContent {
            val activeLocaleList = overrideLocaleTag?.let(::ComposeLocaleList) ?: LocalProvidableLocaleList.current
            CompositionLocalProvider(LocalProvidableLocaleList provides activeLocaleList) {
                MySmsTheme {
                    ConversationSnoozeBanner(
                        snoozedUntilEpochMillis = snoozedUntilMs,
                        onUnsnooze = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedFr, substring = true).assertIsDisplayed()

        composeRule.runOnIdle { overrideLocaleTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedUs, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr, substring = true).assertDoesNotExist()
    }
}
