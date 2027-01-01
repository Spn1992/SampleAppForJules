package com.mysmsapp.privatesms.feature.blocking

import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun blockingRepository_blockQuarantinedSenders_deduplicatesReEnablesPausedAndSkipsBlankInvalid() =
        runTest {
            val dao = InMemoryBlockRuleDao()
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

    private class FakeContactsResolver(
        var granted: Boolean = true,
        private val uriResults: MutableMap<Uri, List<ContactSummary>> = mutableMapOf(),
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = uriResults[contactUri].orEmpty()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun createContactPickerTestViewModel(
        resolver: FakeContactsResolver,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): BlockingViewModel {
        val dao = InMemoryBlockRuleDao()
        val repository =
            BlockingRepository(
                blockRuleDao = dao,
                passbookDao = null,
                singleMessageOverrideDao = null,
                blockRuleMatcher = BlockRuleMatcher(dao),
                contactsResolver = resolver,
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_contactPickerHandlesSingleMultiAndNullCancellation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val singleUri = Uri.parse("content://contacts/1")
                val multiUri = Uri.parse("content://contacts/2")
                val resolver =
                    FakeContactsResolver(
                        granted = true,
                        uriResults =
                            mutableMapOf(
                                singleUri to listOf(ContactSummary("Alice", "+919876543210", "Mobile")),
                                multiUri to
                                    listOf(
                                        ContactSummary("Bob", "+919811112222", "Mobile"),
                                        ContactSummary("Bob", "+919833334444", "Work"),
                                    ),
                            ),
                    )
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onPickedContactUri(singleUri, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertEquals(
                    "+919876543210",
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).draftPattern,
                )

                viewModel.onPickedContactUri(null, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertEquals(
                    "+919876543210",
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).draftPattern,
                )

                viewModel.onPickedContactUri(multiUri, BlockingContactPickTarget.TRUSTED_SENDER)
                advanceUntilIdle()
                assertEquals(2, viewModel.uiState.value.multiNumberContactChoices.size)
                viewModel.onSelectMultiNumberContact(viewModel.uiState.value.multiNumberContactChoices[1])
                assertTrue(
                    viewModel.uiState.value.multiNumberContactChoices
                        .isEmpty(),
                )
                assertEquals("+919833334444", viewModel.uiState.value.trustedSenderInput)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_contactPickerHandlesEmptyUnavailableAndPermissionFallback() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val emptyUri = Uri.parse("content://contacts/3")
                val gatedUri = Uri.parse("content://contacts/4")
                val resolver =
                    FakeContactsResolver(
                        granted = true,
                        uriResults = mutableMapOf(emptyUri to emptyList()),
                    )
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onPickedContactUri(emptyUri, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_no_phone_number),
                    viewModel.uiState.value.statusBannerRes,
                )
                assertTrue(viewModel.uiState.value.statusBannerIsError)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_no_phone_number),
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).draftErrorRes,
                )

                viewModel.onContactPickerUnavailable(BlockingContactPickTarget.TRUSTED_SENDER)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_picker_unavailable),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )

                resolver.granted = false
                viewModel.onPickedContactUri(gatedUri, BlockingContactPickTarget.TRUSTED_SENDER)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingContactsPermissionForContactPick)
                viewModel.onContactsPermissionForContactPickConsumed()
                assertFalse(viewModel.uiState.value.pendingContactsPermissionForContactPick)

                resolver.granted = true
                viewModel.onContactsPermissionResult(granted = true)
                advanceUntilIdle()
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_no_phone_number),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun blockingScreen_contactPickerTouchTargetsGatingAndMultiNumberDialog() {
        var selectedMultiNumber: ContactSummary? = null
        var pickSenderClicks = 0
        var pickTrustedClicks = 0
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.Empty,
                activeOverlay = BlockingOverlayState.AddRule(draftRuleKind = BlockingRuleKind.SENDER),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onPickSenderRuleContactClick = { pickSenderClicks += 1 },
                    onPickTrustedSenderContactClick = { pickTrustedClicks += 1 },
                    onSelectMultiNumberContact = { selectedMultiNumber = it },
                )
            }
        }

        // Sender rule shows 48dp accessible contact picker button
        composeRule
            .onNodeWithTag("add_block_rule_pick_contact_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, pickSenderClicks)

        // Non-SENDER rule kinds hide the contact picker button
        BlockingRuleKind.entries.filter { it != BlockingRuleKind.SENDER }.forEach { kind ->
            uiState = uiState.copy(activeOverlay = BlockingOverlayState.AddRule(draftRuleKind = kind))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("add_block_rule_pick_contact_button").assertDoesNotExist()
        }

        // Dismiss overlay, open protection sheet, and verify TrustedSendersAllowlistCard 48dp contact picker button
        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_empty").performScrollTo()
        composeRule
            .onNodeWithTag("blocking_trusted_sender_pick_contact_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, pickTrustedClicks)
        composeRule.onNodeWithTag("blocking_protection_sheet_close_btn").performScrollTo().performClick()

        // MultiNumberContactPickerDialog renders choices and forwards selection
        val choices =
            listOf(
                ContactSummary(displayName = "Priya", phoneNumber = "+919800011111", phoneTypeLabel = "Mobile"),
                ContactSummary(displayName = "Priya", phoneNumber = "+919800022222", phoneTypeLabel = "Home"),
            )
        uiState = uiState.copy(multiNumberContactChoices = choices)
        composeRule.onNodeWithTag("blocking_multi_number_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_multi_number_option_1").assertIsDisplayed().performClick()
        assertEquals(choices[1], selectedMultiNumber)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_senderRuleContactPickPermissionDenialPublishesInlineErrorAndResolvesOnReturn() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val senderUri = Uri.parse("content://contacts/5")
                val uriResults = mutableMapOf<Uri, List<ContactSummary>>()
                val resolver = FakeContactsResolver(granted = false, uriResults = uriResults)
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onPickedContactUri(senderUri, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingContactsPermissionForContactPick)

                viewModel.onContactsPermissionResult(granted = false, permanentlyDenied = true)
                advanceUntilIdle()
                val addRuleAfterDenial = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    addRuleAfterDenial.draftErrorRes,
                )
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    viewModel.uiState.value.statusBannerRes,
                )
                assertTrue(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)

                resolver.granted = true
                uriResults[senderUri] = listOf(ContactSummary("Alice", "+919876543210", "Mobile"))
                viewModel.refreshContactsPermission()
                advanceUntilIdle()
                val addRuleAfterReturn = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
                assertEquals("+919876543210", addRuleAfterReturn.draftPattern)
                assertEquals(null, addRuleAfterReturn.draftErrorRes)
                assertFalse(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_trustedSenderContactPickPermissionDenialPublishesInlineErrorAndResolvesOnReturn() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val trustedUri = Uri.parse("content://contacts/6")
                val uriResults = mutableMapOf<Uri, List<ContactSummary>>()
                val resolver = FakeContactsResolver(granted = false, uriResults = uriResults)
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.onPickedContactUri(trustedUri, BlockingContactPickTarget.TRUSTED_SENDER)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingContactsPermissionForContactPick)

                viewModel.onContactsPermissionResult(granted = false, permanentlyDenied = false)
                advanceUntilIdle()
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    viewModel.uiState.value.statusBannerRes,
                )

                resolver.granted = true
                uriResults[trustedUri] = listOf(ContactSummary("Bob", "+919811112222", "Mobile"))
                viewModel.refreshContactsPermission()
                advanceUntilIdle()
                assertEquals("+919811112222", viewModel.uiState.value.trustedSenderInput)
                assertEquals(null, viewModel.uiState.value.trustedSenderInputErrorRes)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingRoute_launchesPhonePickerContractAndPreservesTrustedSenderTargetAcrossRecreation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val trustedUri = Uri.parse("content://com.android.contacts/data/99")
                val resolver =
                    FakeContactsResolver(
                        granted = true,
                        uriResults =
                            mutableMapOf(
                                trustedUri to listOf(ContactSummary("Trusted", "+919900112233", "Mobile")),
                            ),
                    )
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                var launchedIntent: Intent? = null
                var pendingRequestCode: Int? = null
                val registry =
                    object : ActivityResultRegistry() {
                        override fun <I : Any?, O : Any?> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            launchedIntent =
                                contract.createIntent(
                                    ApplicationProvider.getApplicationContext(),
                                    input,
                                )
                            pendingRequestCode = requestCode
                        }
                    }
                val registryOwner =
                    object : ActivityResultRegistryOwner {
                        override val activityResultRegistry: ActivityResultRegistry = registry
                    }

                val restorationTester = StateRestorationTester(composeRule)
                restorationTester.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                        MySmsTheme {
                            BlockingRoute(
                                onBackClick = {},
                                viewModel = viewModel,
                            )
                        }
                    }
                }
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
                composeRule.onNodeWithTag("blocking_trusted_senders_empty").performScrollTo()
                composeRule.onNodeWithTag("blocking_trusted_sender_pick_contact_button").performClick()

                assertEquals(Intent.ACTION_PICK, launchedIntent?.action)
                assertEquals(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, launchedIntent?.data)
                val requestCode = requireNotNull(pendingRequestCode)

                // Simulate Activity recreation while the external contacts app is open
                restorationTester.emulateSavedInstanceStateRestore()
                composeRule.waitForIdle()

                registry.dispatchResult(requestCode, trustedUri)
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals("+919900112233", viewModel.uiState.value.trustedSenderInput)
            } finally {
                Dispatchers.resetMain()
            }
        }
}
