package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class MoveMessageChipFlowReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun moveMessageSheet_destinationChipsWrapWithin320dpAtDefaultAnd200PercentScale() {
        var fontScale by mutableStateOf(1.0f)
        var selectedDestination by mutableStateOf(SmsCategory.TRANSACTIONS)
        val decision = sampleClassificationDecision()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("move_sheet_container")) {
                        MoveMessageBottomSheetContent(
                            senderDisplay = "HDFCBK",
                            decision = decision,
                            selectedDestination = selectedDestination,
                            selectedScope = RuleScope.SIMILAR_MESSAGES,
                            onWhyCardClick = {},
                            onSelectDestination = { selectedDestination = it },
                            onSelectScope = {},
                            onPrimaryMoveClick = {},
                            onJustThisMessageClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertDestinationChipsWrapped("320dp/1.0x")

        fontScale = 2.0f
        composeRule.waitForIdle()
        assertDestinationChipsWrapped("320dp/2.0x")

        val selectableGroups =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
        assertTrue("Expected selectableGroup for destination chips and scope cards", selectableGroups.size >= 2)

        composeRule.onNodeWithTag("dest_chip_CUSTOM_FOLDER").performClick()
        assertEquals(SmsCategory.CUSTOM_FOLDER, selectedDestination)
    }

    private fun assertDestinationChipsWrapped(caseLabel: String) {
        val container = composeRule.onNodeWithTag("move_sheet_container").fetchSemanticsNode().boundsInRoot
        val tags =
            listOf(
                "dest_chip_TRANSACTIONS",
                "dest_chip_PROMOTIONS",
                "dest_chip_PERSONAL",
                "dest_chip_CUSTOM_FOLDER",
            )
        val boundsList =
            tags.map { tag ->
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            }
        boundsList.forEachIndexed { index, bounds ->
            assertTrue(
                "Expected ${tags[index]} within 320dp container ($bounds vs $container) at $caseLabel",
                bounds.left >= container.left - 1f && bounds.right <= container.right + 1f,
            )
        }
        val minBottom = boundsList.minOf { it.bottom }
        val maxTop = boundsList.maxOf { it.top }
        assertTrue("Expected destination chips to wrap onto multiple lines at $caseLabel", maxTop >= minBottom - 1f)
    }

    private fun sampleClassificationDecision(): ClassificationDecision {
        val header = TraiHeaderParser.parse("AX-HDFCBK-S")
        return ClassificationDecision(
            messageId = "msg-reflow-1",
            category = SmsCategory.TRANSACTIONS,
            labels = emptySet(),
            transactionScore = 0.9,
            promotionScore = 0.1,
            confidence = 0.9,
            traiHeader = header,
            normalizedTemplateHash = "tpl-reflow-1",
            winningRuleId = "rule-txn",
            rulePackVersion = "1.0",
            whyIsThisHere =
                WhyIsThisHereInfo(
                    traiSuffix = header.suffix,
                    traiSignalSummary = "Service header detected",
                    traiPriorWeight = 0.6,
                    winningRuleId = "rule-txn",
                    winningSignalSummary = "Bank debit alert detected",
                    compactCardSummary = "Bank debit alert detected",
                    passbookNote = "",
                ),
        )
    }
}
