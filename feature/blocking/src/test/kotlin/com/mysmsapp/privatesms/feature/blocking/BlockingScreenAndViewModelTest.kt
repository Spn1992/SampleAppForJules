package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockingScreenAndViewModelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun blockingScreen_rendersCarrierHonestyCopyAndAllUiStates() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Error("Failed to read rules"),
                        ),
                )
            }
        }
        composeRule.onNodeWithTag("blocking_protection_summary_bar").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("blocking_carrier_honesty_card").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_protection_sheet_close_btn").performScrollTo().performClick()
        composeRule.onNodeWithTag("blocking_error_state").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_retry_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun blockingScreen_rendersLoadingStateWithCarrierHonestyHeader() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Loading,
                        ),
                )
            }
        }
        composeRule.onNodeWithTag("blocking_loading_state").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_protection_summary_bar")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag("blocking_carrier_honesty_card").assertIsDisplayed()
    }

    @Test
    fun blockingScreen_rendersEmptyAndPopulatedRules() {
        val sampleRule =
            BlockRuleItem(
                ruleId = "r1",
                type = BlockRuleType.HEADER,
                pattern = "VM-SPAMCO-P",
                createdAtEpochMillis = 1_700_000_000_000L,
            )
        var removedId: String? = null
        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Populated(listOf(sampleRule)),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onRequestRemoveRule = { rule ->
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.ConfirmDeleteRule(rule))
                    },
                    onDismissRemoveRule = {
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                    onRemoveRule = {
                        removedId = it
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                )
            }
        }
        composeRule.onNodeWithTag("blocking_rules_list").assertIsDisplayed().performScrollToIndex(1)
        composeRule.onNodeWithText("VM-SPAMCO-P").assertIsDisplayed()
        composeRule.onNodeWithTag("remove_block_rule_r1").performClick()
        composeRule.onNodeWithTag("blocking_confirm_delete_rule_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_confirm_delete_rule_confirm")
            .assertContentDescriptionEquals("Remove rule: Remove block rule?")
            .performClick()
        assertEquals("r1", removedId)
    }

    @Test
    fun report1909ConfirmationOverlay_requiresExplicitConfirmBeforeDispatch() {
        var confirmed = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft =
                                        Report1909Draft(
                                            senderAddress = "VM-LOANSP-P",
                                            messageExcerpt = "Pre-approved instant loan",
                                        ),
                                ),
                        ),
                    onConfirmSendReport1909 = { confirmed = true },
                )
            }
        }
        composeRule.onNodeWithTag("report_1909_confirmation_card").assertIsDisplayed()
        composeRule.onNodeWithText("Confirm spam report to 1909").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_confirm_send_button").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun addBlockRuleOverlay_allowsEnteringPatternAndSaving() {
        var typed = ""
        var saved = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleType = BlockRuleType.KEYWORD,
                                    draftPattern = "",
                                ),
                        ),
                    onDraftPatternChanged = { typed = it },
                    onSaveDraftRule = { saved = true },
                )
            }
        }
        composeRule.onNodeWithTag("add_block_rule_input").performScrollTo().performTextInput("lottery")
        assertEquals("lottery", typed)
        composeRule.onNodeWithTag("add_block_rule_save").performScrollTo().performClick()
        assertTrue(saved)
    }

    @Test
    fun blockingRepository_addsAndRemovesAllRuleTypes() =
        runTest {
            val dao = BlockingTestInMemoryBlockRuleDao()
            val repo = BlockingRepository(dao)
            val senderRule = repo.addRule(BlockRuleType.SENDER, "+91 98765-43210")
            val headerRule = repo.addRule(BlockRuleType.HEADER, "VM-SPAMCO-P")
            val prefixRule = repo.addRule(BlockRuleType.PREFIX, "140")
            val keywordRule = repo.addRule(BlockRuleType.KEYWORD, "Instant Loan")

            val all = dao.getAllRules()
            assertEquals(4, all.size)
            assertTrue(all.any { it.ruleId == senderRule.ruleId })
            assertTrue(all.any { it.ruleId == headerRule.ruleId })
            assertTrue(all.any { it.ruleId == prefixRule.ruleId })
            assertTrue(all.any { it.ruleId == keywordRule.ruleId })

            repo.removeRule(keywordRule.ruleId)
            assertEquals(3, dao.getAllRules().size)
        }

    @Test
    fun blockingRepository_blockQuarantinedSenders_deduplicatesReEnablesPausedAndSkipsBlankInvalid() =
        runTest {
            val dao = BlockingTestInMemoryBlockRuleDao()
            val now = 1_740_000_000_000L
            dao.upsertRule(
                BlockRuleEntity(
                    ruleId = "active-sender",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+919900112233",
                    normalizedPattern = "+919900112233",
                    createdAtEpochMillis = now - 2_000L,
                    updatedAtEpochMillis = now - 2_000L,
                    isEnabled = true,
                ),
            )
            dao.upsertRule(
                BlockRuleEntity(
                    ruleId = "paused-sender",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+918800112233",
                    normalizedPattern = "+918800112233",
                    createdAtEpochMillis = now - 1_000L,
                    updatedAtEpochMillis = now - 1_000L,
                    isEnabled = false,
                ),
            )
            val repo = BlockingRepository(dao)

            val result =
                repo.blockQuarantinedSenders(
                    senderAddresses =
                        listOf(
                            "+91 98765-43210",
                            "+919876543210",
                            "+91 88001-12233",
                            "+919900112233",
                            "",
                            "   ",
                            "---",
                        ),
                    nowEpochMillis = now,
                )

            assertEquals(1, result.blockedCount)
            assertEquals(1, result.reEnabledCount)
            assertEquals(1, result.alreadyBlockedCount)
            assertEquals(3, result.skippedInvalidCount)
            assertEquals(2, result.newlyActiveCount)

            val allRules = dao.getAllRules()
            assertEquals(3, allRules.size)
            assertTrue(allRules.all { it.ruleType == BlockRuleType.SENDER.name && it.isEnabled })
            assertTrue(allRules.any { it.ruleId == "paused-sender" && it.isEnabled && it.updatedAtEpochMillis == now })
            assertTrue(allRules.any { it.normalizedPattern == "+919876543210" })
        }

    @Test
    fun quarantinedReviewModal_showsBlockSenderForSpamAndKeyword() {
        val spamItem =
            QuarantinedMessageItem(
                smsId = "sms:1",
                senderAddress = "+919876543210",
                body = "Win cash now",
                timestampEpochMillis = 1_740_000_000_000L,
                reason = QuarantineReason.Spam,
            )
        val keywordItem =
            QuarantinedMessageItem(
                smsId = "sms:2",
                senderAddress = "AX-PROMO",
                body = "Claim jackpot prize",
                timestampEpochMillis = 1_740_000_001_000L,
                reason =
                    QuarantineReason.BlockedRule(
                        ruleId = "r-kw",
                        ruleType = BlockRuleType.KEYWORD,
                        pattern = "jackpot",
                        ruleKind = BlockingRuleKind.KEYWORD,
                    ),
            )
        var blockedItem: QuarantinedMessageItem? = null
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.QUARANTINED,
                activeOverlay = BlockingOverlayState.ReviewingQuarantined(spamItem),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onBlockQuarantinedSender = { blockedItem = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("quarantined_review_block_sender_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(spamItem, blockedItem)

        uiState = uiState.copy(activeOverlay = BlockingOverlayState.ReviewingQuarantined(keywordItem))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quarantined_review_block_sender_button").assertIsDisplayed()
    }

    @Test
    fun quarantinedReviewModal_hidesBlockSenderForBlankOrActiveSenderRule() {
        val blankSenderItem =
            QuarantinedMessageItem(
                smsId = "sms:3",
                senderAddress = "   ",
                body = "Unknown sender spam",
                timestampEpochMillis = 1_740_000_002_000L,
                reason = QuarantineReason.UnknownSender,
            )
        val senderBlockedItem =
            QuarantinedMessageItem(
                smsId = "sms:4",
                senderAddress = "+919900112233",
                body = "Already blocked sender",
                timestampEpochMillis = 1_740_000_003_000L,
                reason =
                    QuarantineReason.BlockedRule(
                        ruleId = "r-sender",
                        ruleType = BlockRuleType.SENDER,
                        pattern = "+919900112233",
                        ruleKind = BlockingRuleKind.SENDER,
                    ),
            )
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.QUARANTINED,
                activeOverlay = BlockingOverlayState.ReviewingQuarantined(blankSenderItem),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(state = uiState)
            }
        }

        composeRule.onNodeWithTag("quarantined_review_block_sender_button").assertDoesNotExist()

        uiState = uiState.copy(activeOverlay = BlockingOverlayState.ReviewingQuarantined(senderBlockedItem))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quarantined_review_block_sender_button").assertDoesNotExist()
    }
}

