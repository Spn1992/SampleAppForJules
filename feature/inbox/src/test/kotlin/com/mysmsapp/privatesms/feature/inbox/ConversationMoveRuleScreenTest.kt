package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Telephony
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationMoveRuleScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    private val threadMessages =
        listOf(
            IncomingSms(
                messageId = "msg-debit-1",
                sender = "AX-HDFCBK-S",
                body =
                    "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. " +
                        "To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                timestampEpochMs = 1_764_920_040_000L,
                formattedTime = "10:14 AM",
            ),
            IncomingSms(
                messageId = "msg-loan-2",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
                timestampEpochMs = 1_764_925_320_000L,
                formattedTime = "11:42 AM",
            ),
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `move sheet defaults to Only similar messages, captures Stitch screenshot, and supports Why is this here edit flow`() {
        val fakeTelephonyRepo = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords())
        val viewModel = createTestLiveConversationViewModel(context, repository, fakeTelephonyRepo)
        viewModel.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 1L)

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = state.withDeterministicRuleIds(),
                        onSelectMessage = viewModel::selectMessageForMove,
                        onSelectDestination = viewModel::selectDestination,
                        onSelectScope = viewModel::selectScope,
                        onApplyScopedMove = viewModel::applyScopedMove,
                        onJustThisMessageClick = viewModel::applyJustThisMessageMove,
                        onOpenWhyIsThisHere = viewModel::openWhyIsThisHere,
                        onEditRuleFromWhySheet = viewModel::openEditRuleSheet,
                        onDeleteActiveRule = viewModel::removeRule,
                        onDismissSheet = viewModel::dismissSheet,
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.messages.size == 2
        }
        composeRule.runOnIdle { viewModel.selectMessageForMove("sms:2") }
        composeRule.waitForIdle()

        // Verify header, Why card, default Promotions chip, and default Only similar messages radio card
        composeRule.onNodeWithText("AX-HDFCBK-S").assertIsDisplayed()
        composeRule.onNodeWithText("Service (-S)").assertIsDisplayed()
        composeRule.onNodeWithText("Move message & set rule").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Matched TRAI -S header, overridden by Loan offer intent (not added to Passbook)",
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("dest_chip_PROMOTIONS").assertIsSelected()
        composeRule.onNodeWithTag("dest_chip_TRANSACTIONS").assertIsNotSelected()
        val destChipTags =
            listOf(
                "dest_chip_TRANSACTIONS",
                "dest_chip_PROMOTIONS",
                "dest_chip_PERSONAL",
                "dest_chip_CUSTOM_FOLDER",
            )
        val destChipBounds =
            destChipTags.map { tag ->
                composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            }
        destChipBounds.zipWithNext().forEachIndexed { idx, (leftChip, rightChip) ->
            assertTrue(
                "Adjacent destination chips ${destChipTags[idx]} and ${destChipTags[idx + 1]} must not overlap: $leftChip vs $rightChip",
                leftChip.right <= rightChip.left || leftChip.bottom <= rightChip.top,
            )
        }
        destChipTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.performScrollTo()
            node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            node.assertMinTouchTarget48dp(tag)
        }
        // Scroll back to start so the screenshot matches the initial chip scroll position
        composeRule.onNodeWithTag("dest_chip_TRANSACTIONS").performScrollTo()
        composeRule.onNodeWithTag("radio_card_similar").assertIsSelected()
        composeRule.onNodeWithTag("radio_card_all_non_otp").assertIsNotSelected()
        composeRule.onNodeWithText("Move to Promotions").assertIsDisplayed()
        composeRule.onNodeWithText("Just this message").assertIsDisplayed()

        // Capture/verify screenshot 1: Move message & set rule sheet (matching Stitch mockup)
        val moveSheetPng = File("src/test/screenshots/move_message_sheet.png")
        saveRootScreenshot(moveSheetPng)

        // Apply the scoped rule, then re-open Why is this here? to verify TRAI suffix + winning user rule + Edit action
        composeRule.onNodeWithTag("primary_move_cta").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            val current = viewModel.uiState.value
            current.activeSheetMode == ActiveSheetMode.NONE &&
                current.messages
                    .firstOrNull { it.sms.messageId == "sms:2" }
                    ?.decision
                    ?.whyIsThisHere
                    ?.appliedScopedRule != null
        }
        composeRule.waitForIdle()

        // Re-select loan message via inline metadata More button and open Why is this here? sheet
        composeRule.onNodeWithTag("sms_bubble_sms:2").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bubble_metadata_more_sms:2").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("why_is_this_here_card").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("why_is_this_here_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "AX-HDFCBK-S • TRAI -S (Service) prior (+0.15)",
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Scoped rule: Only similar messages from AX-HDFCBK-S",
            ).assertIsDisplayed()
        composeRule.onNodeWithTag("why_edit_rule_button").assertIsDisplayed()
        composeRule
            .onNodeWithTag("why_remove_rule_button")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp("why_remove_rule_button")
        composeRule
            .onNodeWithContentDescription("Close")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp("why_close_button")

        // Capture/verify screenshot 2: Why is this here? sheet with TRAI signal + winning scoped rule + Edit action
        val whySheetPng = File("src/test/screenshots/why_is_this_here_sheet.png")
        saveRootScreenshot(whySheetPng)

        // Clicking Edit rule navigates back to the Move message & set rule editor
        composeRule.onNodeWithTag("why_edit_rule_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("move_message_bottom_sheet").assertIsDisplayed()

        // Subsequent OTP received on AX-HDFCBK-S remains in Transactions
        fakeTelephonyRepo.receiveSms(
            ThreadSmsRecord(
                providerId = 3L,
                threadId = 1L,
                address = "AX-HDFCBK-S",
                body = "382910 is your OTP for NetBanking login. Do not share.",
                timestampEpochMs = 1_764_927_000_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            ),
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.messages
                .any { it.sms.messageId == "sms:3" }
        }
        val otpEvaluated =
            viewModel.uiState.value.messages
                .first { it.sms.messageId == "sms:3" }
        assertEquals(SmsCategory.TRANSACTIONS, otpEvaluated.decision.category)
    }

    @Test
    fun `displays phishing warning banner when OTP or debit text arrives on Promotional -P sender`() {
        val phishingMessages =
            listOf(
                IncomingSms(
                    messageId = "p-phish-1",
                    sender = "VK-FAKEBK-P",
                    body =
                        "URGENT: 492817 is your OTP to reactivate suspended account. " +
                            "Rs. 49,999 debited from A/c XX1234. Verify at bit.ly/kyc-fix",
                    timestampEpochMs = 1_764_928_000_000L,
                    formattedTime = "12:30 PM",
                ),
            )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(phishingMessages) }
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("VK-FAKEBK-P"),
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Promotional (-P)").assertIsDisplayed()
        composeRule
            .onNodeWithTag("phishing_warning_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("phishing_warning_banner")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
        val phishingPng = File("src/test/screenshots/phishing_banner_conversation.png")
        saveRootScreenshot(phishingPng)

        composeRule.onNodeWithTag("sms_bubble_p-phish-1").performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("bubble_inline_metadata_p-phish-1")) and
                    androidx.compose.ui.test
                        .hasText("Promotions", substring = true),
            ).assertIsDisplayed()
    }

    @Test
    fun `renders outbound Sent and Failed bubbles with Retry, dual-SIM chip, Hindi 2-segment counter, and captures Stitch screenshot`() {
        val threadItems =
            listOf(
                IncomingSms(
                    messageId = "sms:101",
                    sender = "+91 98201 44120",
                    body = "Did you reach the Pune office safely?",
                    timestampEpochMs = 1_764_920_000_000L,
                    formattedTime = "10:12 AM",
                ),
                IncomingSms(
                    messageId = "sms:102",
                    sender = "+91 98201 44120",
                    body = "Yes, just reached! Will share the notes shortly.",
                    timestampEpochMs = 1_764_920_060_000L,
                    formattedTime = "10:13 AM",
                ),
                IncomingSms(
                    messageId = "sms:103",
                    sender = "+91 98201 44120",
                    body = "Sending the gate pass code now: 482910",
                    timestampEpochMs = 1_764_920_120_000L,
                    formattedTime = "10:14 AM",
                ),
            )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadItems) }
        val hindi75 = "नमस्ते आरव, मीटिंग 3 बजे शुरू होगी। कृपया समय पर जुड़ें और सभी नोट्स लाएं।!"
        assertEquals(75, hindi75.length)

        var retriedUri: String? = null
        val sims =
            listOf(
                com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    isDefaultSms = true,
                ),
                com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                    subscriptionId = 2,
                    simSlotIndex = 1,
                    carrierName = "Jio",
                    displayName = "Jio",
                    isDefaultSms = false,
                ),
            )
        val uiState =
            ConversationMoveUiState(
                threadHeader =
                    com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
                        .parse("Aarav Sharma"),
                dateLabel = "Today",
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                outboundMetaByMessageId =
                    mapOf(
                        "sms:102" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/102",
                                status = OutboundMessageStatus.SENT,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                        "sms:103" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/103",
                                status = OutboundMessageStatus.FAILED,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                    ),
                replyDraft = hindi75,
                availableSims = sims,
                selectedSubscriptionId = 2,
                hasReadPhoneStatePermission = true,
                isSmsRoleHeld = true,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = uiState,
                        onRetryFailedMessage = { uri -> retriedUri = uri },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Verify Sent bubble, Failed bubble + Retry button, SIM 2 chip, and 75-char Hindi 2-segment UCS-2 counter
        composeRule.onNodeWithText("10:13 AM · SIM 1 · Sent").assertIsDisplayed()
        composeRule.onNodeWithText("Failed to send · SIM 1").assertIsDisplayed()
        composeRule.onNodeWithText("SIM 2 · Jio").assertIsDisplayed()
        composeRule.onNodeWithText("75 chars · 59 left · 2 SMS (Unicode)").assertIsDisplayed()

        // Guardrail: never render "Delivered"
        composeRule.onNodeWithText("Delivered", substring = true).assertDoesNotExist()

        // Capture/verify screenshot matching Stitch mockup
        val replyBarPng = File("src/test/screenshots/conversation_reply_bar_and_bubbles.png")
        saveRootScreenshot(replyBarPng)

        // Verify 48.dp minimum touch target bounds on Retry button and SIM selector chip
        composeRule.onNodeWithTag("retry_sms_sms:103").assertMinTouchTarget48dp("retry_sms_sms:103")
        composeRule.onNodeWithTag("conversation_sim_chip").assertMinTouchTarget48dp("conversation_sim_chip")

        // Tap Retry button -> invokes retry callback with failed row URI
        composeRule.onNodeWithTag("retry_sms_sms:103").performClick()
        assertEquals("content://sms/103", retriedUri)
    }

    @Test
    fun `overflow menu displays Lock conversation to Vault and Move to Trash actions and invokes callbacks`() {
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadMessages) }
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        var lockedToVaultCount = 0
        var movedToTrashCount = 0

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = uiState,
                        onLockConversationToVault = { lockedToVaultCount++ },
                        onMoveConversationToTrash = { movedToTrashCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Open overflow menu -> Move to Trash in primary sheet, then Thread details & privacy -> Lock conversation to Vault
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Move to Trash").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lock conversation to Vault").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_menu_lock_to_vault").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_vault_lock_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_lock_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, lockedToVaultCount)

        // Re-open overflow menu and click Move to Trash
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_move_to_trash").performClick()
        composeRule.waitForIdle()
        assertEquals(1, movedToTrashCount)
    }

    @Test
    fun `renders multi-day conversation with clear visual hierarchy in light and dark themes`() {
        val dayOneBase = 1_764_833_600_000L // 2025-12-04
        val dayTwoBase = 1_764_920_000_000L // 2025-12-05
        val threadItems =
            listOf(
                IncomingSms(
                    messageId = "multi-1",
                    sender = "+91 98201 44120",
                    body = "Hey! Are we still on for the architecture review tomorrow?",
                    timestampEpochMs = dayOneBase,
                    formattedTime = "6:40 PM",
                ),
                IncomingSms(
                    messageId = "multi-2",
                    sender = "+91 98201 44120",
                    body = "Yes, 10 AM works great.",
                    timestampEpochMs = dayOneBase + 120_000L,
                    formattedTime = "6:42 PM",
                ),
                IncomingSms(
                    messageId = "multi-3",
                    sender = "+91 98201 44120",
                    body = "Did you reach the Pune office safely?",
                    timestampEpochMs = dayTwoBase,
                    formattedTime = "10:12 AM",
                ),
                IncomingSms(
                    messageId = "multi-4",
                    sender = "+91 98201 44120",
                    body = "On my way!",
                    timestampEpochMs = dayTwoBase + 60_000L,
                    formattedTime = "10:13 AM",
                ),
                IncomingSms(
                    messageId = "multi-5",
                    sender = "+91 98201 44120",
                    body = "Sending the gate pass code now: 482910",
                    timestampEpochMs = dayTwoBase + 120_000L,
                    formattedTime = "10:14 AM",
                ),
            )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadItems) }
        val sims =
            listOf(
                com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    isDefaultSms = true,
                ),
                com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                    subscriptionId = 2,
                    simSlotIndex = 1,
                    carrierName = "Jio",
                    displayName = "Jio",
                    isDefaultSms = false,
                ),
            )
        val uiState =
            ConversationMoveUiState(
                threadHeader =
                    com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
                        .parse("Aarav Sharma"),
                dateLabel = "Today",
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                outboundMetaByMessageId =
                    mapOf(
                        "multi-2" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/202",
                                status = OutboundMessageStatus.SENT,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                        "multi-4" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/204",
                                status = OutboundMessageStatus.SENT,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                        "multi-5" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/205",
                                status = OutboundMessageStatus.FAILED,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                    ),
                replyDraft = "See you at Gate 2 in 5 mins",
                availableSims = sims,
                selectedSubscriptionId = 2,
                hasReadPhoneStatePermission = true,
                isSmsRoleHeld = true,
            )

        var darkMode by androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme(darkTheme = darkMode) {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_top_bar_avatar")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        composeRule.onNodeWithText("AS").assertDoesNotExist()
        assertEquals("AS", extractSenderInitials("Aarav Sharma"))
        composeRule.onNodeWithText("On my way!").assertIsDisplayed()
        composeRule.onNodeWithText("10:13 AM · SIM 1 · Sent").assertIsDisplayed()
        composeRule.onNodeWithText("Failed to send · SIM 1").assertIsDisplayed()

        val lightPng = File("src/test/screenshots/conversation_thread_light.png")
        saveRootScreenshot(lightPng)

        composeRule.runOnIdle { darkMode = true }
        composeRule.waitForIdle()

        val darkPng = File("src/test/screenshots/conversation_thread_dark.png")
        saveRootScreenshot(darkPng)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `Move and Why sheets render inside modal dialog without sibling scrim and dismiss on Back and Escape`() {
        val fakeTelephonyRepo = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords())
        val viewModel = createTestLiveConversationViewModel(context, repository, fakeTelephonyRepo)
        viewModel.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 1L)

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onSelectMessage = viewModel::selectMessageForMove,
                        onSelectDestination = viewModel::selectDestination,
                        onSelectScope = viewModel::selectScope,
                        onApplyScopedMove = viewModel::applyScopedMove,
                        onJustThisMessageClick = viewModel::applyJustThisMessageMove,
                        onOpenWhyIsThisHere = viewModel::openWhyIsThisHere,
                        onEditRuleFromWhySheet = viewModel::openEditRuleSheet,
                        onDeleteActiveRule = viewModel::removeRule,
                        onDismissSheet = viewModel::dismissSheet,
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.messages.size == 2
        }
        composeRule.runOnIdle { viewModel.selectMessageForMove("sms:2") }
        composeRule.waitForIdle()

        // No sibling Box scrim exists; Move sheet is rendered in a modal Dialog window
        composeRule.onNodeWithTag("sheet_scrim").assertDoesNotExist()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("move_message_bottom_sheet") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        // Switching to Why sheet keeps modal Dialog active
        composeRule.onNodeWithTag("why_is_this_here_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("why_is_this_here_sheet") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        // Pressing Back dismisses Why sheet
        composeRule.onNodeWithTag("why_is_this_here_sheet").performKeyInput {
            pressKey(Key.Back)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("why_is_this_here_sheet").assertDoesNotExist()
        assertEquals(ActiveSheetMode.NONE, viewModel.uiState.value.activeSheetMode)

        // Re-open Move sheet via inline metadata More button and verify Escape dismisses it
        composeRule.onNodeWithTag("sms_bubble_sms:2").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bubble_metadata_more_sms:2").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasTestTag("move_message_bottom_sheet") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("move_message_bottom_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("move_message_bottom_sheet").assertDoesNotExist()
        assertEquals(ActiveSheetMode.NONE, viewModel.uiState.value.activeSheetMode)
    }

    @Test
    fun `maintains 48dp touch bounds and non-overlapping chips at 200 percent font scale`() {
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadMessages) }
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = evaluated,
                selectedMessageId = "msg-loan-2",
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                selectedDestination = SmsCategory.PROMOTIONS,
                selectedScope = RuleScope.SIMILAR_MESSAGES,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(390.dp)
                                .height(844.dp),
                    ) {
                        ConversationMoveRuleScreen(state = uiState)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertDestinationChipsAccessibleAt200Percent()

        val moveSheet200Png = File("src/test/screenshots/move_message_sheet_font200.png")
        saveRootScreenshot(moveSheet200Png)
    }

    private fun assertDestinationChipsAccessibleAt200Percent() {
        val chipTags =
            listOf(
                "dest_chip_TRANSACTIONS",
                "dest_chip_PROMOTIONS",
                "dest_chip_PERSONAL",
                "dest_chip_CUSTOM_FOLDER",
            )
        val bounds =
            chipTags.map { tag ->
                composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            }
        bounds.zipWithNext().forEachIndexed { idx, (leftChip, rightChip) ->
            assertTrue(
                "Adjacent destination chips at 200% font scale must not overlap (${chipTags[idx]} vs ${chipTags[idx + 1]}): " +
                    "$leftChip vs $rightChip",
                leftChip.right <= rightChip.left || leftChip.bottom <= rightChip.top,
            )
        }
        chipTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.performScrollTo()
            node.assertMinTouchTarget48dp(tag)
        }
        composeRule.onNodeWithTag("dest_chip_TRANSACTIONS").performScrollTo()
    }

    @Test
    fun `ConversationTopBar renders resolved contact name with raw phone number subtitle and initials`() {
        val personalMessages =
            listOf(
                IncomingSms(
                    messageId = "msg-contact-1",
                    sender = "+91 98201 44510",
                    body = "Hi! Are we still on for lunch today?",
                    timestampEpochMs = 1_764_920_040_000L,
                    formattedTime = "10:14 AM",
                ),
            )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(personalMessages) }
        val uiState =
            ConversationMoveUiState(
                threadHeader =
                    com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
                        .parse("+91 98201 44510"),
                contactDisplayName = "Ananya Sharma",
                contactPhotoUri = null,
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Ananya Sharma")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Ananya Sharma", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("+91 98201 44510", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("conversation_top_bar_avatar")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Ananya Sharma")
        composeRule.onNodeWithText("AS").assertDoesNotExist()
        assertEquals("AS", extractSenderInitials("Ananya Sharma"))
    }

    private fun SemanticsNodeInteraction.assertMinTouchTarget48dp(label: String): SemanticsNodeInteraction {
        val bounds = fetchSemanticsNode().touchBoundsInRoot
        val widthDp = with(composeRule.density) { bounds.width.toDp() }
        val heightDp = with(composeRule.density) { bounds.height.toDp() }
        assertTrue("$label touch width ($widthDp) must be >= 48.dp", widthDp >= 48.dp)
        assertTrue("$label touch height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)
        return this
    }

    private fun saveRootScreenshot(file: File) {
        val roots =
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test
                        .isRoot(),
                ).fetchSemanticsNodes()
        if (roots.size == 1) {
            composeRule
                .onNode(
                    androidx.compose.ui.test
                        .isRoot(),
                ).captureRoboImage(file = file)
        } else {
            saveCompositeWindowScreenshot(file)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun saveCompositeWindowScreenshot(outputFile: File) {
        val views: List<View> =
            runCatching {
                val wmgClass = Class.forName("android.view.WindowManagerGlobal")
                val instance = wmgClass.getMethod("getInstance").invoke(null)
                val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
                (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
            }.getOrElse { emptyList() }
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        val imageView =
            ImageView(baseView.context).apply {
                setImageBitmap(bitmap)
                measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                layout(0, 0, width, height)
            }
        imageView.captureRoboImage(file = outputFile)
    }

    private fun ConversationMoveUiState.withDeterministicRuleIds(): ConversationMoveUiState =
        copy(
            messages =
                messages.map { item ->
                    val suffixPattern = Regex("_[0-9a-f]{8}$")
                    val normalizedWinningId = item.decision.winningRuleId.replace(suffixPattern, "_deterministic")
                    val rule = item.decision.whyIsThisHere.appliedScopedRule
                    val normalizedRule =
                        rule?.copy(ruleId = rule.ruleId.replace(suffixPattern, "_deterministic"))
                    item.copy(
                        decision =
                            item.decision.copy(
                                winningRuleId = normalizedWinningId,
                                whyIsThisHere =
                                    item.decision.whyIsThisHere.copy(
                                        appliedScopedRule = normalizedRule,
                                    ),
                            ),
                    )
                },
        )
}
