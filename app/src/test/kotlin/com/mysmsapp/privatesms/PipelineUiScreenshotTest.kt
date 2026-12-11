package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.GeneralSmartReminder
import com.mysmsapp.privatesms.core.model.GeneralSmartReminderCategory
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.OtpCardModel
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ScamSeverity
import com.mysmsapp.privatesms.core.model.ScamSignalResult
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.inbox.ActiveSheetMode
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveUiState
import com.mysmsapp.privatesms.feature.reminders.RemindersScreen
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.io.File
import java.io.FileOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PipelineUiScreenshotTest {

    @get:Rule(order = 0)
    val registerComponentActivityRule = object : ExternalResource() {
        override fun before() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val componentActivityInfo = ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
            shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
        }
    }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun rendersStitchAlignedInboxWithWorkManagerProgressRecentOtpAndBadges() {
        val now = System.currentTimeMillis()
        val otp = OtpCardModel(
            messageId = "sms:101",
            code = "482910",
            serviceName = "HDFC Bank",
            senderAddress = "AD-HDFCBK-S",
            timestampEpochMs = now - 120_000L,
            expiresAtEpochMs = now + 480_000L,
            ruleId = "otp.hdfc_standard",
            rulePackVersion = "2.4.0",
        )
        val threads = listOf(
            InboxThreadSummary(
                threadKey = "thread:1",
                threadId = 1L,
                senderAddress = "AX-HDFCBK-S",
                displayTitle = "HDFC Bank",
                avatarInitials = "HB",
                snippet = "Spent Rs.1,450 at Blinkit via UPI Ref 431209876543. Avl Bal Rs.42,810.50",
                isMms = false,
                timestampEpochMs = now - 180_000L,
                formattedTimestamp = "2m",
                unreadCount = 1,
                category = SmsCategory.TRANSACTIONS,
                hasPassbook = true,
            ),
            InboxThreadSummary(
                threadKey = "thread:2",
                threadId = 2L,
                senderAddress = "+91 98765 43210",
                displayTitle = "+91 98765 43210",
                avatarInitials = "91",
                snippet = "URGENT: Your SBI KYC is suspended! Click bit.ly/sbi-kyc-update immediately.",
                isMms = false,
                timestampEpochMs = now - 720_000L,
                formattedTimestamp = "12m",
                unreadCount = 1,
                category = SmsCategory.GENERAL,
                scamLabel = "Impersonation",
            ),
            InboxThreadSummary(
                threadKey = "thread:3",
                threadId = 3L,
                senderAddress = "VM-IRCTCR-S",
                displayTitle = "IRCTC Rail",
                avatarInitials = "IR",
                snippet = "PNR 2456789012 · Train 12952 Rajdhani Express Confirmed Coach B4 Berth 32.",
                isMms = false,
                timestampEpochMs = now - 3_600_000L,
                formattedTimestamp = "1h",
                unreadCount = 0,
                category = SmsCategory.GENERAL,
                hasTravel = true,
            ),
        )

        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.SortingInBackground(
                            processedMessages = 48_200,
                            totalMessages = 100_000,
                            rulePackVersion = "2.4",
                        ),
                        threads = threads,
                        recentOtps = listOf(otp),
                        onOpenSettingsClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Indexing inbox offline (48,200 / 100,000)").assertIsDisplayed()
        composeRule.onNodeWithText("48%").assertIsDisplayed()
        composeRule.onNodeWithText("Rule packs v2.4 · Safe to close app, resumes automatically").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.RECENT_OTP_STRIP).assertIsDisplayed()
        composeRule.onNodeWithText("Passbook").assertIsDisplayed()
        composeRule.onNodeWithText("Scam Shield · Impersonation").assertIsDisplayed()
        composeRule.onNodeWithText("Travel").assertIsDisplayed()

        saveViewScreenshot(hostView, "/tmp/inbox_workmanager_live.png")
    }

    @Test
    fun rendersConversationScamShieldBannerAndDisabledUnknownSenderLinks() {
        val scorer = JointSmsScorer()
        val sms = IncomingSms(
            messageId = "sms-scam-1",
            sender = "+919876543210",
            body = "URGENT: Your SBI KYC is suspended! Verify now at http://bit.ly/sbi-kyc-update to avoid account block.",
            timestampEpochMs = 1_764_920_180_000L,
            formattedTime = "12:14 PM",
        )
        val decision = scorer.classify(sms)
        val scamSignal = ScamSignalResult(
            messageId = sms.messageId,
            severity = ScamSeverity.HIGH,
            categoryLabel = "Impersonation",
            title = "Bank KYC Impersonation",
            explanation = "Unknown personal number impersonating a bank with a shortened phishing link.",
            matchedRuleIds = listOf("scam.kyc_suspension"),
            unknownSenderLinksDisabled = true,
            extractedUrls = listOf("http://bit.ly/sbi-kyc-update"),
            rulePackVersion = "2.4.0",
        )

        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    ConversationMoveRuleScreen(
                        state = ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse(sms.sender),
                            messages = listOf(EvaluatedSmsMessage(sms, decision, null)),
                            selectedMessageId = sms.messageId,
                            activeSheetMode = ActiveSheetMode.NONE,
                            scamSignals = mapOf(sms.messageId to scamSignal),
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("scam_shield_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("disabled_scam_link_sms-scam-1").assertIsDisplayed()
        saveViewScreenshot(hostView, "/tmp/conversation_scam_shield.png")

        composeRule.onNodeWithTag("disabled_scam_link_sms-scam-1").performClick()
        composeRule.onNodeWithText("Link Disabled by Scam Shield").assertIsDisplayed()
    }

    @Test
    fun rendersUnifiedRemindersWithAutoPayAndMultiCategoryCards() {
        val autoPay = SmartReminderItem(
            reminderId = "rem-autopay-1",
            linkedTransactionId = "txn-netflix-1",
            sourceSmsId = "sms-ap-1",
            title = "Netflix AutoPay",
            provider = "HDFC Bank",
            amountPaise = 64_900L,
            dueAtEpochMillis = 1_765_000_000_000L,
            state = ReminderLifecycleState.ACTIVE,
            accountLast4 = "4821",
            umnOrMandateRef = "UMN982134",
        )
        val general = listOf(
            GeneralSmartReminder(
                reminderId = "rem-pnr-1",
                sourceSmsId = "sms-pnr-1",
                category = GeneralSmartReminderCategory.TRAIN_PNR,
                title = "Rajdhani Express (12952)",
                provider = "IRCTC Rail",
                dueAtEpochMillis = 1_765_500_000_000L,
                pnrOrRef = "2456789012",
                secondaryInfo = "Coach B4 · Berth 32",
                ruleId = "reminder.train_pnr",
                rulePackVersion = "2.4.0",
            ),
            GeneralSmartReminder(
                reminderId = "rem-bill-1",
                sourceSmsId = "sms-bill-1",
                category = GeneralSmartReminderCategory.BILL,
                title = "Electricity Bill Due",
                provider = "BESCOM",
                dueAtEpochMillis = 1_765_800_000_000L,
                amountPaise = 234_000L,
                ruleId = "reminder.utility_bill",
                rulePackVersion = "2.4.0",
            ),
        )

        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    RemindersScreen(
                        reminders = listOf(autoPay),
                        generalReminders = general,
                        onOpenSourceSms = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Netflix AutoPay").assertIsDisplayed()
        composeRule.onNodeWithText("Rajdhani Express (12952)").assertIsDisplayed()
        composeRule.onNodeWithText("Electricity Bill Due").assertIsDisplayed()
        composeRule.onNodeWithText("Travel · Train PNR").assertIsDisplayed()
        composeRule.onNodeWithText("Bill Due").assertIsDisplayed()
        saveViewScreenshot(hostView, "/tmp/reminders_unified.png")
    }

    private fun saveViewScreenshot(view: View?, path: String) {
        composeRule.waitForIdle()
        val target = view ?: return
        val width = target.width.coerceAtLeast(1)
        val height = target.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        target.draw(canvas)
        FileOutputStream(File(path)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }
}
