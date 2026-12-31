package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookSavingsGoalLinksAndDebtPlannerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val now = 1_796_500_000_000L

    private fun waitForTagExists(
        tag: String,
        useUnmergedTree: Boolean = false,
        timeoutMillis: Long = 5_000L,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule
                .onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun waitForTagDoesNotExist(
        tag: String,
        useUnmergedTree: Boolean = false,
        timeoutMillis: Long = 5_000L,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule
                .onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree)
                .fetchSemanticsNodes()
                .isEmpty()
        }
    }

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, mode)

    private fun hasRole(role: Role): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasErrorSemantics(): SemanticsMatcher =
        SemanticsMatcher("has error semantics") { node ->
            node.config.getOrNull(SemanticsProperties.Error) != null
        }

    private fun sampleSmsAccount(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            displayName = "HDFC Savings XX1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 5_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = now,
            lastSmsId = "sms-1",
        )

    private fun sampleSmsAccountLink(): PassbookSavingsGoalLink =
        PassbookSavingsGoalLink(
            linkId = "link-1",
            goalId = "goal-1",
            linkType = PassbookSavingsGoalLinkType.SMS_ACCOUNT,
            targetId = "acct-hdfc",
            allocationCapPaise = 500_000L,
            allocationPercentBps = 5_000,
        )

    private fun sampleOverAllocatedProgress(): PassbookSavingsGoalProgress {
        val goal =
            PassbookSavingsGoal(
                goalId = "goal-1",
                name = "Emergency",
                targetAmountPaise = 10_000_000L,
                currencyCode = "INR",
            )
        val link =
            PassbookSavingsGoalLink(
                linkId = "link-1",
                goalId = "goal-1",
                linkType = PassbookSavingsGoalLinkType.SMS_ACCOUNT,
                targetId = "acct-hdfc",
                allocationCapPaise = 500_000L,
                allocationPercentBps = 5_000,
            )
        return PassbookSavingsGoalProgress(
            goal = goal,
            contributions = emptyList(),
            savedPaise = 500_000L,
            targetPaise = 10_000_000L,
            remainingPaise = 9_500_000L,
            progressRatio = 0.05f,
            progressPercent = 5,
            requiredMonthlyPacePaise = null,
            status = PassbookSavingsGoalStatus.ON_TRACK,
            links = listOf(link),
            manualSavedPaise = 0L,
            sourceBreakdowns =
                listOf(
                    PassbookSavingsGoalSourceBreakdown(
                        link = link,
                        displayLabel = "HDFC Savings XX1234",
                        contributedPaise = 500_000L,
                        rawAvailablePaise = 5_000_000L,
                        isOverAllocated = true,
                    ),
                ),
            isOverAllocated = true,
        )
    }

    private fun samplePlannerLiabilities(): List<PassbookManualAccount> =
        listOf(
            PassbookManualAccount(
                accountId = "l-high",
                name = "High APR Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.PERSONAL_LOAN,
                currentBalancePaise = 10_000_000L,
                aprBps = 3_600,
                minimumMonthlyPaymentPaise = 100_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
            PassbookManualAccount(
                accountId = "l-low",
                name = "Small Car Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 2_000_000L,
                aprBps = 1_000,
                minimumMonthlyPaymentPaise = 200_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )

    private fun sampleCardBillDues(): Map<String, CardBillDueSummary> =
        mapOf(
            "card-1" to
                CardBillDueSummary(
                    accountId = "card-1",
                    reminderId = "rem-1",
                    totalDuePaise = 1_500_000L,
                    minimumDuePaise = 75_000L,
                    dueEpochMillis = now + 86_400_000L,
                    providerName = "HDFC Card",
                    maskedLast4 = "4321",
                ),
        )

    @Test
    fun `savings goal editor allows selecting linked sources and emits link inputs on save`() {
        var savedLinks: List<PassbookSavingsGoalLinkInput> = emptyList()
        val smsAccount =
            FinancialAccountRef(
                accountId = "acct-hdfc",
                institution = "HDFC Bank",
                displayName = "HDFC Savings XX1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 5_000_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = now,
                lastSmsId = "sms-1",
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = null,
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                    smsAccounts = listOf(smsAccount),
                    manualAccounts = emptyList(),
                    availableTags = listOf("emergency"),
                    onSaveWithLinks = { _, _, _, _, links -> savedLinks = links },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).performTextInput("Emergency")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT).performTextInput("100000")
        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.smsAccountChip("acct-hdfc"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, savedLinks.size)
        assertEquals(PassbookSavingsGoalLinkType.SMS_ACCOUNT, savedLinks.first().linkType)
        assertEquals("acct-hdfc", savedLinks.first().targetId)
    }

    @Test
    fun `validateSavingsGoalLinkDrafts preserves unedited masked cap, clears edited blank cap, and handles JPY`() {
        val link =
            PassbookSavingsGoalLink(
                linkId = "link-1",
                goalId = "goal-1",
                linkType = PassbookSavingsGoalLinkType.SMS_ACCOUNT,
                targetId = "acct-hdfc",
                allocationCapPaise = 500_000L,
                allocationPercentBps = 5_000,
            )
        val uneditedDraft = link.toDraft(currencyCode = "INR").copy(capRupeesInput = "", hasEditedCap = false)
        val preserved = validateSavingsGoalLinkDrafts(listOf(uneditedDraft), currencyCode = "INR")
        assertTrue(preserved.isValid)
        assertEquals(500_000L, preserved.inputs.single().allocationCapPaise)

        val clearedDraft = link.toDraft(currencyCode = "INR").copy(capRupeesInput = "", hasEditedCap = true)
        val cleared = validateSavingsGoalLinkDrafts(listOf(clearedDraft), currencyCode = "INR")
        assertTrue(cleared.isValid)
        assertNull(cleared.inputs.single().allocationCapPaise)

        val jpyLink =
            PassbookSavingsGoalLink(
                linkId = "link-jpy",
                goalId = "goal-jpy",
                linkType = PassbookSavingsGoalLinkType.SMS_ACCOUNT,
                targetId = "acct-jpy",
                allocationCapPaise = 5_000L,
            )
        val jpyDraft = jpyLink.toDraft(currencyCode = "JPY")
        assertEquals("5000", jpyDraft.capRupeesInput)
        val jpyEdited = jpyDraft.copy(capRupeesInput = "7500", hasEditedCap = true)
        val jpyValidated = validateSavingsGoalLinkDrafts(listOf(jpyEdited), currencyCode = "JPY")
        assertTrue(jpyValidated.isValid)
        assertEquals(7_500L, jpyValidated.inputs.single().allocationCapPaise)
    }

    @Test
    fun `savings goal links expose masked privacy semantics, account headings, scoped labels, and non-dirty reveal`() {
        val initialDrafts = listOf(sampleSmsAccountLink().toDraft(currencyCode = "INR"))
        var drafts by mutableStateOf(initialDrafts)
        var draftUpdateCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    PassbookSavingsGoalLinksEditorSection(
                        drafts = drafts,
                        currencyCode = "INR",
                        hideBalances = true,
                        smsAccounts = listOf(sampleSmsAccount()),
                        manualAccounts = emptyList(),
                        availableTags = emptyList(),
                        accountNicknames = emptyMap(),
                        capErrorTargetId = null,
                        percentErrorTargetId = null,
                        onDraftsChange = { updated ->
                            draftUpdateCount += 1
                            drafts = updated
                        },
                    )
                }
            }
        }

        composeRule.onNode(hasText("HDFC Savings XX1234") and isHeading()).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.capInput("acct-hdfc"))
            .assertTextContains("HDFC Savings XX1234 allocation cap", substring = true)
            .assert(
                SemanticsMatcher("does not expose literal bullets") { node ->
                    node.config
                        .getOrNull(SemanticsProperties.EditableText)
                        ?.text
                        ?.contains("••••") != true
                },
            )
        composeRule.onNodeWithText("Hidden while privacy mode is on.").assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.percentInput("acct-hdfc"))
            .assertTextContains("HDFC Savings XX1234 allocation %", substring = true)

        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.capRevealButton("acct-hdfc"))
            .assertContentDescriptionEquals("Reveal allocation cap for HDFC Savings XX1234")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(0, draftUpdateCount)
        assertEquals(initialDrafts, drafts)
        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.capRevealButton("acct-hdfc"))
            .assertContentDescriptionEquals("Hide allocation cap for HDFC Savings XX1234")

        composeRule.onNodeWithTag(PassbookSavingsGoalLinksTestTags.capInput("acct-hdfc")).performTextClearance()
        composeRule.waitForIdle()
        assertTrue(drafts.single().hasEditedCap)
        assertNull(validateSavingsGoalLinkDrafts(drafts, currencyCode = "INR").inputs.single().allocationCapPaise)
    }

    @Test
    fun `savings goal editor formats and validates JPY link cap without 100x scaling`() {
        var savedLinks: List<PassbookSavingsGoalLinkInput> = emptyList()
        val jpyGoal =
            PassbookSavingsGoal(
                goalId = "goal-jpy",
                name = "Tokyo Trip",
                targetAmountPaise = 100_000L,
                currencyCode = "JPY",
            )
        val jpyManualAsset =
            PassbookManualAccount(
                accountId = "man-jpy",
                name = "Japan Savings",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.EPF_PPF,
                currentBalancePaise = 50_000L,
                currencyCode = "JPY",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val existingLink =
            PassbookSavingsGoalLink(
                linkId = "link-jpy",
                goalId = "goal-jpy",
                linkType = PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
                targetId = "man-jpy",
                allocationCapPaise = 10_000L,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = jpyGoal,
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                    existingLinks = listOf(existingLink),
                    manualAccounts = listOf(jpyManualAsset),
                    onSaveWithLinks = { _, _, _, _, links -> savedLinks = links },
                )
            }
        }

        val capNode = composeRule.onNodeWithTag(PassbookSavingsGoalLinksTestTags.capInput("man-jpy"))
        capNode.performScrollTo().assert(
            SemanticsMatcher("displays exact JPY cap 10000") { node ->
                node.config.getOrNull(SemanticsProperties.EditableText)?.text == "10000"
            },
        )
        capNode.performTextClearance()
        capNode.performTextInput("25000")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, savedLinks.size)
        assertEquals(PassbookSavingsGoalLinkType.MANUAL_ACCOUNT, savedLinks.single().linkType)
        assertEquals("man-jpy", savedLinks.single().targetId)
        assertEquals(25_000L, savedLinks.single().allocationCapPaise)
    }

    @Test
    fun `savings goal sources breakdown exposes spoken cap text and polite over-allocated warning`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSavingsGoalSourcesBreakdownSection(
                    progress = sampleOverAllocatedProgress(),
                    hideBalances = true,
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.OVER_ALLOCATED_WARNING)
            .onChildren()
            .filterToOne(hasLiveRegion(LiveRegionMode.Polite))
            .assertIsDisplayed()

        composeRule
            .onNode(
                hasContentDescription("50% share · Cap: Amount hidden", substring = false),
                useUnmergedTree = true,
            ).assertIsDisplayed()
    }

    @Test
    fun `tag rule links picker reflows vertically at 320dp width and at 200 percent font scale`() {
        var narrowWidth by mutableStateOf(true)
        var fontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
                ) {
                    Box(modifier = if (narrowWidth) Modifier.width(320.dp) else Modifier.width(420.dp)) {
                        PassbookSavingsGoalLinksEditorSection(
                            drafts = emptyList(),
                            currencyCode = "INR",
                            hideBalances = false,
                            smsAccounts = emptyList(),
                            manualAccounts = emptyList(),
                            availableTags = emptyList(),
                            accountNicknames = emptyMap(),
                            capErrorTargetId = null,
                            percentErrorTargetId = null,
                            onDraftsChange = {},
                        )
                    }
                }
            }
        }

        // Narrow 320dp width stacks Add tag button below Custom tag input.
        val narrowInputBounds =
            composeRule
                .onNodeWithTag(PassbookSavingsGoalLinksTestTags.CUSTOM_TAG_INPUT)
                .getUnclippedBoundsInRoot()
        val narrowButtonBounds =
            composeRule
                .onNodeWithTag(PassbookSavingsGoalLinksTestTags.ADD_TAG_BUTTON)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Add tag button below input at 320dp width, got input=$narrowInputBounds button=$narrowButtonBounds",
            narrowButtonBounds.top >= narrowInputBounds.bottom,
        )

        // Wide 420dp width at 200% font scale also stacks vertically.
        composeRule.runOnIdle {
            narrowWidth = false
            fontScale = 2.0f
        }
        composeRule.waitForIdle()

        val scaledInputBounds =
            composeRule
                .onNodeWithTag(PassbookSavingsGoalLinksTestTags.CUSTOM_TAG_INPUT)
                .getUnclippedBoundsInRoot()
        val scaledButtonBounds =
            composeRule
                .onNodeWithTag(PassbookSavingsGoalLinksTestTags.ADD_TAG_BUTTON)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Add tag button below input at 2.0f font scale, got input=$scaledInputBounds button=$scaledButtonBounds",
            scaledButtonBounds.top >= scaledInputBounds.bottom,
        )
    }

    @Test
    fun `manual account editor shows APR and min payment only for liabilities`() {
        var draft by mutableStateOf(ManualAccountEditorDraft(side = PassbookManualAccountSide.ASSET))
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                val balanceState = rememberPassbookPrivacyAmountState(savedPaise = null, hideBalances = false)
                val minPaymentState = rememberPassbookPrivacyAmountState(savedPaise = null, hideBalances = false)
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    PassbookManualAccountsSection(
                        manualAccounts = emptyList(),
                        hideBalances = false,
                        isEditorOpen = true,
                        draft = draft,
                        balanceState = balanceState,
                        minPaymentState = minPaymentState,
                        onOpenCreateEditor = {},
                        onOpenEditEditor = {},
                        onDraftChange = { draft = it },
                        onSaveDraft = {},
                        onCancelEditor = {},
                        onToggleHidden = { _, _ -> },
                        onRequestDelete = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.APR_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.MIN_PAYMENT_INPUT).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.APR_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.MIN_PAYMENT_INPUT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `debt payoff planner toggles strategies, masks balances when hidden, and opens edit on incomplete liability`() {
        var hideBalances by mutableStateOf(false)
        var editedAccountId: String? = null
        val complete =
            PassbookManualAccount(
                accountId = "l-1",
                name = "Auto Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 3_000_000L,
                aprBps = 1_200,
                minimumMonthlyPaymentPaise = 200_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val incomplete =
            PassbookManualAccount(
                accountId = "l-2",
                name = "Personal Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.PERSONAL_LOAN,
                currentBalancePaise = 1_000_000L,
                aprBps = null,
                minimumMonthlyPaymentPaise = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = listOf(complete, incomplete),
                    cardBillDues = emptyMap(),
                    hideBalances = hideBalances,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = { editedAccountId = it.accountId },
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_SNOWBALL).performClick()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_AVALANCHE).performClick()

        composeRule.runOnIdle { hideBalances = true }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .assertTextContains("••••", substring = true)

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.incompleteEditButton("l-2"))
            .performScrollTo()
            .assertContentDescriptionEquals("Edit, Personal Loan")
            .performClick()
        assertTrue(editedAccountId == "l-2")
    }

    @Test
    fun `debt payoff planner exposes polite live regions under visible and masked balance modes`() {
        var hideBalances by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = samplePlannerLiabilities(),
                    cardBillDues = sampleCardBillDues(),
                    hideBalances = hideBalances,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.PROJECTION_STATUS_ANNOUNCEMENT)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertContentDescriptionEquals("")

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.NEGATIVE_AMORTIZATION_WARNING)
            .performScrollTo()
            .onChildren()
            .filterToOne(hasLiveRegion(LiveRegionMode.Polite))
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH)
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.PROJECTION_STATUS_ANNOUNCEMENT)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                ?.contains("Debt-free in") == true
        }
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.PROJECTION_STATUS_ANNOUNCEMENT)
            .assertContentDescriptionContains("Debt-free in", substring = true)

        composeRule.runOnIdle { hideBalances = true }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.PROJECTION_STATUS_ANNOUNCEMENT)
            .assertContentDescriptionContains("Amount hidden", substring = true)
            .assert(
                SemanticsMatcher("does not leak raw rupee symbol") { node ->
                    node.config
                        .getOrNull(SemanticsProperties.ContentDescription)
                        ?.joinToString(" ")
                        ?.contains("₹") != true
                },
            )
    }

    @Test
    fun `debt payoff planner exposes switch role semantics and inline APR validation errors`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = samplePlannerLiabilities(),
                    cardBillDues = sampleCardBillDues(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH)
            .performScrollTo()
            .assert(hasRole(Role.Switch))
            .assertIsOff()
            .assertTextContains("Include detected credit card bill dues", substring = true)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH).assertIsOn()

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_INPUT)
            .performScrollTo()
            .performTextClearance()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_INPUT).performTextInput("150")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_INPUT).assert(hasErrorSemantics())
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Enter an APR between 0 and 100%", substring = true)

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_INPUT).performTextClearance()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_ERROR, useUnmergedTree = true)
            .assertDoesNotExist()
        val hasErrorAfterClear =
            composeRule
                .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_INPUT)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error) != null
        assertFalse("Blank card APR should be valid and fall back to default 36%", hasErrorAfterClear)
    }

    private fun sampleMultiCurrencyLiabilities(): List<PassbookManualAccount> =
        listOf(
            PassbookManualAccount(
                accountId = "l-inr",
                name = "Rupee Car Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 2_000_000L,
                currencyCode = "INR",
                aprBps = 1_200,
                minimumMonthlyPaymentPaise = 200_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
            PassbookManualAccount(
                accountId = "l-usd",
                name = "US Credit Card",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.PERSONAL_LOAN,
                currentBalancePaise = 200_000L, // $2,000.00
                currencyCode = "USD",
                aprBps = 2_400,
                minimumMonthlyPaymentPaise = 20_000L, // $200.00
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )

    private fun assertPayoffRowShowsTexts(
        debtId: String,
        vararg expectedSubstrings: String,
    ) {
        val row = composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow(debtId))
        row.performScrollTo().assertIsDisplayed()
        expectedSubstrings.forEach { expected ->
            row.onChildren().filterToOne(hasText(expected, substring = true)).assertIsDisplayed()
        }
    }

    @Test
    fun `debt payoff planner switches currencies, formats non-INR amounts, and hides INR card switch outside INR`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = sampleMultiCurrencyLiabilities(),
                    cardBillDues = sampleCardBillDues(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CURRENCY_SELECTOR).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("INR"))
            .assertContentDescriptionEquals("Simulate debts in INR")
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("USD"))
            .assertContentDescriptionEquals("Simulate debts in USD")

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("₹", substring = true)
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow("l-inr")).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow("l-usd")).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("USD")).performScrollTo().performClick()
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("l-usd"))

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("$", substring = true)
        assertPayoffRowShowsTexts("l-usd", "$2,000.00", "Interest: $")
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow("l-inr")).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT).performScrollTo().performTextInput("100")
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            val savedText =
                composeRule
                    .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INTEREST_SAVED_VALUE, useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.joinToString("")
                    .orEmpty()
            savedText.contains("$") && !savedText.contains("$0.00")
        }
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INTEREST_SAVED_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("$", substring = true)
    }

    @Test
    fun `debt payoff planner hides currency selector and card switch for single zero-decimal currency`() {
        val jpyLoan =
            PassbookManualAccount(
                accountId = "l-jpy",
                name = "Tokyo Auto Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 100_000L, // ¥100,000
                currencyCode = "JPY",
                aprBps = 1_200,
                minimumMonthlyPaymentPaise = 10_000L, // ¥10,000
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = listOf(jpyLoan),
                    cardBillDues = emptyMap(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CURRENCY_SELECTOR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("¥", substring = true)
        assertPayoffRowShowsTexts("l-jpy", "¥100,000", "Interest: ¥")
    }

    private fun sampleNegativeAmortDebt(): PassbookManualAccount =
        PassbookManualAccount(
            accountId = "l-neg",
            name = "Revolving Loan",
            side = PassbookManualAccountSide.LIABILITY,
            category = PassbookManualAccountCategory.PERSONAL_LOAN,
            currentBalancePaise = 10_000_000L, // Rs 1,00,000
            aprBps = 3_600, // 36% APR -> Rs 3,000/mo interest
            minimumMonthlyPaymentPaise = 100_000L, // Rs 1,000/mo (< interest)
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private fun sampleCappedDebt(): PassbookManualAccount =
        PassbookManualAccount(
            accountId = "l-cap",
            name = "Ultra Long Loan",
            side = PassbookManualAccountSide.LIABILITY,
            category = PassbookManualAccountCategory.HOME_LOAN,
            currentBalancePaise = 100_000_000L, // Rs 10,00,000
            aprBps = 0,
            minimumMonthlyPaymentPaise = 100_000L, // 1,000 months -> capped at 600
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private fun emptyTrackersUiState(): PassbookUiState =
        PassbookUiState(
            isLoading = false,
            messages = emptyList(),
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "Dec 2026",
                    netSpendPaise = 0L,
                    settledExpenseCount = 0,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    accounts = emptyList(),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    allTransactions = emptyList(),
                    settledActivity = emptyList(),
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            referenceTimeMillis = now,
            selectedTab = PassbookTab.TRACKERS,
            manualAccounts = emptyList(),
        )

    @Test
    fun `debt payoff planner separates negative amortization from 600-month cap in summary and rows`() {
        var accounts by mutableStateOf(listOf(sampleNegativeAmortDebt()))

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = accounts,
                    cardBillDues = emptyMap(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("Payment below interest", substring = false)
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("Not calculable", substring = false)
        assertPayoffRowShowsTexts("l-neg", "Payment below interest · APR 36%", "Interest: Not calculable")
        composeRule.onNodeWithText("600+ mo (capped)", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Not paid off within 600 mo", substring = true).assertDoesNotExist()

        composeRule.runOnIdle { accounts = listOf(sampleCappedDebt()) }
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("l-cap"))

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("600+ mo (capped)", substring = false)
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("₹", substring = true)
        assertPayoffRowShowsTexts("l-cap", "Not paid off within 600 mo · APR 0%")
    }

    @Test
    fun `debt payoff planner shows inline error for invalid extra payment and clears on valid input`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = samplePlannerLiabilities(),
                    cardBillDues = emptyMap(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        val extraInput = composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT)
        extraInput.performScrollTo().performTextInput("abc")
        composeRule.waitForIdle()
        extraInput.assert(hasErrorSemantics())
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Enter a valid non-negative payment amount.", substring = true)

        extraInput.performTextClearance()
        extraInput.performTextInput("-100")
        composeRule.waitForIdle()
        extraInput.assert(hasErrorSemantics())
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()

        extraInput.performTextClearance()
        extraInput.performTextInput("500")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_ERROR, useUnmergedTree = true)
            .assertDoesNotExist()
        val hasErrorOnValid =
            extraInput
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error) != null
        assertFalse("Valid extra payment 500 should clear inline error", hasErrorOnValid)

        extraInput.performTextClearance()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_ERROR, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun `add manual liability from debt planner opens Liability mode and returns with planner state preserved`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = emptyTrackersUiState(),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onToggleAccountFilter = {},
                    selectedTab = PassbookTab.TRACKERS,
                    onSelectTab = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookNetWorthTestTags.DEBT_PAYOFF_PLANNER_CTA).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.SHEET).assertIsDisplayed()
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.ADD_LIABILITY_BUTTON)
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_SNOWBALL).performClick()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT).performScrollTo().performTextInput("2500")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.ADD_LIABILITY_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.APR_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.MIN_PAYMENT_INPUT).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_SNOWBALL).assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT)
            .performScrollTo()
            .assert(
                SemanticsMatcher("preserves extra payment text 2500") { node ->
                    node.config.getOrNull(SemanticsProperties.EditableText)?.text == "2500"
                },
            )
    }

    @Test
    fun `debt payoff planner opens on configured USD instead of empty INR when INR only has disabled card dues`() {
        val usdLoan = sampleMultiCurrencyLiabilities().first { it.accountId == "l-usd" }

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = listOf(usdLoan),
                    cardBillDues = sampleCardBillDues(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("l-usd"))
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.CURRENCY_SELECTOR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("USD")).assertIsSelected()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH).assertDoesNotExist()
        assertPayoffRowShowsTexts("l-usd", "$2,000.00", "Interest: $")

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("INR")).performScrollTo().performClick()
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE)

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("INR")).assertIsSelected()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        waitForTagDoesNotExist(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE)

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("₹", substring = true)
    }

    @Test
    fun `debt payoff planner updates default after async load and falls back cleanly when manual currency disappears`() {
        val usdLoan = sampleMultiCurrencyLiabilities().first { it.accountId == "l-usd" }
        val eurLoan = usdLoan.copy(accountId = "l-eur", name = "EU Loan", currencyCode = "EUR")
        val incompleteInr =
            usdLoan.copy(
                accountId = "l-inr-inc",
                name = "Incomplete INR Loan",
                currencyCode = "INR",
                aprBps = null,
                minimumMonthlyPaymentPaise = null,
            )
        var accounts by mutableStateOf<List<PassbookManualAccount>>(emptyList())

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = accounts,
                    cardBillDues = sampleCardBillDues(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE)
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE).performScrollTo().assertIsDisplayed()

        composeRule.runOnIdle { accounts = listOf(incompleteInr, usdLoan) }
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("l-usd"))

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("USD")).assertIsSelected()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow("l-usd")).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("USD")).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle { accounts = listOf(incompleteInr, eurLoan) }
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("l-eur"))

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("EUR")).assertIsSelected()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow("l-eur")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `debt payoff planner debounces rapid extra payment typing and never applies stale projection`() {
        val liabilities = samplePlannerLiabilities()
        val expectedFinalComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = liabilities,
                extraMonthlyPaymentPaise = 1_500_000L, // Rs 15,000
                referenceTimeMillis = now,
            )
        val expectedMonths = expectedFinalComparison.avalanche.monthsToDebtFree!!

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = liabilities,
                    cardBillDues = emptyMap(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                    debounceMillis = 150L,
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("Payment below interest", substring = false)

        val extraInput = composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT)
        extraInput.performScrollTo().performTextInput("500")
        composeRule.mainClock.advanceTimeBy(50L)
        // Before 150ms debounce completes, previous projection is retained.
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("Payment below interest", substring = false)

        extraInput.performScrollTo().performTextClearance()
        extraInput.performTextInput("5000")
        composeRule.mainClock.advanceTimeBy(50L)
        extraInput.performScrollTo().performTextClearance()
        extraInput.performTextInput("15000")
        composeRule.mainClock.advanceTimeBy(200L)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString("")
                ?.contains("$expectedMonths mo") == true
        }
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("$expectedMonths mo", substring = true)
    }

    @Test
    fun `debt payoff planner applies currency and card toggle immediately while debouncing text edits`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = sampleMultiCurrencyLiabilities(),
                    cardBillDues = sampleCardBillDues(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = {},
                    debounceMillis = 10_000L,
                )
            }
        }

        waitForTagExists(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD)

        // Inline validation stays synchronous even with a 10s simulation debounce.
        val extraInput = composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT)
        extraInput.performScrollTo().performTextInput("abc")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()

        // Toggle include-cards updates immediately without waiting for the 10s text debounce.
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH)
            .performScrollTo()
            .performClick()
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("card_bill_card-1"))

        // Currency switch updates immediately without waiting for the 10s text debounce.
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.currencyChip("USD")).performScrollTo().performClick()
        waitForTagExists(PassbookDebtPayoffPlannerTestTags.payoffRow("l-usd"))
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.payoffRow("l-inr")).assertDoesNotExist()
    }
}
