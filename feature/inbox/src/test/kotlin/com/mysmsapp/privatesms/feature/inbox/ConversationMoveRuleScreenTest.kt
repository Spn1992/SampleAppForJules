package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.io.File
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationMoveRuleScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    private val threadMessages = listOf(
        IncomingSms(
            messageId = "msg-debit-1",
            sender = "AX-HDFCBK-S",
            body = "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
            timestampEpochMs = 1_764_920_040_000L,
            formattedTime = "10:14 AM"
        ),
        IncomingSms(
            messageId = "msg-loan-2",
            sender = "AX-HDFCBK-S",
            body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
            timestampEpochMs = 1_764_925_320_000L,
            formattedTime = "11:42 AM"
        )
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `move sheet defaults to Only similar messages, captures Stitch screenshot, and supports Why is this here edit flow`() {
        val controller = InboxMoveRuleController(
            repository = repository,
            senderHeader = "AX-HDFCBK-S",
            initialMessages = threadMessages,
            initialSelectedMessageId = "msg-loan-2",
            initialSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE
        )
        runBlocking { controller.refresh() }

        composeRule.setContent {
            val state by controller.uiState.collectAsState()
            MySmsTheme {
                Box(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                ) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onSelectMessage = controller::selectMessageForMove,
                        onSelectDestination = controller::selectDestination,
                        onSelectScope = controller::selectScope,
                        onApplyScopedMove = { runBlocking { controller.applyScopedMove() } },
                        onJustThisMessageClick = { runBlocking { controller.applyJustThisMessageMove() } },
                        onOpenWhyIsThisHere = controller::openWhyIsThisHere,
                        onEditRuleFromWhySheet = controller::openEditRuleSheet,
                        onDeleteActiveRule = { id -> runBlocking { controller.removeRule(id) } },
                        onDismissSheet = controller::dismissSheet
                    )
                }
            }
        }

        composeRule.waitForIdle()

        // Verify header, Why card, default Promotions chip, and default Only similar messages radio card
        composeRule.onNodeWithText("AX-HDFCBK-S").assertIsDisplayed()
        composeRule.onNodeWithText("Service (-S)").assertIsDisplayed()
        composeRule.onNodeWithText("Move message & set rule").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Matched TRAI -S header, overridden by Loan offer intent (not added to Passbook)"
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("dest_chip_PROMOTIONS").assertIsSelected()
        composeRule.onNodeWithTag("dest_chip_TRANSACTIONS").assertIsNotSelected()
        val destChipTags = listOf(
            "dest_chip_TRANSACTIONS",
            "dest_chip_PROMOTIONS",
            "dest_chip_PERSONAL",
            "dest_chip_CUSTOM_FOLDER",
        )
        val destChipBounds = destChipTags.map { tag ->
            composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        destChipBounds.zipWithNext().forEachIndexed { idx, (leftChip, rightChip) ->
            assertTrue(
                "Adjacent destination chips ${destChipTags[idx]} and ${destChipTags[idx + 1]} must not overlap: $leftChip vs $rightChip",
                leftChip.right <= rightChip.left,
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

        // Capture screenshot 1: Move message & set rule sheet (matching Stitch mockup)
        val moveSheetPng = File("/tmp/move_message_sheet.png")
        saveRootScreenshot(moveSheetPng)
        assertTrue(moveSheetPng.exists() && moveSheetPng.length() > 0)

        // Apply the scoped rule, then re-open Why is this here? to verify TRAI suffix + winning user rule + Edit action
        composeRule.onNodeWithTag("primary_move_cta").performClick()
        composeRule.waitForIdle()

        // Re-select loan message and open Why is this here? sheet
        composeRule.onNodeWithTag("sms_bubble_msg-loan-2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("why_is_this_here_card").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("why_is_this_here_sheet").assertIsDisplayed()
        composeRule.onNodeWithText(
            "AX-HDFCBK-S • TRAI -S (Service) prior (+0.15)"
        ).assertIsDisplayed()
        composeRule.onNodeWithText(
            "Scoped rule: Only similar messages from AX-HDFCBK-S"
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("why_edit_rule_button").assertIsDisplayed()
        composeRule.onNodeWithTag("why_remove_rule_button")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp("why_remove_rule_button")
        composeRule.onNodeWithContentDescription("Close")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp("why_close_button")

        // Capture screenshot 2: Why is this here? sheet with TRAI signal + winning scoped rule + Edit action
        val whySheetPng = File("/tmp/why_is_this_here_sheet.png")
        saveRootScreenshot(whySheetPng)
        assertTrue(whySheetPng.exists() && whySheetPng.length() > 0)

        // Clicking Edit rule navigates back to the Move message & set rule editor
        composeRule.onNodeWithTag("why_edit_rule_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("move_message_bottom_sheet").assertIsDisplayed()

        // Subsequent OTP received on AX-HDFCBK-S remains in Transactions
        runBlocking {
            controller.receiveNewSms(
                IncomingSms(
                    messageId = "msg-otp-3",
                    sender = "AX-HDFCBK-S",
                    body = "382910 is your OTP for NetBanking login. Do not share.",
                    timestampEpochMs = 1_764_927_000_000L,
                    formattedTime = "12:10 PM"
                )
            )
        }
        val otpEvaluated = controller.uiState.value.messages.first { it.sms.messageId == "msg-otp-3" }
        assertEquals(SmsCategory.TRANSACTIONS, otpEvaluated.decision.category)
    }

    @Test
    fun `displays phishing warning banner when OTP or debit text arrives on Promotional -P sender`() {
        val phishingMessages = listOf(
            IncomingSms(
                messageId = "p-phish-1",
                sender = "VK-FAKEBK-P",
                body = "URGENT: 492817 is your OTP to reactivate suspended account. Rs. 49,999 debited from A/c XX1234. Verify at bit.ly/kyc-fix",
                timestampEpochMs = 1_764_928_000_000L,
                formattedTime = "12:30 PM"
            )
        )
        val controller = InboxMoveRuleController(
            repository = repository,
            senderHeader = "VK-FAKEBK-P",
            initialMessages = phishingMessages,
            initialSheetMode = ActiveSheetMode.NONE
        )
        runBlocking { controller.refresh() }

        composeRule.setContent {
            val state by controller.uiState.collectAsState()
            MySmsTheme {
                Box(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                ) {
                    ConversationMoveRuleScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Promotional (-P)").assertIsDisplayed()
        composeRule.onNodeWithTag("phishing_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Promotions").assertIsDisplayed()

        val phishingPng = File("/tmp/phishing_banner_conversation.png")
        saveRootScreenshot(phishingPng)
        assertTrue(phishingPng.exists() && phishingPng.length() > 0)
    }

    @Test
    fun `renders outbound Sent and Failed bubbles with Retry, dual-SIM chip, Hindi 2-segment counter, and captures Stitch screenshot`() {
        val threadItems = listOf(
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
        val sims = listOf(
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
        val uiState = ConversationMoveUiState(
            threadHeader = com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser.parse("Aarav Sharma"),
            dateLabel = "Today",
            messages = evaluated,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId = mapOf(
                "sms:102" to OutboundMessageMeta(
                    providerUri = "content://sms/102",
                    status = OutboundMessageStatus.SENT,
                    simLabel = "SIM 1",
                    subscriptionId = 1,
                ),
                "sms:103" to OutboundMessageMeta(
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
                    modifier = Modifier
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
        composeRule.onNodeWithText("75 chars · 2 SMS (UCS-2)").assertIsDisplayed()

        // Guardrail: never render "Delivered"
        composeRule.onNodeWithText("Delivered", substring = true).assertDoesNotExist()

        // Capture screenshot matching Stitch mockup
        val replyBarPng = File("/tmp/conversation_reply_bar_and_bubbles.png")
        saveRootScreenshot(replyBarPng)
        assertTrue(replyBarPng.exists() && replyBarPng.length() > 0)

        // Verify 48.dp minimum touch target bounds on Retry button and SIM selector chip
        composeRule.onNodeWithTag("retry_sms_sms:103").assertMinTouchTarget48dp("retry_sms_sms:103")
        composeRule.onNodeWithTag("conversation_sim_chip").assertMinTouchTarget48dp("conversation_sim_chip")

        // Tap Retry button -> invokes retry callback with failed row URI
        composeRule.onNodeWithTag("retry_sms_sms:103").performClick()
        assertEquals("content://sms/103", retriedUri)
    }

    @Test
    fun `overflow menu displays Lock conversation to Vault and Move to Trash actions and invokes callbacks`() {
        val controller = InboxMoveRuleController(
            repository = repository,
            senderHeader = "AX-HDFCBK-S",
            initialMessages = threadMessages,
            initialSheetMode = ActiveSheetMode.NONE
        )
        runBlocking { controller.refresh() }

        var lockedToVaultCount = 0
        var movedToTrashCount = 0

        composeRule.setContent {
            val state by controller.uiState.collectAsState()
            MySmsTheme {
                Box(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                ) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onLockConversationToVault = { lockedToVaultCount++ },
                        onMoveConversationToTrash = { movedToTrashCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Open overflow menu and click Lock conversation to Vault
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lock conversation to Vault").assertIsDisplayed()
        composeRule.onNodeWithText("Move to Trash").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_menu_lock_to_vault").performClick()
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
        val threadItems = listOf(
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
        val sims = listOf(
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
        val uiState = ConversationMoveUiState(
            threadHeader = com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser.parse("Aarav Sharma"),
            dateLabel = "Today",
            messages = evaluated,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId = mapOf(
                "multi-2" to OutboundMessageMeta(
                    providerUri = "content://sms/202",
                    status = OutboundMessageStatus.SENT,
                    simLabel = "SIM 1",
                    subscriptionId = 1,
                ),
                "multi-4" to OutboundMessageMeta(
                    providerUri = "content://sms/204",
                    status = OutboundMessageStatus.SENT,
                    simLabel = "SIM 1",
                    subscriptionId = 1,
                ),
                "multi-5" to OutboundMessageMeta(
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
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
        composeRule.onNodeWithText("AS").assertIsDisplayed()
        composeRule.onNodeWithText("On my way!").assertIsDisplayed()
        composeRule.onNodeWithText("10:13 AM · SIM 1 · Sent").assertIsDisplayed()
        composeRule.onNodeWithText("Failed to send · SIM 1").assertIsDisplayed()

        val lightPng = File("/tmp/conversation_thread_light.png")
        saveRootScreenshot(lightPng)
        assertTrue(lightPng.exists() && lightPng.length() > 0)

        composeRule.runOnIdle { darkMode = true }
        composeRule.waitForIdle()

        val darkPng = File("/tmp/conversation_thread_dark.png")
        saveRootScreenshot(darkPng)
        assertTrue(darkPng.exists() && darkPng.length() > 0)
    }

    @Test
    fun `renders per-day separators, sensitive OTP copy chip, long-press 5-action bar, starred state, Draft saved indicator, and captures screenshot`() {
        val nowMs = System.currentTimeMillis()
        val yesterdayMs = nowMs - 24L * 60L * 60L * 1000L
        val threadItems = listOf(
            IncomingSms(
                messageId = "msg-otp-yesterday",
                sender = "AX-HDFCBK-S",
                body = "482916 is your OTP for HDFC NetBanking login. Valid for 10 mins. Do not share.",
                timestampEpochMs = yesterdayMs,
                formattedTime = "6:45 PM",
            ),
            IncomingSms(
                messageId = "msg-debit-today",
                sender = "AX-HDFCBK-S",
                body = "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. Avl Lmt: INR 1,42,000.",
                timestampEpochMs = nowMs - 120_000L,
                formattedTime = "10:14 AM",
            ),
            IncomingSms(
                messageId = "msg-outbound-today",
                sender = "AX-HDFCBK-S",
                body = "Received, thanks!",
                timestampEpochMs = nowMs - 60_000L,
                formattedTime = "10:15 AM",
            ),
        )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadItems) }
        val sims = listOf(
            com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                subscriptionId = 1,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                isDefaultSms = true,
            ),
        )

        var screenState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser.parse("AX-HDFCBK-S"),
                dateLabel = "Today",
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                starredMessageIds = setOf("msg-debit-today"),
                outboundMetaByMessageId = mapOf(
                    "msg-outbound-today" to OutboundMessageMeta(
                        providerUri = "content://sms/303",
                        status = OutboundMessageStatus.SENT,
                        simLabel = "SIM 1",
                        subscriptionId = 1,
                    ),
                ),
                replyDraft = "Thanks, please check my statement",
                isDraftSaved = true,
                availableSims = sims,
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
                isSmsRoleHeld = true,
            ),
        )
        val forwardedBodies = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()
        var moveTriggered = false
        var longPressedOutbound = false

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = screenState,
                        onLongPressMessage = { id ->
                            if (id == "msg-outbound-today") longPressedOutbound = true
                            screenState = screenState.copy(
                                selectedMessageId = id,
                                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
                            )
                        },
                        onCopyMessage = {
                            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
                        },
                        onForwardMessage = { msg ->
                            forwardedBodies += msg.sms.body
                            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
                        },
                        onToggleStarMessage = { id ->
                            val next = if (id in screenState.starredMessageIds) {
                                screenState.starredMessageIds - id
                            } else {
                                screenState.starredMessageIds + id
                            }
                            screenState = screenState.copy(starredMessageIds = next)
                        },
                        onDeleteMessage = { msg ->
                            deletedIds += msg.sms.messageId
                            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
                        },
                        onMoveSelectedMessage = {
                            moveTriggered = true
                            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE)
                        },
                        onDismissSheet = {
                            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Per-day separators and Draft saved indicator are rendered
        composeRule.onNodeWithText("Yesterday").assertIsDisplayed()
        composeRule.onNodeWithText("Today").assertIsDisplayed()
        val expectedDraftStatus = "Draft saved · " +
            com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
                .calculate("Thanks, please check my statement")
                .formatSummary()
        composeRule.onNodeWithText(expectedDraftStatus).assertIsDisplayed()

        // 2. Inline Copy <OTP> chip copies 482916 with ClipDescription.EXTRA_IS_SENSITIVE on API 33+
        composeRule.onNodeWithTag("copy_otp_chip_msg-otp-yesterday").assertIsDisplayed()
        composeRule.onNodeWithText("Copy 482916").performClick()
        composeRule.waitForIdle()

        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val otpClip = clipboard.primaryClip
        assertEquals("482916", otpClip?.getItemAt(0)?.text?.toString())
        assertTrue(
            "OTP clipboard copy must set EXTRA_IS_SENSITIVE on API 33+",
            otpClip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )

        // 3. Long-pressing incoming bubble opens docked 5-action bar
        composeRule.onNodeWithTag("sms_bubble_msg-debit-today").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_copy").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_forward").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_star").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_delete").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_move_to").assertIsDisplayed()

        // Capture verification screenshot matching the approved Stitch mockup
        val actionBarPng = File("/tmp/conversation_message_actions_and_otp.png")
        saveRootScreenshot(actionBarPng)
        assertTrue(actionBarPng.exists() && actionBarPng.length() > 0)

        // 4. Verify Star toggle, Copy, Forward, Delete, Move to, and outbound long-press
        composeRule.onNodeWithTag("message_action_star").performClick()
        composeRule.waitForIdle()
        assertTrue("msg-debit-today" !in screenState.starredMessageIds)

        composeRule.onNodeWithTag("message_action_forward").performClick()
        composeRule.waitForIdle()
        assertEquals(1, forwardedBodies.size)
        assertTrue(forwardedBodies.single().contains("18,450.00"))

        composeRule.onNodeWithTag("outbound_sms_bubble_msg-outbound-today").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertTrue(longPressedOutbound)
        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("msg-outbound-today"), deletedIds)

        composeRule.onNodeWithTag("sms_bubble_msg-debit-today").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_move_to").performClick()
        composeRule.waitForIdle()
        assertTrue(moveTriggered)
    }

    @Test
    fun `maintains 48dp touch bounds and non-overlapping chips at 200 percent font scale`() {
        val controller = InboxMoveRuleController(
            repository = repository,
            senderHeader = "AX-HDFCBK-S",
            initialMessages = threadMessages,
            initialSelectedMessageId = "msg-loan-2",
            initialSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
        )
        runBlocking { controller.refresh() }

        composeRule.setContent {
            val state by controller.uiState.collectAsState()
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(
                        modifier = Modifier
                            .width(390.dp)
                            .height(844.dp),
                    ) {
                        ConversationMoveRuleScreen(
                            state = state,
                            onSelectMessage = controller::selectMessageForMove,
                            onSelectDestination = controller::selectDestination,
                            onSelectScope = controller::selectScope,
                            onApplyScopedMove = { runBlocking { controller.applyScopedMove() } },
                            onJustThisMessageClick = { runBlocking { controller.applyJustThisMessageMove() } },
                            onOpenWhyIsThisHere = controller::openWhyIsThisHere,
                            onEditRuleFromWhySheet = controller::openEditRuleSheet,
                            onDeleteActiveRule = { id -> runBlocking { controller.removeRule(id) } },
                            onDismissSheet = controller::dismissSheet,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertDestinationChipsAccessibleAt200Percent()

        val moveSheet200Png = File("/tmp/move_message_sheet_font200.png")
        saveRootScreenshot(moveSheet200Png)
        assertTrue(moveSheet200Png.exists() && moveSheet200Png.length() > 0)
    }

    private fun assertDestinationChipsAccessibleAt200Percent() {
        val chipTags = listOf(
            "dest_chip_TRANSACTIONS",
            "dest_chip_PROMOTIONS",
            "dest_chip_PERSONAL",
            "dest_chip_CUSTOM_FOLDER",
        )
        val bounds = chipTags.map { tag ->
            composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        bounds.zipWithNext().forEachIndexed { idx, (leftChip, rightChip) ->
            assertTrue(
                "Adjacent destination chips at 200% font scale must not overlap (${chipTags[idx]} vs ${chipTags[idx + 1]})",
                leftChip.right <= rightChip.left,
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
        val personalMessages = listOf(
            IncomingSms(
                messageId = "msg-contact-1",
                sender = "+91 98201 44510",
                body = "Hi! Are we still on for lunch today?",
                timestampEpochMs = 1_764_920_040_000L,
                formattedTime = "10:14 AM",
            ),
        )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(personalMessages) }
        val uiState = ConversationMoveUiState(
            threadHeader = com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser.parse("+91 98201 44510"),
            contactDisplayName = "Ananya Sharma",
            contactPhotoUri = null,
            messages = evaluated,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
        )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Ananya Sharma").assertIsDisplayed()
        composeRule.onNodeWithText("+91 98201 44510").assertIsDisplayed()
        composeRule.onNodeWithText("AS").assertIsDisplayed()
    }

    private fun SemanticsNodeInteraction.assertMinTouchTarget48dp(label: String): SemanticsNodeInteraction {
        val bounds = fetchSemanticsNode().touchBoundsInRoot
        val widthDp = with(composeRule.density) { bounds.width.toDp() }
        val heightDp = with(composeRule.density) { bounds.height.toDp() }
        assertTrue("$label touch width ($widthDp) must be >= 48.dp", widthDp >= 48.dp)
        assertTrue("$label touch height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)
        return this
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun saveRootScreenshot(file: File) {
        composeRule.onNode(androidx.compose.ui.test.isRoot()).captureRoboImage(
            file = file,
            roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record)
        )
    }
}
