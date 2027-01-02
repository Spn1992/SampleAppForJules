package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class InboxCleanupBannerAndOtpClearTest {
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
    val composeRule = createComposeRule()

    @Test
    fun promotionsCleanupBanner_showsEligibleAndSparedCountsAndConfirmsScopedCleanup() {
        var confirmedScope: OnDemandCleanupScope? = null
        val promoThread =
            InboxThreadSummary(
                threadKey = "promo_1",
                threadId = 201L,
                senderAddress = "VM-SALE-P",
                displayTitle = "Mega Store",
                avatarInitials = "MS",
                snippet = "50% off weekend sale",
                category = SmsCategory.PROMOTIONS,
                formattedTimestamp = "10d",
                isMms = false,
                unreadCount = 0,
                timestampEpochMs = 1_795_500_000_000L,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    onOpenSettingsClick = {},
                    threads = listOf(promoThread),
                    defaultInboxTab = InboxFilterTab.PROMOTIONS,
                    promoCleanupPreview =
                        ScopedCleanupPreview(
                            scope = OnDemandCleanupScope.PROMOTIONS,
                            eligibleCount = 6,
                            sparedStarredCount = 1,
                            sparedPinnedCount = 1,
                            sparedUnreadCount = 2,
                            activeWindowDays = 7,
                        ),
                    onConfirmScopedCleanup = { confirmedScope = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.PROMO_CLEANUP_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.PROMO_CLEANUP_BUTTON)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("30 days", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("4 starred, pinned, or unread", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(OnDemandCleanupScope.PROMOTIONS, confirmedScope)
        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_DIALOG).assertDoesNotExist()
    }

    private fun sampleExpiredOtpThread(nowMs: Long): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "otp_expired",
            threadId = 301L,
            senderAddress = "AD-HDFCBK-S",
            displayTitle = "HDFC Bank",
            avatarInitials = "HB",
            snippet = "Your OTP is 849201 for login",
            category = SmsCategory.TRANSACTIONS,
            formattedTimestamp = "12m",
            isMms = false,
            unreadCount = 0,
            timestampEpochMs = nowMs - 12 * 60_000L,
            latestMessageId = "sms:301",
            isOtp = true,
        )

    @Test
    fun transactionsExpiredOtpBannerAndRecentOtpsClearExpiredButton_respectRoleAndConfirm() {
        var confirmedScope: OnDemandCleanupScope? = null
        var clearedOtpItems: List<RecentOtpItem> = emptyList()
        val nowMs = 1_796_500_000_000L
        val expiredOtpThread = sampleExpiredOtpThread(nowMs)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    onOpenSettingsClick = {},
                    threads = listOf(expiredOtpThread),
                    defaultInboxTab = InboxFilterTab.TRANSACTIONS,
                    nowEpochMsProvider = { nowMs },
                    otpExpiryMinutes = 10,
                    expiredOtpCleanupPreview =
                        ScopedCleanupPreview(
                            scope = OnDemandCleanupScope.EXPIRED_OTPS,
                            eligibleCount = 3,
                            activeWindowDays = 1,
                        ),
                    onConfirmScopedCleanup = { confirmedScope = it },
                    onConfirmClearExpiredRecentOtps = { clearedOtpItems = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.EXPIRED_OTP_CLEANUP_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.EXPIRED_OTP_CLEANUP_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(OnDemandCleanupScope.EXPIRED_OTPS, confirmedScope)

        composeRule
            .onNodeWithTag(RecentOtpsTestTags.CLEAR_EXPIRED_BUTTON)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.CLEANUP_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sms:301"), clearedOtpItems.map { it.messageId })
    }

    @Test
    fun cleanupActions_areDisabledWhenDefaultSmsRoleNotHeld() {
        val nowMs = 1_796_500_000_000L
        val expiredOtpThread =
            InboxThreadSummary(
                threadKey = "otp_expired",
                threadId = 301L,
                senderAddress = "AD-HDFCBK-S",
                displayTitle = "HDFC Bank",
                avatarInitials = "HB",
                snippet = "Your OTP is 849201 for login",
                category = SmsCategory.TRANSACTIONS,
                formattedTimestamp = "12m",
                isMms = false,
                unreadCount = 0,
                timestampEpochMs = nowMs - 12 * 60_000L,
                latestMessageId = "sms:301",
                isOtp = true,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    onOpenSettingsClick = {},
                    threads = listOf(expiredOtpThread),
                    defaultInboxTab = InboxFilterTab.TRANSACTIONS,
                    nowEpochMsProvider = { nowMs },
                    otpExpiryMinutes = 10,
                    expiredOtpCleanupPreview =
                        ScopedCleanupPreview(
                            scope = OnDemandCleanupScope.EXPIRED_OTPS,
                            eligibleCount = 3,
                            sparedStarredCount = 0,
                            sparedPinnedCount = 0,
                            sparedUnreadCount = 0,
                            activeWindowDays = 1,
                        ),
                    onConfirmScopedCleanup = {},
                    onConfirmClearExpiredRecentOtps = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.EXPIRED_OTP_CLEANUP_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(RecentOtpsTestTags.CLEAR_EXPIRED_BUTTON).assertIsNotEnabled()
    }
}
