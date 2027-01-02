package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.YearMonth
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class PassbookCopyContrastAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exportCsvToStream_doesNotExposeRawExceptionMessages() {
        val authManager =
            com.mysmsapp.privatesms.core.security
                .FinanceAuthSessionManager()
        authManager.setFinanceLockEnabled(false)
        authManager.unlockWithBiometricSuccess()
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = authManager,
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            )
        kotlinx.coroutines.runBlocking {
            viewModel.ingestMessages(
                listOf(
                    com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                        smsId = "sms-csv-err",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs. 250.00 debited from A/c XX4321 to LOCAL STORE on 10-03-2026. UPI Ref 412345678904.",
                        timestampEpochMillis = 1_773_100_800_000L,
                    ),
                ),
            )
        }
        org.robolectric.shadows.ShadowLooper
            .idleMainLooper()
        viewModel.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) {
            throw IOException("SQLITE_CANTOPEN: /data/user/0/internal.db")
        }
        org.robolectric.shadows.ShadowLooper
            .idleMainLooper()

        val state = viewModel.uiState.value
        assertEquals(PassbookCsvExportFeedback.Failed, state.csvExportFeedback)
        assertEquals("CSV export failed", state.csvExportFeedbackMessage)
        assertFalse(state.csvExportFeedbackMessage.orEmpty().contains("SQLITE"))
    }

    @Test
    fun passbookErrorBanner_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        var retryClicks = 0
        val errorState =
            PassbookUiState
                .empty(
                    loadErrorMessage = "Could not load passbook transactions. Tap Retry to try again.",
                ).copy(loadErrorMessageRes = R.string.passbook_error_load)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        PassbookScreen(
                            state = errorState,
                            onToggleHideBalances = {},
                            onHeaderLockClick = {},
                            onUnlockWithBiometrics = {},
                            onUnlockWithPin = {},
                            onSelectTransaction = {},
                            onApplyOverride = { _, _, _ -> },
                            onOpenSourceSms = {},
                            onRetryLoad = { retryClicks++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("passbook_error_state").assertIsDisplayed()
        composeRule
            .onNodeWithText("Could not load passbook transactions. Tap Retry to try again.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("passbook_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun passbookCardBordersDividersAndBudgetTracks_meetWcag3To1AcrossAllThemes() {
        val pairs = linkedMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    pairs[preference] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, pair) in pairs) {
            val (resolvedScheme, resolvedExtended) = pair
            val borderRatio = contrastRatio(resolvedExtended.controlBorder, resolvedScheme.surfaceContainerLowest)
            val trackRatio = contrastRatio(resolvedScheme.outline, resolvedScheme.surfaceContainerLowest)
            assertTrue(
                "Expected controlBorder vs surfaceContainerLowest >= 3.0:1 in $preference, got $borderRatio",
                borderRatio >= 3.0,
            )
            assertTrue(
                "Expected outline budget track vs surfaceContainerLowest >= 3.0:1 in $preference, got $trackRatio",
                trackRatio >= 3.0,
            )
        }
    }

    @Test
    fun categoryAnalyticsPaletteAndSelectedRows_meetWcag4Point5To1AcrossAllThemes() {
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()
        val resolvedPalette = linkedMapOf<ThemePreference, List<Pair<String, Color>>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme
                    resolvedPalette[preference] =
                        PassbookCategoryVisualPalette.colorOptions.map { option ->
                            option.token to PassbookCategoryVisualPalette.resolveColors(option.token).accent
                        }
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, scheme) in schemes) {
            val selectedRatio = contrastRatio(scheme.onSecondaryContainer, scheme.secondaryContainer)
            assertTrue(
                "Expected onSecondaryContainer on secondaryContainer >= 4.5:1 in $preference, got $selectedRatio",
                selectedRatio >= 4.5,
            )
            for ((token, accent) in resolvedPalette.getValue(preference)) {
                val lowestRatio = contrastRatio(accent, scheme.surfaceContainerLowest)
                val surfaceRatio = contrastRatio(accent, scheme.surface)
                assertTrue(
                    "Expected $token accent on surfaceContainerLowest >= 4.5:1 in $preference, got $lowestRatio",
                    lowestRatio >= 4.5,
                )
                assertTrue(
                    "Expected $token accent on surface >= 4.5:1 in $preference, got $surfaceRatio",
                    surfaceRatio >= 4.5,
                )
            }
        }

        val lightScheme = schemes.getValue(ThemePreference.LIGHT)
        val amberLightAccent = PassbookCategoryVisualPalette.colorOptions.first { it.token == "amber" }.lightAccent
        val lightSurfaceTiers =
            listOf(
                "surfaceContainerLowest" to lightScheme.surfaceContainerLowest,
                "surface" to lightScheme.surface,
                "surfaceContainerLow" to lightScheme.surfaceContainerLow,
                "surfaceContainer" to lightScheme.surfaceContainer,
                "surfaceContainerHigh" to lightScheme.surfaceContainerHigh,
                "surfaceContainerHighest" to lightScheme.surfaceContainerHighest,
            )
        for ((tierName, surfaceColor) in lightSurfaceTiers) {
            val ratio = contrastRatio(amberLightAccent, surfaceColor)
            assertTrue(
                "Expected amber lightAccent on Light $tierName >= 4.5:1, got $ratio",
                ratio >= 4.5,
            )
        }
    }

    @Test
    fun manualCashDateSelectorField_reflowsWithoutClippingOrOverlapAt200PercentFontScaleOn320dpWidth() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val dec15Millis = ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli()
            var pickerOpens = 0

            composeRule.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                    MySmsTheme {
                        Box(
                            modifier =
                                Modifier
                                    .width(320.dp)
                                    .testTag("manual_cash_date_container"),
                        ) {
                            ManualCashDateSelectorField(
                                selectedEpochMillis = dec15Millis,
                                onOpenDatePicker = { pickerOpens++ },
                            )
                        }
                    }
                }
            }

            val containerBounds = composeRule.onNodeWithTag("manual_cash_date_container").getBoundsInRoot()
            val buttonNode = composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_BUTTON)
            buttonNode.assertIsDisplayed()
            val buttonBounds = buttonNode.getBoundsInRoot()
            assertTrue(
                "Expected date selector button height >= 48.dp, got ${buttonBounds.height}",
                buttonBounds.height >= 48.dp,
            )

            val dateNode = composeRule.onNodeWithText("15 Dec 2026", useUnmergedTree = true)
            val pickNode = composeRule.onNodeWithText("Pick date", useUnmergedTree = true)
            dateNode.assertIsDisplayed()
            pickNode.assertIsDisplayed()

            val dateBounds = dateNode.getBoundsInRoot()
            val pickBounds = pickNode.getBoundsInRoot()
            assertFalse(
                "Expected formatted date ($dateBounds) and Pick date ($pickBounds) not to overlap",
                dateBounds.overlaps(pickBounds),
            )
            assertTrue(
                "Expected formatted date right (${dateBounds.right}) to fit within container (${containerBounds.right})",
                dateBounds.right <= containerBounds.right + 1.dp,
            )
            assertTrue(
                "Expected Pick date right (${pickBounds.right}) to fit within container (${containerBounds.right})",
                pickBounds.right <= containerBounds.right + 1.dp,
            )

            buttonNode.performClick()
            assertEquals(1, pickerOpens)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun manageAccountsSheet_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        val account =
            FinancialAccountRef(
                accountId = "hdfc_1234",
                institution = "HDFC Bank",
                displayName = "HDFC Bank Savings Account ··1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 42_500_00L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli(),
                lastSmsId = "sms_1",
            )
        val manualAccount =
            PassbookManualAccount(
                accountId = "manual_fd_1",
                name = "Long Term Fixed Deposit Account",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                currentBalancePaise = 50_000_000L,
                currencyCode = "INR",
                note = null,
                isHidden = false,
                createdAtEpochMillis = 1_700_000_000_000L,
                updatedAtEpochMillis = 1_700_000_000_000L,
            )
        var hideToggleCount = 0
        var manualHideToggleCount = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .testTag("manage_accounts_container"),
                    ) {
                        PassbookManageAccountsSheet(
                            visibleAccounts = listOf(account),
                            hiddenAccounts = emptyList(),
                            accountNicknames = emptyMap(),
                            onSetAccountNickname = { _, _ -> },
                            onSetAccountHidden = { _, _ -> hideToggleCount++ },
                            onRestoreAllHiddenAccounts = {},
                            onDismiss = {},
                            manualAccounts = listOf(manualAccount),
                            onSetManualAccountHidden = { _, _ -> manualHideToggleCount++ },
                        )
                    }
                }
            }
        }

        // Inline action buttons are no longer rendered directly in the row
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountRenameButton(account.accountId)).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountToggle(account.accountId)).assertDoesNotExist()

        val labelNode = composeRule.onNodeWithText(account.displayName, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val optionsNode =
            composeRule
                .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId))
                .performScrollTo()
                .assertIsDisplayed()
        val labelBounds = labelNode.getBoundsInRoot()
        val optionsBounds = optionsNode.getBoundsInRoot()
        assertTrue("Expected overflow button >= 48dp, got $optionsBounds", optionsBounds.width >= 48.dp && optionsBounds.height >= 48.dp)
        assertFalse(
            "Expected account label ($labelBounds) and overflow button ($optionsBounds) not to overlap",
            labelBounds.overlaps(optionsBounds),
        )

        optionsNode.performClick()
        composeRule.waitForIdle()
        val renameNode = composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountRenameButton(account.accountId)).assertIsDisplayed()
        val toggleNode = composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountToggle(account.accountId)).assertIsDisplayed()
        val renameBounds = renameNode.getBoundsInRoot()
        val toggleBounds = toggleNode.getBoundsInRoot()
        assertFalse(
            "Expected Rename ($renameBounds) and Hide ($toggleBounds) menu items not to overlap",
            renameBounds.overlaps(toggleBounds),
        )
        toggleNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, hideToggleCount)

        // Verify manual account row overflow trigger does not overlap name and triggers action
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.editButton(manualAccount.accountId)).assertDoesNotExist()
        val manualNameNode = composeRule.onNodeWithText(manualAccount.name, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val manualOptionsNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.optionsButton(manualAccount.accountId))
                .performScrollTo()
                .assertIsDisplayed()
        val manualNameBounds = manualNameNode.getBoundsInRoot()
        val manualOptionsBounds = manualOptionsNode.getBoundsInRoot()
        assertTrue(
            "Expected manual overflow button >= 48dp, got $manualOptionsBounds",
            manualOptionsBounds.width >= 48.dp && manualOptionsBounds.height >= 48.dp,
        )
        assertFalse(
            "Expected manual account name ($manualNameBounds) and overflow button ($manualOptionsBounds) not to overlap",
            manualNameBounds.overlaps(manualOptionsBounds),
        )
        manualOptionsNode.performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(
                PassbookManualAccountsTestTags.hideToggleButton(manualAccount.accountId),
            ).assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, manualHideToggleCount)
    }

    @Test
    fun analyticsCards_reflowCleanlyAndLocalizeUnknownMerchantAt200PercentFontScaleOn320dpWidth() {
        val topMerchants = sampleTopMerchantsForReflow()
        val trend = sampleSpendTrendForReflow()
        val recurring = sampleRecurringBillsForReflow()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .verticalScroll(rememberScrollState())
                                .testTag("analytics_reflow_container"),
                    ) {
                        PassbookTopMerchantsCard(items = topMerchants, hideBalances = false)
                        PassbookSpendTrendsCard(trend = trend, hideBalances = false)
                        PassbookRecurringBillsCard(summary = recurring, hideBalances = false)
                    }
                }
            }
        }

        val containerBounds = composeRule.onNodeWithTag("analytics_reflow_container").getBoundsInRoot()
        val unknownMerchantRow = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0))
        unknownMerchantRow
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionContains("Unknown", substring = true)
        assertTrue(unknownMerchantRow.getBoundsInRoot().right <= containerBounds.right + 1.dp)

        val longMerchantRow = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(1))
        longMerchantRow.performScrollTo().assertIsDisplayed()
        assertTrue(longMerchantRow.getBoundsInRoot().right <= containerBounds.right + 1.dp)

        val trendRow = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.trendMonthRow("2026-12"))
        trendRow.performScrollTo().assertIsDisplayed()
        assertTrue(trendRow.getBoundsInRoot().right <= containerBounds.right + 1.dp)

        val billRow = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.recurringBillRow(0))
        billRow
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionContains("Unknown", substring = true)
        assertTrue(billRow.getBoundsInRoot().right <= containerBounds.right + 1.dp)
    }

    private fun sampleTopMerchantsForReflow(): List<PassbookTopMerchantSpendItem> =
        listOf(
            PassbookTopMerchantSpendItem(
                merchantKey = "unknown",
                merchantDisplayName = "",
                amountPaise = 12_500_00L,
                shareFraction = 0.6f,
                sharePercent = 60,
                transactionCount = 3,
            ),
            PassbookTopMerchantSpendItem(
                merchantKey = "supermarket",
                merchantDisplayName = "Neighborhood Organic Supermarket & Bakery",
                amountPaise = 8_300_00L,
                shareFraction = 0.4f,
                sharePercent = 40,
                transactionCount = 2,
            ),
        )

    private fun sampleSpendTrendForReflow(): PassbookSpendTrendComparison =
        PassbookSpendTrendComparison(
            points =
                listOf(
                    PassbookMonthlySpendTrendPoint(
                        yearMonth = YearMonth.of(2026, 11),
                        monthLabel = "Nov 2026",
                        spendPaise = 18_000_00L,
                        transactionCount = 4,
                        isSelectedMonth = false,
                    ),
                    PassbookMonthlySpendTrendPoint(
                        yearMonth = YearMonth.of(2026, 12),
                        monthLabel = "Dec 2026",
                        spendPaise = 20_800_00L,
                        transactionCount = 5,
                        isSelectedMonth = true,
                    ),
                ),
            previousMonthLabel = "Nov 2026",
            deltaPaise = 2_800_00L,
            deltaPercent = 16,
        )

    private fun sampleRecurringBillsForReflow(): PassbookRecurringBillsSummary {
        val dec15Millis = ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli()
        return PassbookRecurringBillsSummary(
            items =
                listOf(
                    PassbookRecurringBillItem(
                        merchantKey = "unknown_bill",
                        merchantDisplayName = "",
                        amountPaise = 999_00L,
                        category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
                        status = PassbookRecurringBillStatus.UPCOMING,
                        dateEpochMillis = dec15Millis,
                        accountLast4 = "4321",
                    ),
                ),
            totalMonthlyPaise = 999_00L,
            upcomingCount = 1,
            paidCount = 0,
        )
    }

    @Test
    fun settledActivitySubtitle_localizesUpiRefWhenAccountLast4IsUnknown() {
        val txn =
            FinancialTransaction(
                id = "txn_unknown_last4",
                sourceSmsId = "sms_101",
                accountId = "hdfc_unknown",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = IndianFinancialSmsExtractor.UNKNOWN_LAST4,
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = "412345678901",
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 450_00L,
                occurredAtEpochMillis = 1_765_794_600_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        var resolvedSubtitle = ""

        composeRule.setContent {
            MySmsTheme {
                resolvedSubtitle = formatActivityTransactionSubtitleDisplay(txn = txn, hideBalances = false).visualText
            }
        }
        composeRule.waitForIdle()

        assertEquals("HDFC · UPI Ref 412345678901", resolvedSubtitle)
    }

    @Test
    fun financeLockActiveBanner_reflowsWithoutClippingAt200PercentFontScaleOn320dpWidth() {
        var openLogClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .testTag("lock_banner_reflow_container"),
                    ) {
                        FinanceLockActiveBanner(
                            intrusionAuditCount = 999,
                            onOpenIntrusionLog = { openLogClicks++ },
                        )
                    }
                }
            }
        }

        val containerBounds = composeRule.onNodeWithTag("lock_banner_reflow_container").getBoundsInRoot()
        val statusTextNode =
            composeRule.onNodeWithText(
                "Finance lock active · Biometrics or PIN on exit",
                useUnmergedTree = true,
            )
        val logTriggerNode = composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
        val logChipTextNode = composeRule.onNodeWithText("Log (999)", useUnmergedTree = true)

        statusTextNode.assertIsDisplayed()
        logTriggerNode.assertIsDisplayed()
        logChipTextNode.assertIsDisplayed()

        val statusBounds = statusTextNode.getBoundsInRoot()
        val triggerBounds = logTriggerNode.getBoundsInRoot()
        assertFalse(
            "Expected banner text ($statusBounds) and log trigger ($triggerBounds) not to overlap",
            statusBounds.overlaps(triggerBounds),
        )
        assertTrue(
            "Expected banner text right (${statusBounds.right}) to fit within container (${containerBounds.right})",
            statusBounds.right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Expected log trigger right (${triggerBounds.right}) to fit within container (${containerBounds.right})",
            triggerBounds.right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Expected log trigger touch target >= 48dp, got ${triggerBounds.width}x${triggerBounds.height}",
            triggerBounds.width >= 48.dp && triggerBounds.height >= 48.dp,
        )

        logTriggerNode.performClick()
        assertEquals(1, openLogClicks)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi", fontScale = 2.0f)
    fun passbookBulkTagSheet_reflowsFooterButtonsWithoutOverlapAt200PercentFontScaleOn320dpWidth() {
        var appliedTags: List<String> = emptyList()
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookBulkTagSheet(
                    selectedCount = 3,
                    availableTags = listOf("goa-trip", "reimbursable"),
                    onApplyTags = { appliedTags = it },
                    onDismiss = { dismissClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.quickTagChipTag("goa-trip")).performScrollTo().performClick()
        val applyNode = composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.TAG_APPLY_BUTTON)
        val cancelNode = composeRule.onNodeWithText("Cancel")

        applyNode.performScrollTo().assertIsDisplayed()
        cancelNode.performScrollTo().assertIsDisplayed()

        val applyBounds = applyNode.getBoundsInRoot()
        val cancelBounds = cancelNode.getBoundsInRoot()
        assertTrue("Expected Apply button height >= 48.dp, got ${applyBounds.height}", applyBounds.height >= 48.dp)
        assertTrue("Expected Cancel button height >= 48.dp, got ${cancelBounds.height}", cancelBounds.height >= 48.dp)
        assertFalse(
            "Expected Apply ($applyBounds) and Cancel ($cancelBounds) buttons not to overlap",
            applyBounds.overlaps(cancelBounds),
        )
        assertTrue(
            "Expected stacked Apply (${applyBounds.bottom}) above Cancel (${cancelBounds.top}) at 200% font scale",
            applyBounds.bottom <= cancelBounds.top + 1.dp,
        )

        applyNode.performClick()
        assertEquals(listOf("goa-trip"), appliedTags)
        cancelNode.performClick()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun transactionDetailStickyFooter_reflowsStackedWith48dpTargetsAt200PercentFontScaleOn320dpWidth() {
        var saveClicks = 0
        var duplicateClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .testTag("detail_footer_reflow_container"),
                    ) {
                        TransactionDetailStickyFooter(
                            enabled = true,
                            onSave = { saveClicks++ },
                            onDuplicate = { duplicateClicks++ },
                        )
                    }
                }
            }
        }

        val containerBounds = composeRule.onNodeWithTag("detail_footer_reflow_container").getBoundsInRoot()
        val saveNode = composeRule.onNodeWithTag("save_override_button")
        val duplicateNode = composeRule.onNodeWithTag("detail_duplicate_transaction_button")
        saveNode.assertIsDisplayed()
        duplicateNode.assertIsDisplayed()

        val saveBounds = saveNode.getBoundsInRoot()
        val duplicateBounds = duplicateNode.getBoundsInRoot()
        assertTrue("Expected Save button height >= 48.dp, got ${saveBounds.height}", saveBounds.height >= 48.dp)
        assertTrue("Expected Duplicate button height >= 48.dp, got ${duplicateBounds.height}", duplicateBounds.height >= 48.dp)
        assertFalse(
            "Expected Save ($saveBounds) and Duplicate ($duplicateBounds) buttons not to overlap",
            saveBounds.overlaps(duplicateBounds),
        )
        assertTrue(
            "Expected Save (${saveBounds.bottom}) stacked above Duplicate (${duplicateBounds.top})",
            saveBounds.bottom <= duplicateBounds.top + 1.dp,
        )
        assertTrue(
            "Expected Save right (${saveBounds.right}) within container (${containerBounds.right})",
            saveBounds.right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Expected Duplicate right (${duplicateBounds.right}) within container (${containerBounds.right})",
            duplicateBounds.right <= containerBounds.right + 1.dp,
        )

        saveNode.performClick()
        duplicateNode.performClick()
        assertEquals(1, saveClicks)
        assertEquals(1, duplicateClicks)
    }

    @Test
    fun transactionDetailStickyFooter_staysInlineWith48dpTargetsAtStandardFontScaleOn390dpWidth() {
        var saveClicks = 0
        var duplicateClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(390.dp)
                                .testTag("detail_footer_inline_container"),
                    ) {
                        TransactionDetailStickyFooter(
                            enabled = true,
                            onSave = { saveClicks++ },
                            onDuplicate = { duplicateClicks++ },
                        )
                    }
                }
            }
        }

        val containerBounds = composeRule.onNodeWithTag("detail_footer_inline_container").getBoundsInRoot()
        val saveNode = composeRule.onNodeWithTag("save_override_button")
        val duplicateNode = composeRule.onNodeWithTag("detail_duplicate_transaction_button")
        saveNode.assertIsDisplayed()
        duplicateNode.assertIsDisplayed()

        val saveBounds = saveNode.getBoundsInRoot()
        val duplicateBounds = duplicateNode.getBoundsInRoot()
        assertTrue("Expected Save button height >= 48.dp, got ${saveBounds.height}", saveBounds.height >= 48.dp)
        assertTrue("Expected Duplicate button height >= 48.dp, got ${duplicateBounds.height}", duplicateBounds.height >= 48.dp)
        assertFalse(
            "Expected Save ($saveBounds) and Duplicate ($duplicateBounds) buttons not to overlap",
            saveBounds.overlaps(duplicateBounds),
        )
        assertTrue(
            "Expected Save (${saveBounds.right}) beside Duplicate (${duplicateBounds.left})",
            saveBounds.right <= duplicateBounds.left + 1.dp,
        )
        assertTrue(
            "Expected Save (${saveBounds.top}) and Duplicate (${duplicateBounds.top}) aligned on the same row",
            abs((saveBounds.top - duplicateBounds.top).value) <= 2f,
        )
        assertTrue(
            "Expected Duplicate right (${duplicateBounds.right}) within container (${containerBounds.right})",
            duplicateBounds.right <= containerBounds.right + 1.dp,
        )

        saveNode.performClick()
        duplicateNode.performClick()
        assertEquals(1, saveClicks)
        assertEquals(1, duplicateClicks)
    }

    @Test
    @Suppress("LongMethod")
    fun categoryRollupAndBreakdownRowsWithMomBadges_reflowWithoutOverlapOrClippingAt200PercentFontScaleOn320dpWidth() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val categories =
            listOf(
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    amountPaise = 48_500_00L,
                    shareFraction = 0.65f,
                    sharePercent = 65,
                    transactionCount = 12,
                    priorPeriodAmountPaise = 32_000_00L,
                    momDeltaPaise = 16_500_00L,
                    momDeltaPercent = 52,
                ),
            )
        val merchants =
            listOf(
                PassbookTopMerchantSpendItem(
                    merchantKey = "supermarket",
                    merchantDisplayName = "Neighborhood Organic Supermarket & Bakery",
                    amountPaise = 28_900_00L,
                    shareFraction = 0.55f,
                    sharePercent = 55,
                    transactionCount = 7,
                    priorPeriodAmountPaise = 19_000_00L,
                    momDeltaPaise = 9_900_00L,
                    momDeltaPercent = 52,
                ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .verticalScroll(rememberScrollState())
                                .testTag("analytics_badges_reflow_container"),
                    ) {
                        PassbookCategorySpendBreakdownCard(
                            items = categories,
                            hideBalances = false,
                            onSelectCategory = {},
                        )
                        PassbookTopMerchantsCard(
                            items = merchants,
                            hideBalances = false,
                            onSetMerchantBudget = {},
                        )
                    }
                }
            }
        }

        val containerBounds = composeRule.onNodeWithTag("analytics_badges_reflow_container").getBoundsInRoot()
        val groupId = PassbookExpenseCategory.FOOD_AND_DINING.defaultGroupId
        val groupRowNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(groupId))
        val groupBadgeNode =
            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupMomBadge(groupId), useUnmergedTree = true)
        groupRowNode.performScrollTo().assertIsDisplayed()
        groupBadgeNode.assertIsDisplayed()
        assertTrue(
            "Expected group row right within container",
            groupRowNode.getBoundsInRoot().right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Expected group MoM badge right within container",
            groupBadgeNode.getBoundsInRoot().right <= containerBounds.right + 1.dp,
        )

        groupRowNode.performClick()
        composeRule.waitForIdle()

        val categoryRowNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.categoryRowByKey(foodKey))
        val categoryBadgeNode =
            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.categoryMomBadge(foodKey), useUnmergedTree = true)
        categoryRowNode.performScrollTo().assertIsDisplayed()
        categoryBadgeNode.assertIsDisplayed()
        assertTrue(
            "Expected category row right within container",
            categoryRowNode.getBoundsInRoot().right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Expected category MoM badge right within container",
            categoryBadgeNode.getBoundsInRoot().right <= containerBounds.right + 1.dp,
        )

        val merchantRowNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0))
        val merchantBadgeNode =
            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantMomBadge(0), useUnmergedTree = true)
        val merchantBudgetButtonNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantBudgetAction(0))
        merchantRowNode.performScrollTo().assertIsDisplayed()
        merchantBadgeNode.assertIsDisplayed()
        merchantBudgetButtonNode.assertIsDisplayed()

        val merchantBadgeBounds = merchantBadgeNode.getBoundsInRoot()
        val merchantBudgetBounds = merchantBudgetButtonNode.getBoundsInRoot()
        assertTrue(
            "Expected merchant MoM badge right within container",
            merchantBadgeBounds.right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Expected merchant budget button height >= 48.dp, got ${merchantBudgetBounds.height}",
            merchantBudgetBounds.height >= 48.dp,
        )
        assertFalse(
            "Expected merchant MoM badge ($merchantBadgeBounds) not to overlap budget button ($merchantBudgetBounds)",
            merchantBadgeBounds.overlaps(merchantBudgetBounds),
        )
    }

    @Test
    fun overviewEmptyAnalyticsCard_reflowsAt100And200PercentFontScaleWithoutClipping() {
        assertOverviewEmptyCardReflowAtFontScale(fontScale = 1.0f)
    }

    @Test
    fun overviewEmptyAnalyticsCard_at200PercentFontScale_keepsTouchTargetsAndZeroOverflow() {
        assertOverviewEmptyCardReflowAtFontScale(fontScale = 2.0f)
    }

    private fun assertOverviewEmptyCardReflowAtFontScale(fontScale: Float) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Column(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .verticalScroll(rememberScrollState())
                                .testTag("overview_empty_reflow_container"),
                    ) {
                        PassbookOverviewEmptyAnalyticsCard(
                            actions =
                                PassbookOverviewEmptyActions(
                                    onAddCashClick = {},
                                    onImportCsvClick = {},
                                    onPreviousPeriodClick = {},
                                    canNavigatePreviousPeriod = true,
                                ),
                            isFinanceLocked = false,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val containerBounds = composeRule.onNodeWithTag("overview_empty_reflow_container").getBoundsInRoot()
        val actionTags =
            listOf(
                PassbookAnalyticsTestTags.OVERVIEW_EMPTY_ADD_CASH_BUTTON,
                PassbookAnalyticsTestTags.OVERVIEW_EMPTY_IMPORT_CSV_BUTTON,
                PassbookAnalyticsTestTags.OVERVIEW_EMPTY_PREVIOUS_PERIOD_BUTTON,
            )
        val bounds =
            actionTags.map { tag ->
                val node = composeRule.onNodeWithTag(tag)
                node.performScrollTo().assertIsDisplayed()
                val rect = node.getBoundsInRoot()
                assertTrue("Expected $tag height >= 48.dp, got ${rect.height}", rect.height >= 48.dp)
                assertTrue(
                    "Expected $tag right (${rect.right}) within container (${containerBounds.right}) at ${fontScale}x",
                    rect.right <= containerBounds.right + 1.dp,
                )
                tag to rect
            }
        for (i in bounds.indices) {
            for (j in i + 1 until bounds.size) {
                val (tagA, rectA) = bounds[i]
                val (tagB, rectB) = bounds[j]
                assertFalse(
                    "Expected $tagA ($rectA) not to overlap $tagB ($rectB) at ${fontScale}x",
                    rectA.overlaps(rectB),
                )
            }
        }
    }

    private fun DpRect.overlaps(other: DpRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
