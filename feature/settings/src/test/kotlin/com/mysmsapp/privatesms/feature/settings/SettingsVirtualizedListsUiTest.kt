package com.mysmsapp.privatesms.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsVirtualizedListsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun testInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

    private fun largeSmartSortingUiState(): SettingsUiState =
        SettingsUiState(
            installSource = testInstallSource(),
            savedMoveRules =
                List(200) { index ->
                    SavedMoveRuleSummary(
                        ruleId = "move_$index",
                        sender = "Sender $index",
                        scope = RuleScope.SIMILAR_MESSAGES,
                        destinationCategory = SmsCategory.TRANSACTIONS,
                        customFolderName = null,
                    )
                },
            savedKeywordRules =
                List(200) { index ->
                    SavedKeywordRuleSummary(
                        ruleId = "kw_$index",
                        keyword = "keyword_$index",
                        matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                        destinationCategory = SmsCategory.PERSONAL,
                        isEnabled = index % 2 == 0,
                    )
                },
            customFolders = List(50) { index -> CustomFolderSummary(folderId = "folder_$index", displayName = "Folder $index") },
        )

    @Test
    fun smartSortingRulesSubScreen_lazilyComposesLargeRuleAndFolderLists() {
        var toggledKeywordRuleId: String? = null
        var deletedMoveRuleId: String? = null
        var movedFolder: Pair<String, Boolean>? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = largeSmartSortingUiState(),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onDeleteMoveRule = { deletedMoveRuleId = it },
                    onToggleKeywordRuleEnabled = { ruleId, _ -> toggledKeywordRuleId = ruleId },
                    onMoveCustomFolder = { folderId, moveUp -> movedFolder = folderId to moveUp },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("move_0")).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("move_199")).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch("kw_199")).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.moveFolderUpButton("folder_49")).assertDoesNotExist()

        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("move_0")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("move_0", deletedMoveRuleId)

        val listNode = composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST)
        listNode.performScrollToNode(hasTestTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch("kw_199")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch("kw_199")).assertIsDisplayed().performClick()
        assertEquals("kw_199", toggledKeywordRuleId)

        listNode.performScrollToNode(hasTestTag(SettingsTestTags.moveFolderUpButton("folder_49")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.moveFolderUpButton("folder_49")).assertIsDisplayed().performClick()
        assertEquals("folder_49" to true, movedFolder)
    }

    @Test
    fun promoOptOutsSubScreen_lazilyComposesLargeSenderListAndPreservesSectionTag() {
        val records =
            List(200) { index ->
                PromoOptOutRecord(
                    normalizedSenderKey = "sender_$index",
                    rawSender = "BRAND-$index",
                    mode = if (index % 2 == 0) PromoOptOutMode.STOP_SMS_SENT else PromoOptOutMode.LOCAL_PROMO_MUTE,
                    optedOutAtEpochMillis = 1_700_000_000_000L + index * 1_000L,
                )
            }
        var reenabledSender: String? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = testInstallSource(),
                            promoOptOutRecords = records,
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onClearPromoOptOut = { reenabledSender = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_PROMO_OPT_OUTS).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.SECTION).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST).assertIsDisplayed()

        // First sender is composed; sender_199 is off-screen and not composed until scrolled.
        composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.senderRow("sender_0")).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsPromoOptOutsTestTags.senderRow("sender_199")).assertDoesNotExist()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST)
            .performScrollToNode(hasTestTag(SettingsPromoOptOutsTestTags.reenableButton("sender_199")))
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsPromoOptOutsTestTags.reenableButton("sender_199"))
            .assertIsDisplayed()
            .performClick()
        assertEquals("BRAND-199", reenabledSender)
    }

    @Test
    fun cachedPromoOptOutDateFormatter_reusesInstancePerLocale() {
        val usFirst = cachedPromoOptOutDateFormatter(Locale.US)
        val usSecond = cachedPromoOptOutDateFormatter(Locale.US)
        val fr = cachedPromoOptOutDateFormatter(Locale.FRANCE)

        assertSame(usFirst, usSecond)
        assertNotSame(usFirst, fr)
    }
}
