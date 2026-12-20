package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN16SimNoMainThreadIpcTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val dualSims =
        listOf(
            ActiveSimSlot(
                subscriptionId = 11,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                isDefaultSms = true,
                iconTintArgb = 0xFF00796B.toInt(),
            ),
            ActiveSimSlot(
                subscriptionId = 22,
                simSlotIndex = 1,
                carrierName = "Jio",
                displayName = "Jio",
                isDefaultSms = false,
                iconTintArgb = 0xFF3949AB.toInt(),
            ),
        )

    @Test
    fun allMessagesScreen_doesNotQuerySubscriptionManagerOnMainThread() {
        val subscriptionQueries = AtomicInteger(0)
        val trackingContext = createTrackingContext(subscriptionQueries)
        val sampleRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms:1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Your statement is ready",
                    timestampEpochMillis = 1_700_000_000_000L,
                    simSlot = 1,
                    category = SmsCategory.TRANSACTIONS.name,
                ),
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides trackingContext) {
                MySmsTheme {
                    Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                        AllMessagesScreen(
                            messages = sampleRecords,
                            highlightedSmsId = null,
                            availableSims = dualSims,
                            messageSubIdBySmsId = mapOf("sms:1" to 11),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            "AllMessagesScreen must not query SubscriptionManager on the main thread",
            0,
            subscriptionQueries.get(),
        )
    }

    @Test
    fun conversationMoveRuleScreen_doesNotQuerySubscriptionManagerOnMainThread() {
        val subscriptionQueries = AtomicInteger(0)
        val header = TraiHeaderParser.parse("+919820144510")
        val state =
            ConversationMoveUiState(
                threadHeader = header,
                messages = listOf(buildSampleEvaluatedMessage(header)),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                availableSims = dualSims,
                selectedSubscriptionId = 11,
                hasReadPhoneStatePermission = true,
                messageSimLabelByMessageId = mapOf("sms:10" to "SIM 1 · Airtel"),
                messageSubIdByMessageId = mapOf("sms:10" to 11),
            )

        composeRule.setContent {
            val activityContext = LocalContext.current
            val trackingContext = createTrackingContext(subscriptionQueries, baseContext = activityContext)
            CompositionLocalProvider(LocalContext provides trackingContext) {
                MySmsTheme {
                    Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                        ConversationMoveRuleScreen(state = state)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            "ConversationMoveRuleScreen must not query SubscriptionManager on the main thread",
            0,
            subscriptionQueries.get(),
        )
    }

    private fun buildSampleEvaluatedMessage(header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = "sms:10",
                    sender = "+919820144510",
                    body = "Dual SIM bubble message",
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = "10:15 AM",
                    simSlot = 1,
                ),
            decision =
                ClassificationDecision(
                    messageId = "sms:10",
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "tpl-10",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal conversation.",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message.",
                            compactCardSummary = "Personal message",
                            passbookNote = "Not a financial transaction.",
                        ),
                ),
            financialTransaction = null,
        )

    private fun createTrackingContext(
        counter: AtomicInteger,
        baseContext: Context = ApplicationProvider.getApplicationContext(),
    ): Context {
        return object : ContextWrapper(baseContext) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) {
                    counter.incrementAndGet()
                }
                return super.getSystemService(name)
            }
        }
    }
}
