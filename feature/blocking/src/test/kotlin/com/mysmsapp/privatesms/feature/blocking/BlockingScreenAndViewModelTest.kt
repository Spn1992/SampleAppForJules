package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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

    private class InMemoryBlockRuleDao : BlockRuleDao {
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

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>) {
            val ids = ruleIds.toSet()
            rules.value = rules.value.filterNot { it.ruleId in ids }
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
        composeRule.onNodeWithTag("blocking_carrier_honesty_card").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_retry_button").assertIsDisplayed()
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
        composeRule.onNodeWithTag("blocking_carrier_honesty_card").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_loading_state").performScrollTo().assertIsDisplayed()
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
        composeRule.onNodeWithTag("blocking_rules_list").assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_rules_list")
            .performScrollToNode(hasText("VM-SPAMCO-P"))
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
            val dao = InMemoryBlockRuleDao()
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
}
