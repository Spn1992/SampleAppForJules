package com.mysmsapp.privatesms.feature.finance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookIntrusionSheetUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unlockedPassbook_opensIntrusionModalSheetFromAlertAndLockBanner_andAutoDismissesOnClear() {
        setContentWithIntrusionEntries()

        // No inline history card renders above the tab bar.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON).assertIsDisplayed()
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
            .assertIsDisplayed()
            .assertTextContains("Log (3)")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Log (3), open local PIN intrusion log, 3 failed attempts recorded")
        composeRule.onNodeWithTag(PassbookTabTestTags.TAB_BAR).assertIsDisplayed()
        maybeCaptureCompositeScreenshot("/tmp/passbook_intrusion_alert_and_trigger.png")

        assertMinTouchTarget(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
        assertMinTouchTarget(FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON)
        assertMinTouchTarget(FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON)

        // Open sheet from alert's "Review log" button without erasing entries.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag("${FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX}0")
            .assertIsDisplayed()
            .assertContentDescriptionContains("Dec 22, 2026, 6:12 PM", substring = true)
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET_CLOSE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()

        // Dismiss alert banner: alert disappears, Log (3) chip stays visible, tab bar stays directly below.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
            .assertIsDisplayed()
            .assertTextContains("Log (3)")
        composeRule.onNodeWithTag(PassbookTabTestTags.TAB_BAR).assertIsDisplayed()
        maybeCaptureCompositeScreenshot("/tmp/passbook_intrusion_banner_dismissed.png")

        // Open sheet from lock banner chip and inspect all 3 rows + Clear history button.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()
        composeRule.onNodeWithText("Local PIN intrusion log").assertIsDisplayed()
        composeRule.onNodeWithText("Dec 22, 2026, 6:12 PM").assertIsDisplayed()
        composeRule.onNodeWithText("Dec 21, 2026, 9:40 PM").assertIsDisplayed()
        composeRule.onNodeWithText("Dec 20, 2026, 11:05 AM").assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).assertIsDisplayed()
        maybeCaptureCompositeScreenshot("/tmp/passbook_intrusion_modal_sheet.png")

        // Confirm Clear log -> auto-dismisses sheet and hides Log (3) chip.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).assertDoesNotExist()
    }

    private fun setContentWithIntrusionEntries() {
        val sampleMessages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val seededVm = PassbookViewModel()
        runBlocking {
            seededVm.ingestMessages(
                messages = sampleMessages,
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Dec 2026",
            )
        }
        val sampleSummary = seededVm.uiState.value.summary
        val initialEntries =
            listOf(
                PinIntrusionAuditEntry(1_766_200_000_000L, PinIntrusionSurface.FINANCE),
                PinIntrusionAuditEntry(1_766_300_000_000L, PinIntrusionSurface.FINANCE),
                PinIntrusionAuditEntry(1_766_400_000_000L, PinIntrusionSurface.FINANCE),
            )
        val formattedTimes =
            mapOf(
                1_766_400_000_000L to "Dec 22, 2026, 6:12 PM",
                1_766_300_000_000L to "Dec 21, 2026, 9:40 PM",
                1_766_200_000_000L to "Dec 20, 2026, 11:05 AM",
            )

        composeRule.setContent {
            var entries by remember { mutableStateOf(initialEntries) }
            var unacknowledgedCount by remember { mutableIntStateOf(initialEntries.size) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = sampleMessages,
                            summary = sampleSummary,
                            isFinanceLockEnabled = true,
                            isFinanceLocked = false,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    unacknowledgedIntrusionCount = unacknowledgedCount,
                    intrusionAuditEntries = entries,
                    onDismissIntrusionAlert = { unacknowledgedCount = 0 },
                    onClearIntrusionHistory = {
                        entries = emptyList()
                        unacknowledgedCount = 0
                    },
                    formatIntrusionTimestamp = { millis -> formattedTimes[millis].orEmpty() },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertMinTouchTarget(tag: String) {
        val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertTrue("Expected $tag width >= 48.dp but was ${bounds.width}", bounds.width >= 48.dp)
        assertTrue("Expected $tag height >= 48.dp but was ${bounds.height}", bounds.height >= 48.dp)
    }

    @Suppress("UNCHECKED_CAST")
    private fun maybeCaptureCompositeScreenshot(path: String) {
        if (System.getenv("PASSBOOK_INTRUSION_CAPTURE_SCREENSHOTS") != "true") return
        val views: List<View> =
            runCatching {
                val wmgClass = Class.forName("android.view.WindowManagerGlobal")
                val instance = wmgClass.getMethod("getInstance").invoke(null)
                val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
                (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
            }.getOrElse { emptyList() }
        if (views.isEmpty()) return
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        FileOutputStream(File(path)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }
}
