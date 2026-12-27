package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveR2RemindersTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun reminderCards_exposeButtonRoleSemanticsForClickableCards() {
        val suggested =
            ReminderCardUiModel(
                reminderId = "sug-1",
                reminderType = ReminderType.TRAVEL,
                title = "Flight 6E-204",
                subtitle = "Detected from SMS",
                scheduleSummary = "Dec 18, 7:15 AM",
                sourceMessageId = 101L,
            )
        val active =
            ReminderCardUiModel(
                reminderId = "act-1",
                reminderType = ReminderType.BILL,
                title = "BESCOM Bill",
                subtitle = "Due tomorrow",
                scheduleSummary = "Dec 19, 9:00 AM",
                amountPaise = 184_050L,
                sourceMessageId = 102L,
            )
        val autoPay =
            SmartReminderItem(
                reminderId = "ap-1",
                sourceSmsId = "sms-9001",
                linkedTransactionId = "txn-9001",
                title = "Netflix AutoPay",
                provider = "HDFC Bank",
                accountLast4 = "4321",
                amountPaise = 64_950L,
                dueAtEpochMillis = 1_765_000_000_000L,
                state = ReminderLifecycleState.ACTIVE,
                umnOrMandateRef = "UMN98765",
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            suggestedReminders = listOf(suggested),
                            activeReminders = listOf(active),
                            autoPayNotices = listOf(autoPay),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val buttonRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val noRoleMatcher = SemanticsMatcher.keyNotDefined(SemanticsProperties.Role)
        composeRule.onNodeWithTag("suggested_reminder_card_sug-1").assert(noRoleMatcher)
        composeRule.onNodeWithTag("suggested_view_sms_sug-1").assert(buttonRoleMatcher)
        composeRule.onNodeWithTag("autopay_notice_ap-1").assert(buttonRoleMatcher)
        composeRule.onNodeWithText("₹649.50").assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("reminder_card_act-1"))
        composeRule.onNodeWithTag("reminder_card_act-1").assert(noRoleMatcher)
        composeRule.onNodeWithTag("reminder_more_act-1").assert(buttonRoleMatcher)
        // Verify paise are formatted with InrCurrencyFormatter (not truncated via paise / 100)
        composeRule.onNodeWithText("₹1,840.50").assertIsDisplayed()
    }

    @Test
    fun loadingState_exposesAccessibleProgressIndicatorWithPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(state = RemindersUiState(isLoading = true))
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.LOADING_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Loading reminders…")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun formatReminderDateTime_respectsDefaultLocaleInsteadOfHardcodingUs() {
        val originalLocale = Locale.getDefault()
        try {
            val epochMillis = 1_736_947_800_000L // Jan 15, 2025 13:30 UTC
            Locale.setDefault(Locale.US)
            val usFormatted = TelephonyTimeFormatters.formatDateTime(epochMillis, zoneId = ZoneOffset.UTC)

            Locale.setDefault(Locale.FRANCE)
            val frFormatted = TelephonyTimeFormatters.formatDateTime(epochMillis, zoneId = ZoneOffset.UTC)

            assertEquals("Jan 15, 1:30 PM", usFormatted)
            assertNotEquals("Formatter must respect Locale.getDefault()", usFormatted, frFormatted)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
