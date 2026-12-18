package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAr4ComposeFixesTest {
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
    val composeRule = createComposeRule()

    @Test
    fun simpleCharacterConverter_normalizesSmartPunctuationAndDiacriticsToGsm7() {
        val original = "“Café” — naïve résumé… it’s €5"
        assertTrue(SimpleCharacterConverter.hasConvertibleNonGsm7Chars(original))
        val converted = SimpleCharacterConverter.convert(original)
        assertEquals("\"Café\" - naive résumé... it's €5", converted)
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate(converted)),
        )
        assertFalse(SimpleCharacterConverter.hasConvertibleNonGsm7Chars("Plain GSM-7 message"))
    }

    @Test
    fun resolveSmsSegmentWarningLevel_distinguishesNormalMultipartAndUcs2() {
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("")),
        )
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("Hello world")),
        )
        assertEquals(
            SmsSegmentWarningLevel.MULTIPART,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("A".repeat(170))),
        )
        assertEquals(
            SmsSegmentWarningLevel.UCS2,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("Hello \u201Cworld\u201D")),
        )
    }

    @Test
    fun mergePersistedPerSimSignatures_respectsInMemoryOverrides() {
        val merged =
            mergePersistedPerSimSignatures(
                current = mapOf(1 to "In-memory SIM 1"),
                persisted = mapOf(1 to "Persisted SIM 1", 2 to "Persisted SIM 2", 3 to "Persisted SIM 3"),
                overriddenSubscriptionIds = setOf(2),
            )
        assertEquals(mapOf(1 to "In-memory SIM 1", 3 to "Persisted SIM 3"), merged)
    }

    @Test
    fun sharedSchedulePresetValidator_rejectsPastCustomTimestampAndAcceptsFuture() {
        val now = 1_700_000_000_000L
        val futureState =
            SharedSchedulePresetValidator.selectPreset(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                currentCustomEpochMillis = null,
                nowEpochMillis = now,
            )
        assertNull(futureState.validationError)

        val pastState =
            SharedSchedulePresetValidator.adjustCustomSchedule(
                currentCustomEpochMillis = now + 60_000L,
                deltaDays = -1L,
                deltaMinutes = 0L,
                nowEpochMillis = now,
            )
        assertNotNull(pastState.validationError)
        assertEquals(ScheduleSendPreset.CUSTOM, pastState.selectedPreset)
    }

    @Test
    fun loadMmsAttachmentsStrict_blocksSendWhenAnyAttachmentIsUnreadable() {
        val goodUri = "content://media/external/images/media/1"
        val badUri = "content://media/external/images/media/2"
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? =
                    if (uri.toString() == goodUri) {
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = byteArrayOf(1, 2, 3),
                            filename = "good.jpg",
                        )
                    } else {
                        null
                    }
            }
        val attachments =
            listOf(
                DraftMmsAttachment(
                    uri = goodUri,
                    displayName = "good.jpg",
                    contentType = "image/jpeg",
                    sizeBytes = 3L,
                ),
                DraftMmsAttachment(
                    uri = badUri,
                    displayName = "missing.jpg",
                    contentType = "image/jpeg",
                    sizeBytes = 10L,
                ),
            )

        val result = loadMmsAttachmentsStrict(attachments, loader)
        assertTrue(result is StrictMmsAttachmentLoadResult.Unreadable)
        val unreadable = result as StrictMmsAttachmentLoadResult.Unreadable
        assertEquals(listOf("missing.jpg"), unreadable.unreadableAttachments.map { it.displayName })
        assertTrue(unreadable.formatErrorMessage().contains("missing.jpg"))
    }

    @Test
    fun composeScreen_exposesQuickReplyToggleableStateAndSimpleCharactersChip() {
        var toggledSimpleChars: Boolean? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = { toggledSimpleChars = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("compose_quick_reply_toggle_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule
            .onNodeWithTag("compose_quick_reply_toggle_button")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule
            .onNodeWithTag("compose_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("UCS-2", substring = true)

        composeRule
            .onNodeWithTag("compose_simple_chars_toggle")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, toggledSimpleChars)
    }

    @Test
    fun composeScreen_switchesSegmentCounterToGsm7WhenSimpleCharactersEnabled() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("compose_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("GSM-7", substring = true)
    }
}
