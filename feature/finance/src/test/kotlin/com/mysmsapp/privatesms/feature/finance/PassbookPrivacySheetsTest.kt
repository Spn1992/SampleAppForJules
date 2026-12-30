package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class PassbookPrivacySheetsTest {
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

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun detailSheet_whenHideBalancesTrue_masksHeaderAndSms_localRevealDoesNotMutateGlobal_andResetsOnDismiss() {
        val vm = createSeededViewModel()
        vm.toggleHideBalances()
        assertTrue(vm.uiState.value.hideBalances)

        val txn =
            vm.uiState.value.summary.settledActivity
                .first()
        var openedSmsId: String? = null

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = { openedSmsId = it },
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onSetCategoryKeyOverride = vm::setCategoryKeyOverride,
                    onSetMerchantCategoryRule = vm::setMerchantCategoryRule,
                    onAddCustomCategory = vm::addCustomCategory,
                    onDeleteCustomCategory = vm::deleteCustomCategory,
                )
            }
        }

        composeRule.runOnIdle {
            vm.selectTransaction(txn.id)
        }
        composeRule.waitForIdle()

        // Header amount masked + accessible content description
        composeRule
            .onNodeWithTag("detail_header_subtitle")
            .assertIsDisplayed()
            .assertTextContains("₹•••••", substring = true)
            .assert(
                SemanticsMatcher("contentDescription contains Amount hidden") { node ->
                    node.config
                        .getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                        .any { it.contains("Amount hidden") }
                },
            )

        // Privacy toggle visible with >= 48dp height, visible "Show" label, Hidden stateDescription, and onClick action
        val toggleNode = composeRule.onNodeWithTag("detail_privacy_toggle_button")
        toggleNode.assertIsDisplayed()
        toggleNode.assertTextContains("Show")
        toggleNode.assert(
            SemanticsMatcher("stateDescription is Hidden") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Hidden"
            },
        )
        val hiddenToggleSemantics = toggleNode.fetchSemanticsNode()
        hiddenToggleSemantics.assertVoiceLabelAndToggleSemantics()
        assertNull(
            "detail_privacy_toggle_button must not override visible Show text with contentDescription",
            hiddenToggleSemantics.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        val showOnClickLabel = hiddenToggleSemantics.config.getOrNull(SemanticsActions.OnClick)?.label
        assertTrue(
            "Expected non-empty OnClick action label for Show toggle, got '$showOnClickLabel'",
            !showOnClickLabel.isNullOrBlank(),
        )
        val toggleBounds = toggleNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected detail_privacy_toggle_button height >= 48dp, got ${toggleBounds.bottom - toggleBounds.top}",
            (toggleBounds.bottom - toggleBounds.top) >= 48.dp,
        )

        // Source SMS collapsed to privacy placeholder while Open in All Messages remains available
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_sms_privacy_placeholder").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_sms_reveal_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_sms_body_text").assertDoesNotExist()
        composeRule
            .onNodeWithTag("open_source_sms_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(txn.sourceSmsId, openedSmsId)

        // Tap Show SMS preview -> reveals locally without mutating global hideBalances
        composeRule.onNodeWithTag("detail_sms_reveal_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("detail_header_subtitle")
            .assertTextContains("845", substring = true)
        composeRule.onNodeWithTag("detail_sms_body_text").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_sms_privacy_placeholder").assertDoesNotExist()
        val revealedToggleNode = composeRule.onNodeWithTag("detail_privacy_toggle_button")
        revealedToggleNode.assertTextContains("Hide")
        revealedToggleNode.assert(
            SemanticsMatcher("stateDescription is Revealed in this sheet") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Revealed in this sheet"
            },
        )
        val revealedToggleSemantics = revealedToggleNode.fetchSemanticsNode()
        revealedToggleSemantics.assertVoiceLabelAndToggleSemantics()
        assertNull(
            "detail_privacy_toggle_button must not override visible Hide text with contentDescription",
            revealedToggleSemantics.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        val hideOnClickLabel = revealedToggleSemantics.config.getOrNull(SemanticsActions.OnClick)?.label
        assertTrue(
            "Expected non-empty OnClick action label for Hide toggle, got '$hideOnClickLabel'",
            !hideOnClickLabel.isNullOrBlank(),
        )
        assertTrue("Global hideBalances must remain true after local reveal", vm.uiState.value.hideBalances)

        // Dismiss and reopen -> must reset back to masked
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            vm.selectTransaction(txn.id)
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("detail_header_subtitle")
            .assertTextContains("₹•••••", substring = true)
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_sms_privacy_placeholder").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_sms_body_text").assertDoesNotExist()
    }

    @Test
    fun detailSheet_whenHideBalancesFalse_showsAmountAndSmsAndOmitsPrivacyToggle() {
        val vm = createSeededViewModel()
        val txn =
            vm.uiState.value.summary.settledActivity
                .first()

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onSetCategoryKeyOverride = vm::setCategoryKeyOverride,
                    onSetMerchantCategoryRule = vm::setMerchantCategoryRule,
                    onAddCustomCategory = vm::addCustomCategory,
                    onDeleteCustomCategory = vm::deleteCustomCategory,
                )
            }
        }

        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_privacy_toggle_button").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_sms_privacy_placeholder").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_sms_body_text").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_header_subtitle").assertTextContains("845", substring = true)
    }

    @Test
    fun manualCashSheet_editWithHideBalancesTrue_preservesExistingAmountOnBlankSave_andSupportsLocalRevealAndOverwrite() {
        val existing =
            ManualCashExpense(
                id = "manual-cash-privacy-1",
                merchantName = "Local Grocer",
                amountPaise = 45_000L,
                occurredAtEpochMillis = 1_794_652_800_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
            )
        var savedExpense: ManualCashExpense? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManualCashEditorSheet(
                    existingExpense = existing,
                    defaultEpochMillis = 1_794_652_800_000L,
                    hideBalances = true,
                    onDismiss = {},
                    onSave = { savedExpense = it },
                    onSaveWithCategoryKey = { expense, _ -> savedExpense = expense },
                )
            }
        }
        composeRule.waitForIdle()

        // Preservation hint + local reveal toggle visible (>= 48dp)
        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_PRIVACY_HINT).assertIsDisplayed()
        val revealBtn = composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_REVEAL_BUTTON)
        revealBtn.assertIsDisplayed()
        val bounds = revealBtn.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected manual cash reveal toggle height >= 48dp",
            (bounds.bottom - bounds.top) >= 48.dp,
        )

        // Edit merchant only and save -> existing amountPaise must be preserved
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT)
            .performScrollTo()
            .performTextReplacement("Fresh Market")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("Fresh Market", savedExpense?.merchantName)
        assertEquals(45_000L, savedExpense?.amountPaise)

        // Tap Reveal -> shows "450"; tap Hide -> hides again; type "725" -> overwrites to 72_500L
        revealBtn.performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT)
            .performScrollTo()
            .assertTextContains("450", substring = true)

        revealBtn.performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_PRIVACY_HINT).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performTextInput("725")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(72_500L, savedExpense?.amountPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun detailSheet_whenHideBalancesTrue_masksPersonalShareAndSavedSplit_preservesOnSave_andSupportsLocalReveal() {
        val vm = createSeededViewModel()
        val txn =
            vm.uiState.value.summary.settledActivity
                .first()
        vm.setTransactionAnnotation(
            transactionId = txn.id,
            note = "Team lunch",
            tags = emptyList(),
            excludedFromSpend = false,
            personalSharePaise = 30_000L,
        )
        vm.toggleHideBalances()
        assertTrue(vm.uiState.value.hideBalances)

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onSaveTransactionSpendAnnotation = vm::setTransactionAnnotation,
                )
            }
        }

        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        // Placeholder masks debit total and saved split is not pre-filled in plain text
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        val shareInput = composeRule.onNodeWithTag("detail_personal_share_input")
        shareInput.performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Full amount (₹•••••)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Full amount (₹845)", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("detail_personal_share_privacy_hint").assertIsDisplayed()
        assertFalse(
            "Saved split amount must not be pre-filled in plain text while masked",
            shareInput
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.EditableText)
                ?.text
                .orEmpty()
                .contains("300"),
        )

        // Local reveal toggle has >= 48dp touch target
        val revealBtn = composeRule.onNodeWithTag("detail_personal_share_reveal_button")
        revealBtn.assertIsDisplayed()
        val revealBounds = revealBtn.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected detail_personal_share_reveal_button height >= 48dp",
            (revealBounds.bottom - revealBounds.top) >= 48.dp,
        )

        // Edit note only and save -> saved personalSharePaise must be preserved
        composeRule
            .onNodeWithTag("detail_note_input")
            .performScrollTo()
            .performTextReplacement("Updated team lunch")
        composeRule
            .onNodeWithTag("save_override_button")
            .performClick()
        composeRule.waitForIdle()

        val savedAfterNoteEdit = vm.uiState.value.transactionAnnotations[txn.id]
        assertEquals("Updated team lunch", savedAfterNoteEdit?.note)
        assertEquals(30_000L, savedAfterNoteEdit?.personalSharePaise)

        // Reopen -> local reveal shows saved split without mutating global hideBalances or revealing header/SMS
        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_reveal_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("detail_personal_share_input")
            .assertTextContains("300", substring = true)
        assertTrue("Global hideBalances must remain true after local field reveal", vm.uiState.value.hideBalances)
        composeRule
            .onNodeWithTag("detail_header_subtitle")
            .assertTextContains("₹•••••", substring = true)
        composeRule
            .onNodeWithTag("detail_sms_privacy_placeholder")
            .performScrollTo()
            .assertIsDisplayed()

        // Tap local reveal toggle again -> hides saved split and restores hint
        composeRule
            .onNodeWithTag("detail_personal_share_reveal_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_personal_share_privacy_hint").assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun detailSheet_whenHideBalancesTrue_masksExceedsError_preservesUnsavedEditOnSheetToggle_andDisablesWhenExcluded() {
        val vm = createSeededViewModel()
        val txn =
            vm.uiState.value.summary.settledActivity
                .first()
        vm.setTransactionAnnotation(
            transactionId = txn.id,
            note = "",
            tags = emptyList(),
            excludedFromSpend = false,
            personalSharePaise = 30_000L,
        )
        vm.toggleHideBalances()

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onSaveTransactionSpendAnnotation = vm::setTransactionAnnotation,
                )
            }
        }

        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        // Entering an amount greater than the debit total must mask the total in the exceeds error
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        val shareInput = composeRule.onNodeWithTag("detail_personal_share_input")
        shareInput.performScrollTo().performTextInput("5000")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Your share cannot exceed ₹•••••.", substring = true)

        // Toggle sheet-level Show -> unsaved edit "5000" is preserved and exceeds error shows unmasked total
        composeRule
            .onNodeWithTag("detail_privacy_toggle_button")
            .performClick()
        composeRule.waitForIdle()

        shareInput.performScrollTo().assertTextContains("5000", substring = true)
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .assertTextContains("Your share cannot exceed ₹845.", substring = true)

        // Toggle sheet-level Hide -> unsaved edit "5000" is still preserved and exceeds error masks total again
        composeRule
            .onNodeWithTag("detail_privacy_toggle_button")
            .performClick()
        composeRule.waitForIdle()

        shareInput.performScrollTo().assertTextContains("5000", substring = true)
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .assertTextContains("Your share cannot exceed ₹•••••.", substring = true)

        // Toggling Exclude from spend disables both input and reveal button and saves null personal share
        composeRule
            .onNodeWithTag("detail_exclude_from_spend_row")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        shareInput.assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_personal_share_reveal_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_personal_share_error", useUnmergedTree = true).assertDoesNotExist()

        composeRule
            .onNodeWithTag("save_override_button")
            .performClick()
        composeRule.waitForIdle()

        val savedExcluded = vm.uiState.value.transactionAnnotations[txn.id]
        assertEquals(true, savedExcluded?.excludedFromSpend)
        assertNull(savedExcluded?.personalSharePaise)
    }

    private fun createSeededViewModel(): PassbookViewModel {
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-privacy-1",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Spent Rs.845.00 on HDFC Bank A/c XX4821 at Swiggy on 14-11-2026 via UPI Ref 506812345678. " +
                            "Avl Bal Rs.24,500.00.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = smsRecords,
                referenceTimeMillis = nov14 + 86_400_000L,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }
}
