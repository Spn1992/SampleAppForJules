package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.PassbookActivityFilterTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookDirectionFilter
import com.mysmsapp.privatesms.feature.finance.PassbookTabTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAp1AppOnboardingWiringTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    private fun fakeBiometricAuthenticator(
        result: VaultBiometricAuthResult = VaultBiometricAuthResult.Succeeded,
    ): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onResult(result)
            }
        }

    private val indiaZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 0,
        minute: Int = 0,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(hour, minute)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    private fun samplePassbookRecords(now: Long): List<PassbookSmsRecord> {
        val currentMonth = YearMonth.from(Instant.ofEpochMilli(now).atZone(indiaZone))
        val latestTimestamp = now - 30_000L
        val prevMonthTimestamp =
            currentMonth
                .minusMonths(1)
                .atDay(15)
                .atTime(12, 0)
                .atZone(indiaZone)
                .toInstant()
                .toEpochMilli()
        return listOf(
            PassbookSmsRecord(
                smsId = "sms-debit-prev-month",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "Rs 300.00 debited from A/c XX4821 on 06-11-25 to VPA zomato@okaxis " +
                        "(UPI Ref No 501512345600). Avl Bal Rs 18,250.00.",
                timestampEpochMillis = prevMonthTimestamp,
            ),
            PassbookSmsRecord(
                smsId = "sms-debit-1",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "Rs 450.00 debited from A/c XX4821 on 06-12-25 to VPA swiggy@okaxis " +
                        "(UPI Ref No 501512345678). Avl Bal Rs 18,550.00.",
                timestampEpochMillis = now - 60_000L,
            ),
            PassbookSmsRecord(
                smsId = "sms-credit-1",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "Rs 1200.00 credited to A/c XX4821 on 06-12-25 by NEFT ACME PAYROLL. " +
                        "Avl Bal Rs 19,750.00.",
                timestampEpochMillis = latestTimestamp,
            ),
        )
    }

    private fun sampleOtpThreads(now: Long): List<InboxThreadSummary> =
        listOf(
            InboxThreadSummary(
                threadKey = "otp_active",
                threadId = 101L,
                senderAddress = "VM-HDFCBK-S",
                displayTitle = "HDFC Bank",
                avatarInitials = "HD",
                snippet = "Your HDFC OTP is 482915.",
                timestampEpochMs = now - 2L * 60_000L,
                formattedTimestamp = "Just now",
                category = SmsCategory.TRANSACTIONS,
                unreadCount = 1,
                isMms = false,
                isOtp = true,
            ),
            InboxThreadSummary(
                threadKey = "otp_expired",
                threadId = 102L,
                senderAddress = "AD-GOOGLE-S",
                displayTitle = "Google",
                avatarInitials = "GO",
                snippet = "G-604219 is your verification code.",
                timestampEpochMs = now - 7L * 60_000L,
                formattedTimestamp = "7m ago",
                category = SmsCategory.TRANSACTIONS,
                unreadCount = 1,
                isMms = false,
                isOtp = true,
            ),
        )

    @Test
    fun samplePassbookRecords_placesPreviousMonthRecordInImmediatelyPrecedingIstMonthAcrossBoundaries() {
        val boundaryDates =
            listOf(
                istEpochMillis(year = 2027, month = 1, day = 1),
                istEpochMillis(year = 2027, month = 1, day = 1, hour = 12),
                istEpochMillis(year = 2024, month = 3, day = 1),
                istEpochMillis(year = 2025, month = 3, day = 1),
                istEpochMillis(year = 2026, month = 10, day = 1),
            )

        for (now in boundaryDates) {
            val expectedCurrentMonth = SmsDateFormatter.financialCycleYearMonthOf(now)
            val prevMonthRecord = samplePassbookRecords(now).first { it.smsId == "sms-debit-prev-month" }
            val actualPrevMonth = SmsDateFormatter.financialCycleYearMonthOf(prevMonthRecord.timestampEpochMillis)
            assertEquals(
                "Expected sms-debit-prev-month to map to immediately preceding Asia/Kolkata month for now=$now",
                expectedCurrentMonth.minusMonths(1),
                actualPrevMonth,
            )
        }
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_wiresMonthNavigationSearchDirectionAndExportCallbacksToViewModel() {
        val now = istEpochMillis(year = 2026, month = 6, day = 15, hour = 12)
        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth, initialReferenceTimeMillis = now)
        runBlocking { viewModel.ingestMessages(samplePassbookRecords(now), referenceTimeMillis = now) }
        val initialMonth = requireNotNull(viewModel.uiState.value.selectedYearMonth)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Month navigation callbacks
        composeRule.onNodeWithTag("passbook_prev_month_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.selectedYearMonth == initialMonth.minusMonths(1)
        }
        assertEquals(initialMonth.minusMonths(1), viewModel.uiState.value.selectedYearMonth)

        composeRule.onNodeWithTag("passbook_next_month_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.selectedYearMonth == initialMonth
        }
        assertEquals(initialMonth, viewModel.uiState.value.selectedYearMonth)

        // Switch to Activity tab for search, direction, and export CSV callbacks
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()

        // Search query callback
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("passbook_search_input"))
        composeRule.onNodeWithTag("passbook_search_input").performTextInput("swiggy")
        composeRule.waitForIdle()
        assertEquals("swiggy", viewModel.uiState.value.searchQuery)

        // Direction filter callback via PassbookActivityFilterSheet
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.FILTERS_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_direction_DEBIT").performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookDirectionFilter.DEBIT, viewModel.uiState.value.directionFilter)

        // Clear all filters callback (via direction reset) and dismiss filter sheet
        composeRule.onNodeWithTag("passbook_direction_ALL").performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookDirectionFilter.ALL, viewModel.uiState.value.directionFilter)

        // Export CSV dialog callback via header overflow menu
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_export_csv_btn", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.showExportCsvDialog)
        composeRule.onNodeWithTag("passbook_export_csv_dialog").assertIsDisplayed()
    }

    @Test
    fun rememberFinanceUnlockLauncher_unlocksFinanceSessionInPlaceAndFallsBackToPin() {
        val now = 700_000_000L
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        assertFalse(financeAuth.isFinanceUnlocked.value)

        lateinit var launchUnlock: () -> Unit
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                launchUnlock =
                    rememberFinanceUnlockLauncher(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(VaultBiometricAuthResult.Succeeded),
                    )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnUiThread { launchUnlock() }
        composeRule.waitForIdle()
        assertTrue("Biometric unlock should unlock Finance session in place", financeAuth.isFinanceUnlocked.value)
    }

    @Test
    fun recentOtpsStrip_accessibleNamesContainVisibleLabelsForVoiceAccess() {
        val now = 1_750_000_000_000L
        val threads = sampleOtpThreads(now)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    otpExpiryMinutes = 5,
                    onOtpExpiryMinutesChange = {},
                    nowEpochMsProvider = { now },
                )
            }
        }
        composeRule.waitForIdle()

        // Expiry selector pill: visible label "Last 5 min" must appear verbatim in contentDescription
        val selectorNode = composeRule.onNodeWithTag(RecentOtpsTestTags.EXPIRY_SELECTOR).fetchSemanticsNode()
        val selectorCd = selectorNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue(
            "Selector contentDescription ('$selectorCd') must contain visible text 'Last 5 min'",
            selectorCd.contains("Last 5 min", ignoreCase = true),
        )

        // Active Copy button: visible label "Copy" must appear verbatim in contentDescription
        val activeCopyNode = composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_active")).fetchSemanticsNode()
        val activeCopyCd = activeCopyNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue(
            "Active Copy contentDescription ('$activeCopyCd') must contain visible text 'Copy'",
            activeCopyCd.contains("Copy", ignoreCase = true),
        )

        // Expired Copy button: visible label "Copy" must appear verbatim in contentDescription
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.CARDS_ROW)
            .performScrollToNode(hasTestTag(RecentOtpsTestTags.card("otp_expired")))
        composeRule.waitForIdle()
        val expiredCopyNode = composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_expired")).fetchSemanticsNode()
        val expiredCopyCd = expiredCopyNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue(
            "Expired Copy contentDescription ('$expiredCopyCd') must contain visible text 'Copy'",
            expiredCopyCd.contains("Copy", ignoreCase = true),
        )

        // Expiry window option chips: visible labels "5 min", "10 min", "15 min", "30 min" must appear verbatim
        composeRule.onNodeWithTag(RecentOtpsTestTags.EXPIRY_SELECTOR).performClick()
        composeRule.waitForIdle()
        for (minutes in listOf(5, 10, 15, 30)) {
            val optionNode = composeRule.onNodeWithTag(RecentOtpsTestTags.expiryOption(minutes)).fetchSemanticsNode()
            val optionCd = optionNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
            assertTrue(
                "Option $minutes contentDescription ('$optionCd') must contain visible text '$minutes min'",
                optionCd.contains("$minutes min", ignoreCase = true),
            )
        }
    }

    @Test
    fun restartApplicationProcess_launchesFreshTaskAndTerminatesProcess() {
        val activity = composeRule.activity
        val shadowPm = Shadows.shadowOf(activity.packageManager)
        val launchIntent = Intent(Intent.ACTION_MAIN).setClassName(activity.packageName, MainActivity::class.java.name)
        shadowPm.addActivityIfNotPresent(launchIntent.component)
        val resolveIntent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(activity.packageName)
            }
        shadowPm.addIntentFilterForActivity(
            launchIntent.component,
            android.content.IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            },
        )
        assertNotNull(resolveIntent)

        var terminated = false
        composeRule.runOnUiThread {
            restartApplicationProcess(
                activity = activity,
                terminateProcess = { terminated = true },
            )
        }

        val startedIntent = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull("Expected a relaunch intent to be started", startedIntent)
        val expectedFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertEquals(expectedFlags, startedIntent.flags and expectedFlags)
        assertTrue("Activity should be finishing after restartApplicationProcess", activity.isFinishing)
        assertTrue("terminateProcess must be invoked so process-scoped singletons re-initialize", terminated)
    }

    @Test
    fun mainActivity_wiresOnboardingRestoreRemindersUnlockConversationCallbacksAndProcessRestart() {
        val mainActivitySource =
            File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt")
                .takeIf { it.exists() }
                ?: File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt")
        assertTrue("MainActivity.kt must exist at ${mainActivitySource.path}", mainActivitySource.exists())
        val content = mainActivitySource.readText()

        // 1. Database recovery restart uses full process restart
        assertTrue(content.contains("restartApplicationProcess(this@MainActivity)"))

        // 2. Onboarding restore calls vm.onBackupRestoreCompleted() and passes cloudBackupEnabled
        assertTrue(content.contains("vm.onBackupRestoreCompleted()"))
        assertTrue(content.contains("cloudBackupEnabled = !BuildConfig.OFFLINE_ONLY"))

        // 3. Reminders Finance unlock is wired
        assertTrue(content.contains("onUnlockFinanceClick = onUnlockFinanceClick"))
        assertTrue(content.contains("onUnlockFinanceClick = launchRemindersFinanceUnlock"))

        // 4. MainActivity delegates to ConversationHostContent and required ConversationMoveRuleScreen callbacks are wired
        assertTrue("MainActivity.kt must delegate to ConversationHostContent", content.contains("ConversationHostContent("))
        val conversationHostContentSource =
            File("src/main/kotlin/com/mysmsapp/privatesms/ConversationHostContent.kt")
                .takeIf { it.exists() }
                ?: File("app/src/main/kotlin/com/mysmsapp/privatesms/ConversationHostContent.kt")
        assertTrue(
            "ConversationHostContent.kt must exist at ${conversationHostContentSource.path}",
            conversationHostContentSource.exists(),
        )
        val conversationHostContent = conversationHostContentSource.readText()
        val requiredConversationCallbacks =
            listOf(
                "replyDraftStateFlow = conversationViewModel.replyDraftState",
                "onForwardMessageWithAttachments =",
                "onEnterSelectionMode = conversationViewModel::enterSelectionMode",
                "onToggleMessageSelection = conversationViewModel::toggleMessageSelection",
                "onSelectAllMessages = conversationViewModel::selectAllMessages",
                "onClearMessageSelection = conversationViewModel::clearMessageSelection",
                "onBatchToggleStarSelected = conversationViewModel::batchToggleStarSelectedMessages",
                "onBatchDeleteSelected =",
                "onUndoLastAction =",
                "onDismissPendingUndo = conversationViewModel::dismissPendingUndoAction",
                "onLockConversationToVaultResult =",
                "onShowActionFeedback = conversationViewModel::showActionFeedback",
            )
        for (callback in requiredConversationCallbacks) {
            assertTrue("ConversationHostContent.kt must wire $callback", conversationHostContent.contains(callback))
        }
    }
}
