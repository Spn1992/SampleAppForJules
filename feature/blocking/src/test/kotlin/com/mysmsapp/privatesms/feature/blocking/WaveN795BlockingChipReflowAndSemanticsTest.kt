package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN795BlockingChipReflowAndSemanticsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun blockRulesHeaderSection_wrapsAllFilterChipsAt320dpAnd200PercentFontScale() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BlockRulesHeaderSection(
                        state =
                            BlockingUiState(
                                contentState = BlockingContentState.Populated(emptyList()),
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertAllWrappedWithinRoot(
            listOf(
                "blocking_protection_summary_bar",
                "blocking_rule_kind_filter_chip",
            ),
        )
    }

    @Test
    fun quarantineSearchAndFilterBar_wrapsChipsAndExposesRadioRoleInsideSelectableGroup() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    QuarantineSearchAndFilterBar(
                        searchQuery = "",
                        onSearchQueryChange = {},
                        selectedReasonFilter = QuarantineReasonFilter.ALL,
                        onSelectReasonFilter = {},
                        showEmptyQuarantineAction = true,
                        isFilteredScope = false,
                        onEmptyQuarantineClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val groupTag = "blocking_quarantine_reason_filter_row"
        composeRule
            .onNodeWithTag(groupTag)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val tags = QuarantineReasonFilter.entries.map { "blocking_quarantine_filter_${it.name.lowercase()}" }
        tags.forEach { tag ->
            composeRule
                .onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag(groupTag)))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
        assertAllWrappedWithinRoot(tags)
    }

    private fun assertAllWrappedWithinRoot(tags: List<String>) {
        composeRule.onNodeWithTag(tags.last()).performScrollTo()
        composeRule.waitForIdle()
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val chipBounds =
            tags.map { tag ->
                val node =
                    composeRule
                        .onNodeWithTag(tag)
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                node.fetchSemanticsNode().boundsInRoot
            }
        chipBounds.forEachIndexed { index, bounds ->
            assertTrue(
                "Chip ${tags[index]} exceeded horizontal bounds ($bounds vs $rootBounds)",
                bounds.left >= rootBounds.left - 1f && bounds.right <= rootBounds.right + 1f,
            )
        }
        assertTrue(
            "Expected multi-row wrapping at 320dp / 2.0f fontScale",
            chipBounds.maxOf { it.top } >= chipBounds.minOf { it.bottom } - 1f,
        )
    }
}
