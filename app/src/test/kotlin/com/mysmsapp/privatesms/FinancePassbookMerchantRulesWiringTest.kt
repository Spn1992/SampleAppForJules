package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookBudgetStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookCategoryOverrideStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.PassbookActivityFilterTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookTab
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1180dp-xxhdpi")
class FinancePassbookMerchantRulesWiringTest {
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

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun fakeBiometricAuthenticator(): VaultBiometricAuthenticator =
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
                onResult(VaultBiometricAuthResult.Succeeded)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_routesMultiActionRuleSaveRetroactiveApplyAndDeleteThroughViewModel() {
        val now = istEpoch(2026, 12, 20)
        val customStore = InMemoryPassbookCustomCategoryStore()
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = FinanceAuthSessionManager(),
                localMetadataStore = localStore,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = customStore,
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-2026-12-uber",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs.350.00 spent on HDFC Bank A/c XX4321 at UBER TRIP via UPI. Avl Bal Rs.50000.00",
                        timestampEpochMillis = istEpoch(2026, 12, 12),
                    ),
                ),
                referenceTimeMillis = now,
            )
        }
        val txnId =
            viewModel.uiState.value.summary.allTransactions
                .first()
                .id
        localStore.setExcludeFromSpendOverride(txnId, false)
        viewModel.selectTab(PassbookTab.ACTIVITY)

        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        composeRule.setContent {
            MySmsTheme {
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

        // 1. Open Merchant Rules sheet from FinancePassbookSection overflow menu
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_open_merchant_rules_button").performClick()
        composeRule.waitForIdle()

        // 2. Create a Keep-current multi-action exact rule via the sheet
        composeRule.onNodeWithTag("merchant_rules_add_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("merchant_rules_mode_exact_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("merchant_rules_pattern_input").performScrollTo().performTextInput("UBER TRIP")
        composeRule.onNodeWithTag("merchant_rules_keep_current_category_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("merchant_rules_rename_input").performScrollTo().performTextInput("Uber")
        composeRule.onNodeWithTag("merchant_rules_tags_input").performScrollTo().performTextInput("commute")
        composeRule.onNodeWithTag("merchant_rules_exclude_from_spend_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("merchant_rules_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val savedEntry =
            customStore.exactMerchantRuleActions.value.entries
                .singleOrNull()
        assertNotNull(savedEntry)
        val savedKey = savedEntry!!.key
        val savedActions = savedEntry.value
        assertNull(savedActions.categoryKey)
        assertEquals("Uber", savedActions.renameMerchantTo)
        assertEquals(listOf("commute"), savedActions.tagsToAdd)
        assertEquals(true, savedActions.excludeFromSpend)

        // 3. Apply retroactively through FinancePassbookSection -> PassbookViewModel
        composeRule
            .onNodeWithTag("merchant_rule_apply_exact_$savedKey")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("merchant_rules_apply_confirm_button").performClick()
        composeRule.waitForIdle()
        assertNull(localStore.annotations.value[txnId]?.excludeFromSpendOverride)

        // 4. Delete the rule through FinancePassbookSection -> PassbookViewModel
        composeRule.onNodeWithTag("merchant_rule_delete_exact_$savedKey").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("merchant_rules_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        assertNull(customStore.exactMerchantRuleActions.value[savedKey])
        assertNull(viewModel.uiState.value.exactMerchantRuleActions[savedKey])
    }
}