internal class BlockingTestInMemoryBlockRuleDao : BlockRuleDao {
    private val rules = MutableStateFlow<List<BlockRuleEntity>>(emptyList())

    override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rules

    override suspend fun getAllRules(): List<BlockRuleEntity> = rules.value

    override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = rules.value.filter { it.ruleType == ruleType }

    override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = rules.value.firstOrNull { it.ruleId == ruleId }

    override suspend fun updateRuleEnabled(
        ruleId: String,
        isEnabled: Boolean,
        updatedAtEpochMillis: Long,
    ): Int {
        var updated = 0
        rules.value =
            rules.value.map { rule ->
                if (rule.ruleId == ruleId) {
                    updated += 1
                    rule.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                } else {
                    rule
                }
            }
        return updated
    }

    override suspend fun updateRulePattern(
        ruleId: String,
        ruleType: String,
        pattern: String,
        normalizedPattern: String,
        updatedAtEpochMillis: Long,
    ): Int {
        var updated = 0
        rules.value =
            rules.value.map { rule ->
                if (rule.ruleId == ruleId) {
                    updated += 1
                    rule.copy(
                        ruleType = ruleType,
                        pattern = pattern,
                        normalizedPattern = normalizedPattern,
                        updatedAtEpochMillis = updatedAtEpochMillis,
                    )
                } else {
                    rule
                }
            }
        return updated
    }

