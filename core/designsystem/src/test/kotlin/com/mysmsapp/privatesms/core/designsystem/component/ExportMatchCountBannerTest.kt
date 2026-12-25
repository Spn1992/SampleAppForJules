package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ExportMatchCountBannerTest {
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
    fun countingState_exposesSinglePoliteLiveRegionWithMergedTextAndDecorativeSpinner() {
        val countingText = "Counting matching messages…"
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ExportMatchCountBanner(
                    matchedMessageCount = null,
                    isCountingMatches = true,
                    countingText = countingText,
                    zeroMatchText = "No messages match this date range.",
                    matchCountText = "",
                    loadingTestTag = LOADING_TAG,
                    zeroMatchTestTag = ZERO_MATCH_TAG,
                    matchCountTestTag = MATCH_COUNT_TAG,
                )
            }
        }
        composeRule.waitForIdle()

        val mergedNode =
            composeRule
                .onNodeWithTag(LOADING_TAG)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        assertEquals(listOf(countingText), mergedNode.config[SemanticsProperties.Text].map { it.text })
        assertNull(
            "Counting banner must not duplicate countingText via ContentDescription",
            mergedNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val unmergedRoot =
            composeRule
                .onNodeWithTag(LOADING_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
        val descendants = collectDescendants(unmergedRoot)
        assertTrue(
            "Spinner and descendants must not declare a nested LiveRegion",
            descendants.none { it.config.getOrNull(SemanticsProperties.LiveRegion) != null },
        )
        assertTrue(
            "Spinner and descendants must not declare a duplicate ContentDescription",
            descendants.none { it.config.getOrNull(SemanticsProperties.ContentDescription) != null },
        )

        composeRule.onNodeWithTag(ZERO_MATCH_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(MATCH_COUNT_TAG).assertDoesNotExist()
    }

    @Test
    fun zeroMatchState_mergesWarningTextIntoSinglePoliteLiveRegionWithDecorativeIcon() {
        val zeroMatchText = "No messages match this date range. Choose another range to export."
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ExportMatchCountBanner(
                    matchedMessageCount = 0,
                    isCountingMatches = false,
                    countingText = "Counting matching messages…",
                    zeroMatchText = zeroMatchText,
                    matchCountText = "",
                    loadingTestTag = LOADING_TAG,
                    zeroMatchTestTag = ZERO_MATCH_TAG,
                    matchCountTestTag = MATCH_COUNT_TAG,
                )
            }
        }
        composeRule.waitForIdle()

        val mergedNode =
            composeRule
                .onNodeWithTag(ZERO_MATCH_TAG)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        assertEquals(listOf(zeroMatchText), mergedNode.config[SemanticsProperties.Text].map { it.text })
        assertNull(
            "Warning icon must remain decorative with no ContentDescription",
            mergedNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val unmergedRoot =
            composeRule
                .onNodeWithTag(ZERO_MATCH_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
        val descendants = collectDescendants(unmergedRoot)
        assertTrue(
            "Zero-match banner descendants must not declare a nested LiveRegion",
            descendants.none { it.config.getOrNull(SemanticsProperties.LiveRegion) != null },
        )
        assertTrue(
            "Zero-match warning icon must remain decorative",
            descendants.none { it.config.getOrNull(SemanticsProperties.ContentDescription) != null },
        )

        composeRule.onNodeWithTag(LOADING_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(MATCH_COUNT_TAG).assertDoesNotExist()
    }

    @Test
    fun positiveMatchCountState_exposesPoliteLiveRegionWithMatchCountText() {
        val matchCountText = "7 messages match"
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ExportMatchCountBanner(
                    matchedMessageCount = 7,
                    isCountingMatches = false,
                    countingText = "Counting matching messages…",
                    zeroMatchText = "No messages match this date range.",
                    matchCountText = matchCountText,
                    loadingTestTag = LOADING_TAG,
                    zeroMatchTestTag = ZERO_MATCH_TAG,
                    matchCountTestTag = MATCH_COUNT_TAG,
                )
            }
        }
        composeRule.waitForIdle()

        val mergedNode =
            composeRule
                .onNodeWithTag(MATCH_COUNT_TAG)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        assertEquals(listOf(matchCountText), mergedNode.config[SemanticsProperties.Text].map { it.text })
        composeRule.onNodeWithTag(LOADING_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(ZERO_MATCH_TAG).assertDoesNotExist()
    }

    @Test
    fun idleStateWithNullCount_rendersNoBannerNodes() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ExportMatchCountBanner(
                    matchedMessageCount = null,
                    isCountingMatches = false,
                    countingText = "Counting matching messages…",
                    zeroMatchText = "No messages match this date range.",
                    matchCountText = "",
                    loadingTestTag = LOADING_TAG,
                    zeroMatchTestTag = ZERO_MATCH_TAG,
                    matchCountTestTag = MATCH_COUNT_TAG,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(LOADING_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(ZERO_MATCH_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(MATCH_COUNT_TAG).assertDoesNotExist()
    }

    @Test
    fun rendersAllBannerStatesCleanly() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ExportMatchCountBanner(
                        matchedMessageCount = null,
                        isCountingMatches = true,
                        countingText = "Counting matching messages…",
                        zeroMatchText = "No messages match this date range.",
                        matchCountText = "",
                        loadingTestTag = LOADING_TAG,
                    )
                    ExportMatchCountBanner(
                        matchedMessageCount = 0,
                        isCountingMatches = false,
                        countingText = "Counting matching messages…",
                        zeroMatchText = "No messages match this date range. Choose another range to export.",
                        matchCountText = "",
                        zeroMatchTestTag = ZERO_MATCH_TAG,
                    )
                    ExportMatchCountBanner(
                        matchedMessageCount = 7,
                        isCountingMatches = false,
                        countingText = "Counting matching messages…",
                        zeroMatchText = "No messages match this date range.",
                        matchCountText = "7 messages match",
                        matchCountTestTag = MATCH_COUNT_TAG,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(LOADING_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(ZERO_MATCH_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(MATCH_COUNT_TAG).assertIsDisplayed()

        val screenshotFile = File("/tmp/export_match_count_banner_states.png")
        saveRootScreenshot(screenshotFile)
        assertTrue("Banner states screenshot must be non-empty", screenshotFile.exists() && screenshotFile.length() > 1024)
    }

    @Test
    fun defaultStringsAndTags_coverIdleCountingAndZeroMatchStates() {
        var counting by mutableStateOf(false)
        var count by mutableStateOf<Int?>(null)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ExportMatchCountBanner(
                    matchedMessageCount = count,
                    isCountingMatches = counting,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ExportMatchCountBannerTestTags.LOADING).assertDoesNotExist()
        composeRule.onNodeWithTag(ExportMatchCountBannerTestTags.ZERO_MATCH).assertDoesNotExist()
        composeRule.onNodeWithTag(ExportMatchCountBannerTestTags.MATCH_COUNT).assertDoesNotExist()

        composeRule.runOnIdle { counting = true }
        composeRule.waitForIdle()
        val countingNode =
            composeRule
                .onNodeWithTag(ExportMatchCountBannerTestTags.LOADING)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(
            listOf("Checking matching messages…"),
            countingNode.config[SemanticsProperties.Text].map { it.text },
        )

        composeRule.runOnIdle {
            counting = false
            count = 0
        }
        composeRule.waitForIdle()
        val zeroMatchNode =
            composeRule
                .onNodeWithTag(ExportMatchCountBannerTestTags.ZERO_MATCH)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(
            listOf("No messages match this date range. Choose a wider range to export."),
            zeroMatchNode.config[SemanticsProperties.Text].map { it.text },
        )
    }

    @Test
    fun defaultStringsAndTags_formatSingularAndPluralMatchCounts() {
        var count by mutableStateOf<Int?>(1)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ExportMatchCountBanner(
                    matchedMessageCount = count,
                    isCountingMatches = false,
                )
            }
        }
        composeRule.waitForIdle()
        val singularNode =
            composeRule
                .onNodeWithTag(ExportMatchCountBannerTestTags.MATCH_COUNT)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(listOf("1 message matches"), singularNode.config[SemanticsProperties.Text].map { it.text })

        composeRule.runOnIdle { count = 7 }
        composeRule.waitForIdle()
        val pluralNode =
            composeRule
                .onNodeWithTag(ExportMatchCountBannerTestTags.MATCH_COUNT)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(listOf("7 messages match"), pluralNode.config[SemanticsProperties.Text].map { it.text })
    }

    private fun collectDescendants(node: SemanticsNode): List<SemanticsNode> =
        node.children.flatMap { child -> listOf(child) + collectDescendants(child) }

    private fun saveRootScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }

    private companion object {
        const val LOADING_TAG = "export_banner_loading"
        const val ZERO_MATCH_TAG = "export_banner_zero_match"
        const val MATCH_COUNT_TAG = "export_banner_match_count"
    }
}
