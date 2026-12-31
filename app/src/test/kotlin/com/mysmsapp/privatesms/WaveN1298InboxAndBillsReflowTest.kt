package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1298InboxAndBillsReflowTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun inboxThreadRow_keepsSingleLineInlineHeaderAtStandardScale() {
        val longSender = "International Corporate Treasury & Vendor Disbursement Desk"
        val thread =
            InboxThreadSummary(
                threadKey = "thread:std-1",
                threadId = 101L,
                senderAddress = "+15550101010",
                displayTitle = longSender,
                avatarInitials = "IC",
                snippet = "Monthly statement ready",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "2:15 PM",
                unreadCount = 1,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    leftSwipeAction = InboxSwipeAction.ARCHIVE,
                    rightSwipeAction = InboxSwipeAction.PIN,
                    isSmsRoleHeld = true,
                    showOverflowMenu = true,
                    onClick = {},
                    onLongClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val titleLayout = getTextLayoutResult(longSender)
        assertEquals("Expected single-line sender title at 1.0f", 1, titleLayout.lineCount)
        assertTrue("Expected ellipsis on long sender at 1.0f", titleLayout.isLineEllipsized(0))

        val titleBounds = composeRule.onNodeWithText(longSender, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val timeBounds = composeRule.onNodeWithText("2:15 PM", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected timestamp inline beside title at 1.0f: title=$titleBounds time=$timeBounds",
            timeBounds.left >= titleBounds.right - 1.dp && timeBounds.top < titleBounds.bottom,
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun inboxThreadRow_wrapsSenderTitleAndPreservesSemanticsAt200PercentScale() {
        val longSender = "Priya Sharma Corporate Treasury Alerts"
        val thread =
            InboxThreadSummary(
                threadKey = "thread:scaled-1",
                threadId = 102L,
                senderAddress = "+15550101011",
                displayTitle = longSender,
                avatarInitials = "PS",
                snippet = "Transfer confirmed",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "2:15 PM",
                unreadCount = 2,
                isMms = false,
                isPinned = true,
                category = SmsCategory.PERSONAL,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 1,
                    isSelected = false,
                    leftSwipeAction = InboxSwipeAction.ARCHIVE,
                    rightSwipeAction = InboxSwipeAction.PIN,
                    isSmsRoleHeld = true,
                    showOverflowMenu = true,
                    onClick = {},
                    onLongClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val rowNode =
            composeRule
                .onNodeWithTag(InboxTestTags.threadRow(thread.threadKey))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val customActions = rowNode.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue("Expected custom accessibility actions intact", customActions.isNotEmpty())

        val titleLayout = assertNoClippingOrEllipsis(longSender)
        assertTrue("Expected wrapped sender title at 2.0f, got ${titleLayout.lineCount}", titleLayout.lineCount > 1)
        composeRule.onNodeWithText("2:15 PM", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.pinIndicator(thread.threadKey), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun starredMessageRow_keepsSingleLineInlineHeaderAtStandardScale() {
        val longSender = "Global Consumer Banking Fraud Monitoring Operations"
        val item =
            InboxStarredMessageItem(
                messageId = "sms:std-star-1",
                threadId = 201L,
                senderAddress = "+15550202020",
                senderDisplayName = longSender,
                bodySnippet = "Your card ending 4421 was verified",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "11:45 AM",
                isUnread = true,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxStarredMessageRow(
                    item = item,
                    parentThread = null,
                    paletteIndex = 0,
                    onClick = {},
                    onUnstarClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val layout = getTextLayoutResult(longSender)
        assertEquals("Expected single-line starred sender at 1.0f", 1, layout.lineCount)
        assertTrue("Expected ellipsis on long starred sender at 1.0f", layout.isLineEllipsized(0))

        val titleBounds = composeRule.onNodeWithText(longSender, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val timeBounds = composeRule.onNodeWithText("11:45 AM", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected timestamp inline beside starred sender at 1.0f: title=$titleBounds time=$timeBounds",
            timeBounds.left >= titleBounds.right - 1.dp && timeBounds.top < titleBounds.bottom,
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun starredMessageRow_wrapsSenderTitleAndReflowsTimestampAt200PercentScale() {
        val longSender = "Global Consumer Banking Fraud Monitoring"
        val item =
            InboxStarredMessageItem(
                messageId = "sms:scaled-star-1",
                threadId = 202L,
                senderAddress = "+15550202021",
                senderDisplayName = longSender,
                bodySnippet = "Gate code is 4829",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "Yesterday",
                isUnread = false,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxStarredMessageRow(
                    item = item,
                    parentThread = null,
                    paletteIndex = 2,
                    onClick = {},
                    onUnstarClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow(item.messageId)).assertIsDisplayed()
        val layout = assertNoClippingOrEllipsis(longSender)
        assertTrue("Expected wrapped starred sender at 2.0f, got ${layout.lineCount}", layout.lineCount > 1)
        composeRule.onNodeWithText("Yesterday", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun recentOtpCard_keepsSingleLineCodeAtStandardScale() {
        val nowMs = 1_765_500_000_000L
        val item =
            RecentOtpItem(
                threadKey = "thread:otp-std",
                senderTitle = "HDFC Bank",
                code = "48291037",
                receivedEpochMs = nowMs - 60_000L,
                isUnread = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsStrip(
                    items = listOf(item),
                    nowEpochMs = nowMs,
                    onCopyOtp = {},
                    onOpenOtpThread = {},
                )
            }
        }
        composeRule.waitForIdle()

        val layout = getTextLayoutResult("48291037")
        assertEquals("Expected single-line OTP code at 1.0f", 1, layout.lineCount)
        assertFalse("Expected 8-digit OTP code to fit without ellipsis at 1.0f", layout.isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun recentOtpCard_displaysFullEightDigitCodeWithoutEllipsisAt200PercentScale() {
        val nowMs = 1_765_500_000_000L
        val code = "48291037"
        val item =
            RecentOtpItem(
                threadKey = "thread:otp-scaled",
                senderTitle = "HDFC Bank Verification",
                code = code,
                receivedEpochMs = nowMs - 60_000L,
                isUnread = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsStrip(
                    items = listOf(item),
                    nowEpochMs = nowMs,
                    onCopyOtp = {},
                    onOpenOtpThread = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RecentOtpsTestTags.card(item.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.codeTarget(item.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton(item.threadKey)).assertIsDisplayed()
        assertNoClippingOrEllipsis(code)
    }

    @Test
    fun upcomingBillsWidget_suppressesDuplicateTotalLabelAndAllowsTwoLineAmountWrapping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val now = 1_765_500_000_000L
        val rows =
            (0 until MAX_UPCOMING_BILLS_WIDGET_ROWS).map { index ->
                UpcomingBillWidgetRow(
                    reminderId = "bill-$index",
                    displayTitle = "Utility Provider Account $index",
                    dueEpochMs = now + (index + 1) * 86_400_000L,
                    remainingAmountPaise = 123_456_700L + index * 100_000L,
                    isOverdue = index == 0,
                )
            }
        val state =
            UpcomingBillsWidgetState.Content(
                unpaidBillsCount = rows.size,
                overdueBillsCount = 1,
                unpaidBillsTotalPaise = rows.sumOf { it.remainingAmountPaise ?: 0L },
                hideBalances = false,
                rows = rows,
            )

        val inflated =
            UpcomingBillsWidgetRenderer
                .buildRemoteViews(context, state, nowEpochMs = now)
                .apply(context, FrameLayout(context))

        val totalLabel = inflated.findViewById<TextView>(R.id.widget_bills_total_label)
        assertEquals(
            "Expected widget_bills_total_label excluded from TalkBack to avoid duplicate announcement",
            View.IMPORTANT_FOR_ACCESSIBILITY_NO,
            totalLabel.importantForAccessibility,
        )

        val totalAmount = inflated.findViewById<TextView>(R.id.widget_bills_total_amount)
        assertTrue(
            "Expected widget_bills_total_amount contentDescription to include Total remaining",
            totalAmount.contentDescription.toString().startsWith("Total remaining "),
        )
        assertEquals(2, totalAmount.maxLines)
        assertEquals(TextUtils.TruncateAt.END, totalAmount.ellipsize)

        val rowAmountIds =
            listOf(
                R.id.widget_bills_row_0_amount,
                R.id.widget_bills_row_1_amount,
                R.id.widget_bills_row_2_amount,
                R.id.widget_bills_row_3_amount,
                R.id.widget_bills_row_4_amount,
            )
        for (amountId in rowAmountIds) {
            val amountView = inflated.findViewById<TextView>(amountId)
            assertEquals("Expected maxLines=2 for amount view $amountId", 2, amountView.maxLines)
            assertEquals("Expected ellipsize=END for amount view $amountId", TextUtils.TruncateAt.END, amountView.ellipsize)
        }
    }

    private fun assertNoClippingOrEllipsis(text: String): TextLayoutResult {
        val layout = getTextLayoutResult(text)
        assertEquals("Expected relaxed maxLines for '$text'", Int.MAX_VALUE, layout.layoutInput.maxLines)
        assertFalse("Expected '$text' without vertical overflow", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line of '$text' not to be ellipsized", layout.isLineEllipsized(line))
            assertTrue(
                "Expected line $line of '$text' to fit within layout width " +
                    "(lineRight=${layout.getLineRight(line)}, width=${layout.size.width})",
                layout.getLineRight(line) <= layout.size.width + 1f,
            )
        }
        return layout
    }

    private fun getTextLayoutResult(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
        return layouts.first()
    }
}
