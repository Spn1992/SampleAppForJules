package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1138PassbookCustomSmsRulesAsyncUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val engine = PassbookLedgerEngine()

    private val sampleUncapturedSms =
        PassbookSmsRecord(
            smsId = "sms-ui-1138",
            senderAddress = "AX-KARNCO-S",
            body = "Chit #204 A/c xx8812 settled 1845.50 PTS at Dairy Co-op",
            timestampEpochMillis = 1_700_000_100_000L,
        )

    private fun setRulesSheet(
        recentSms: List<PassbookSmsRecord> = listOf(sampleUncapturedSms),
        initialTab: CustomSmsRulesSheetTab = CustomSmsRulesSheetTab.UNCAPTURED,
        onDiagnoseSms: suspend (String, String, List<CustomSmsParserRule>?) -> SmsExtractionDiagnostic,
    ) {
        val groups = engine.findUncapturedSenderGroups(listOf(sampleUncapturedSms))
        composeRule.setContent {
            MySmsTheme {
                PassbookCustomSmsRulesSheet(
                    rules = emptyList(),
                    uncapturedSenders = groups,
                    recentLocalSms = recentSms,
                    onDiagnoseSms = onDiagnoseSms,
                    onSaveRule = { rule, onResult -> onResult(CustomSmsParserRuleSaveResult.Saved(rule)) },
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onRefreshDiagnostics = {},
                    onDismiss = {},
                    initialTab = initialTab,
                )
            }
        }
    }

    private fun scrollToTag(tag: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag(tag))
    }

    private fun advanceComposeClock(millis: Long) {
        composeRule.mainClock.advanceTimeBy(millis)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
    }

    @Test
    fun `rapid 20-char typing burst in guided builder debounces live preview to a single diagnosis call`() {
        val diagnosisCount = AtomicInteger(0)
        setRulesSheet { sender, body, overrideRules ->
            diagnosisCount.incrementAndGet()
            engine.diagnoseSms(
                sms = PassbookSmsRecord("preview", sender, body, 1_700_000_100_000L),
                overrideCustomRules = overrideRules,
            )
        }

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.uncapturedAddButton("AX-KARNCO-S")).performClick()
        composeRule.waitForIdle()
        scrollToTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT)
        diagnosisCount.set(0)

        composeRule.mainClock.autoAdvance = false
        try {
            val burst = "PTS,POINTS,CRED,TKN!"
            burst.forEach { ch ->
                composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT).performTextInput(ch.toString())
                advanceComposeClock(20L)
            }
            assertEquals("Debounce should suppress intermediate calls during rapid typing", 0, diagnosisCount.get())

            advanceComposeClock(200L)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertEquals("Settled input should trigger exactly one diagnosis", 1, diagnosisCount.get())
        scrollToTag(PassbookCustomSmsRulesTestTags.LIVE_PREVIEW_CARD)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.LIVE_PREVIEW_CARD).assertIsDisplayed()
    }

    @Test
    fun `canceling builder clears pending debounced preview without invoking diagnosis`() {
        val diagnosisCount = AtomicInteger(0)
        setRulesSheet { sender, body, overrideRules ->
            diagnosisCount.incrementAndGet()
            engine.diagnoseSms(
                sms = PassbookSmsRecord("preview", sender, body, 1_700_000_100_000L),
                overrideCustomRules = overrideRules,
            )
        }

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.uncapturedAddButton("AX-KARNCO-S")).performClick()
        composeRule.waitForIdle()
        scrollToTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON)
        diagnosisCount.set(0)

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT).performTextInput("PTS")
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals(0, diagnosisCount.get())

            composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON).performClick()
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals(0, diagnosisCount.get())

            composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
            advanceComposeClock(300L)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        assertEquals("Pending debounced diagnosis must be cancelled when builder closes", 0, diagnosisCount.get())
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.LIVE_PREVIEW_CARD).assertDoesNotExist()
    }

    @Test
    fun `tester recent SMS clicks cancel stale in-flight diagnosis using latest-wins`() {
        val sms1 = PassbookSmsRecord("sms-1", "VM-HDFCBK-S", "A/c xx1111 debited Rs 100.00 at FirstShop", 1_700_000_100_000L)
        val sms2 = PassbookSmsRecord("sms-2", "VM-ICICIB-S", "A/c xx2222 debited Rs 999.00 at SecondShop", 1_700_000_200_000L)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val firstCancelled = AtomicInteger(0)

        setRulesSheet(recentSms = listOf(sms1, sms2), initialTab = CustomSmsRulesSheetTab.TESTER) { sender, body, overrideRules ->
            try {
                if (sender == sms1.senderAddress) firstGate.await() else secondGate.await()
            } catch (ce: CancellationException) {
                if (sender == sms1.senderAddress) firstCancelled.incrementAndGet()
                throw ce
            }
            engine.diagnoseSms(PassbookSmsRecord("tester", sender, body, 1_700_000_200_000L), overrideCustomRules = overrideRules)
        }

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.recentSmsChip("sms-1")).performClick()
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.recentSmsChip("sms-2")).performClick()

        secondGate.complete(Unit)
        firstGate.complete(Unit)
        composeRule.waitForIdle()

        assertTrue("First in-flight tester diagnosis should be cancelled", firstCancelled.get() >= 1)
        scrollToTag(PassbookCustomSmsRulesTestTags.TESTER_RESULT_CARD)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.TESTER_RESULT_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("SecondShop", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("FirstShop", substring = true).assertDoesNotExist()
    }
}
