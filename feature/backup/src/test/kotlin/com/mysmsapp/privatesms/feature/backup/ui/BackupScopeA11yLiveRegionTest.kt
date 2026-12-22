package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import org.junit.Assert.assertEquals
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
class BackupScopeA11yLiveRegionTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun preBackupEstimateSection_calculatingWithoutEstimate_announcesOnceViaAccessibleProgressIndicator() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val calculatingLabel = app.getString(R.string.backup_estimate_calculating)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                PreBackupEstimateSection(
                    estimate = null,
                    isCalculating = true,
                    hasError = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupScopeTestTags.ESTIMATE_LOADING)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(calculatingLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val calculatingTextNode =
            composeRule
                .onNodeWithText(calculatingLabel)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(
            "Calculating fallback text must not duplicate LiveRegion alongside AccessibleProgressIndicator",
            calculatingTextNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun preBackupEstimateSection_recalculatingWithExistingEstimate_exposesAccessibleSpinnerLabel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val calculatingLabel = app.getString(R.string.backup_estimate_calculating)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                PreBackupEstimateSection(
                    estimate =
                        BackupPreEstimate(
                            smsCount = 12,
                            mmsCount = 2,
                            mmsAttachmentCount = 1,
                            estimatedAttachmentBytes = 4_096L,
                            estimatedTotalArchiveBytes = 16_384L,
                            availableStorageBytes = 1_048_576L,
                            isLowStorageWarning = false,
                        ),
                    isCalculating = true,
                    hasError = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupScopeTestTags.ESTIMATE_LOADING)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(calculatingLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun preBackupEstimateSection_hasErrorFallback_exposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                PreBackupEstimateSection(
                    estimate = null,
                    isCalculating = false,
                    hasError = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupScopeTestTags.ESTIMATE_UNAVAILABLE_TEXT)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun backupConversationPickerSheet_loadingState_exposesMergedPoliteLiveRegionWithoutDuplicateLabel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val loadingLabel = app.getString(R.string.backup_scope_conversation_loading)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupConversationPickerSheet(
                    conversations = emptyList(),
                    selectedThreadIds = emptySet(),
                    searchQuery = "",
                    isLoading = true,
                    onUpdateSearchQuery = {},
                    onApplySelection = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val mergedLoadingNode =
            composeRule
                .onNodeWithText(loadingLabel)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        val mergedTexts =
            mergedLoadingNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals(listOf(loadingLabel), mergedTexts)
        val mergedDescriptions =
            mergedLoadingNode
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertTrue(
            "Inline spinner inside merged loading Row must remain decorative, got: $mergedDescriptions",
            mergedDescriptions.isEmpty(),
        )
    }

    @Test
    fun backupConversationPickerSheet_emptyState_exposesPoliteLiveRegion() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val emptyLabel = app.getString(R.string.backup_scope_conversation_empty)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupConversationPickerSheet(
                    conversations = emptyList(),
                    selectedThreadIds = emptySet(),
                    searchQuery = "no-match",
                    isLoading = false,
                    onUpdateSearchQuery = {},
                    onApplySelection = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(emptyLabel)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun SemanticsNode.collectDescendants(): List<SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
