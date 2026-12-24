package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN488RemindersLoadingLiveRegionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun remindersLoadingState_exposesPoliteMergedLiveRegionWithoutDuplicateSpeech() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val expectedLabel = app.getString(R.string.reminders_loading)

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(isLoading = true),
                )
            }
        }
        composeRule.waitForIdle()

        val loadingNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.LOADING_STATE)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        assertTrue(
            "Loading state should merge descendants for single TalkBack focus",
            loadingNode.config.isMergingSemanticsOfDescendants,
        )
        val mergedTexts =
            loadingNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals(listOf(expectedLabel), mergedTexts)
        assertNull(
            "Inner spinner semantics should be cleared so loadingLabel is not announced twice",
            loadingNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }
}