    override suspend fun upsertRule(entity: BlockRuleEntity) {
        rules.value = rules.value.filterNot { it.ruleId == entity.ruleId } + entity
    }

    override suspend fun deleteRuleById(ruleId: String) {
        rules.value = rules.value.filterNot { it.ruleId == ruleId }
    }

    override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
        val ids = ruleIds.toSet()
        return rules.value.filter { it.ruleId in ids }
    }

    override suspend fun updateRulesEnabledChunk(
        ruleIds: List<String>,
        isEnabled: Boolean,
        updatedAtEpochMillis: Long,
    ): Int {
        val ids = ruleIds.toSet()
        var updated = 0
        rules.value =
            rules.value.map { existing ->
                if (existing.ruleId in ids) {
                    updated += 1
                    existing.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                } else {
                    existing
                }
            }
        return updated
    }

    override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int {
        val ids = ruleIds.toSet()
        val before = rules.value.size
        rules.value = rules.value.filterNot { it.ruleId in ids }
        return before - rules.value.size
    }

    override suspend fun deleteByTypeAndPattern(
        ruleType: String,
        normalizedPattern: String,
    ) {
        rules.value =
            rules.value.filterNot {
                it.ruleType == ruleType && it.normalizedPattern == normalizedPattern
            }
    }
}
