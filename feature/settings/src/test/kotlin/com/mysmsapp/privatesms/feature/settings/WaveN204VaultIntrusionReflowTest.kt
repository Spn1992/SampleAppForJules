package com.mysmsapp.privatesms.feature.settings

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
class WaveN204VaultIntrusionReflowTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val sampleEntry = PinIntrusionAuditEntry(1_700_000_004_000L, PinIntrusionSurface.FINANCE)
    private val sampleTimestamp = "Nov 14, 2023 10:16 AM"

    private fun assertTextWrapsWithoutEllipsis(
        node: SemanticsNodeInteraction,
        label: String,
    ) {
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action for $label", action != null)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult for $label", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertTrue("Expected $label to allow multi-line wrapping", layout.layoutInput.maxLines > 1)
        assertFalse("Expected $label not to use TextOverflow.Ellipsis", layout.layoutInput.overflow == TextOverflow.Ellipsis)
        val lastLine = (layout.lineCount - 1).coerceAtLeast(0)
        assertFalse("Expected $label not to ellipsize on line $lastLine", layout.isLineEllipsized(lastLine))
    }

    @Test
    fun vaultIntrusionHistoryCard_wrapsLabelAndTimestampAt320dpAnd200PercentWithoutOverlapOrClipping() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        VaultIntrusionHistoryCardSection(
                            isAuthenticated = true,
                            entries = listOf(sampleEntry),
                            onClearHistory = {},
                            formatTimestamp = { sampleTimestamp },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val cardBounds =
            composeRule
                .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD)
                .fetchSemanticsNode()
                .boundsInRoot
        val entryNode = composeRule.onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}0")
        entryNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Finance Passbook", substring = true)
            .assertContentDescriptionContains(sampleTimestamp, substring = true)

        val labelNode = composeRule.onNodeWithText("Finance Passbook", useUnmergedTree = true).assertIsDisplayed()
        val timeNode = composeRule.onNodeWithText(sampleTimestamp, useUnmergedTree = true).assertIsDisplayed()
        assertTextWrapsWithoutEllipsis(labelNode, "surfaceLabel")
        assertTextWrapsWithoutEllipsis(timeNode, "formattedTime")

        val labelBounds = labelNode.fetchSemanticsNode().boundsInRoot
        val timeBounds = timeNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected surfaceLabel within card bounds", labelBounds.right <= cardBounds.right + 1f)
        assertTrue("Expected formattedTime within card bounds", timeBounds.right <= cardBounds.right + 1f)
        assertTrue(
            "Expected formattedTime wrapped cleanly below surfaceLabel without overlap",
            timeBounds.top >= labelBounds.bottom - 1f,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h1180dp-xxhdpi")
    fun vaultIntrusionHistoryCard_placesLabelAndTimestampSideBySideAt412dpAnd100Percent() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(412.dp)) {
                    VaultIntrusionHistoryCardSection(
                        isAuthenticated = true,
                        entries = listOf(sampleEntry),
                        onClearHistory = {},
                        formatTimestamp = { sampleTimestamp },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val labelBounds =
            composeRule
                .onNodeWithText("Finance Passbook", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val timeBounds =
            composeRule
                .onNodeWithText(sampleTimestamp, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Expected formattedTime to the right of surfaceLabel on 412dp", timeBounds.left >= labelBounds.right - 1f)
        assertTrue(
            "Expected surfaceLabel and formattedTime on the same row on 412dp",
            timeBounds.top < labelBounds.bottom && labelBounds.top < timeBounds.bottom,
        )
    }
}
