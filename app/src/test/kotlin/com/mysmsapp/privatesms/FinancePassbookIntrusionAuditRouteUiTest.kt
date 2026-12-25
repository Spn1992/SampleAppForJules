package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.FinanceIntrusionTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class FinancePassbookIntrusionAuditRouteUiTest {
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

    @Test
    fun financePassbookSection_hidesWhenLockedOrLockDisabled_showsTriggerWhenUnlocked_andPersistsDismiss() {
        val pinStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(pinStore)
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()

        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        composeRule.waitUntil(timeoutMillis = 5_000L) { !viewModel.uiState.value.isFinanceLocked }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(FinanceIntrusionTestTags.ALERT_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertTextContains("Log (2)")
            .assertContentDescriptionContains("2 failed attempts", substring = true)

        assertMinTouchTarget(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
        assertMinTouchTarget(FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON)
        assertMinTouchTarget(FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON)

        // Dismiss alert banner: hides alert while keeping persisted audit log and lock banner trigger.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(0, financeAuth.unacknowledgedFailedAttempts.value)
        assertEquals(2, financeAuth.intrusionAuditEntries.value.size)
        assertEquals(0, pinStore.read().unacknowledgedFailedAttempts)
        assertEquals(2, pinStore.read().intrusionAuditEntries.size)
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
            .assertIsDisplayed()
            .assertTextContains("Log (2)")

        // Open sheet from lock banner trigger and verify entries + close button.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag("${FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX}0")
            .assertIsDisplayed()
            .assertContentDescriptionContains("Finance Passbook", substring = true)
        assertMinTouchTarget(FinanceIntrusionTestTags.HISTORY_SHEET_CLOSE_BUTTON)
        assertMinTouchTarget(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET_CLOSE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()

        viewModel.setFinanceLockEnabled(enabled = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()
    }

    @Test
    fun financePassbookSection_reviewLogActionOpensSheetWithoutErasingEntries() {
        val pinStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(pinStore)
        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag("${FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX}0")
            .assertIsDisplayed()
            .assertContentDescriptionContains("Finance Passbook", substring = true)
        assertEquals(2, financeAuth.intrusionAuditEntries.value.size)
        assertEquals(2, financeAuth.unacknowledgedFailedAttempts.value)
        assertEquals(2, pinStore.read().intrusionAuditEntries.size)
    }

    @Test
    fun financePassbookSection_clearHistoryConfirmDialog_clearsPersistedAuditLogAndDismissesSheet() {
        val pinStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(pinStore)
        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, financeAuth.intrusionAuditEntries.value.size)
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(0, financeAuth.unacknowledgedFailedAttempts.value)
        assertTrue(financeAuth.intrusionAuditEntries.value.isEmpty())
        assertEquals(0, pinStore.read().unacknowledgedFailedAttempts)
        assertTrue(pinStore.read().intrusionAuditEntries.isEmpty())
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h640dp-xxhdpi")
    fun financePassbookSection_twentyEntries_keepsTabBarAboveFoldAcrossTabs_andScrollsSheet() {
        val pinStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(pinStore, attemptCount = PinIntrusionAuditEntry.MAX_AUDIT_ENTRIES)
        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
            .assertIsDisplayed()
            .assertTextContains("Log (20)")

        // Tab bar remains visible above the fold across Overview, Activity, and Budgets & Bills.
        composeRule.onNodeWithTag("passbook_tab_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_tab_activity").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_tab_bar").assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()

        composeRule.onNodeWithTag("passbook_tab_budgets_and_bills").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_tab_bar").assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()

        // Open sheet from Budgets & Bills tab and scroll to oldest (20th) entry and Clear history.
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag("${FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX}0")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("${FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX}19")
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionContains("Finance Passbook", substring = true)
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun financePassbookSection_unlockAndClear_doesNotRevealOrMutateVaultIntrusionRecords() {
        val vaultStore = InMemoryVaultPinStore()
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = vaultStore,
                clockMillis = { 1_700_000_010_000L },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                lockVaultSession()
                assertFalse(unlockVaultWithPin("9999".toCharArray()))
            }

        val financeStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(financeStore)
        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertTrue(financeAuth.intrusionAuditEntries.value.isEmpty())
        assertEquals(1, vaultAuth.unacknowledgedFailedAttempts.value)
        assertEquals(1, vaultAuth.intrusionAuditEntries.value.size)
        assertEquals(1, vaultStore.read().intrusionAuditEntries.size)
    }

    private fun assertMinTouchTarget(tag: String) {
        val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertTrue("Expected $tag width >= 48.dp but was ${bounds.width}", bounds.width >= 48.dp)
        assertTrue("Expected $tag height >= 48.dp but was ${bounds.height}", bounds.height >= 48.dp)
    }

    private fun renderSection(
        financeAuth: FinanceAuthSessionManager,
        viewModel: PassbookViewModel,
    ) {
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
    }

    private fun createFinanceAuthWithFailedAttempts(
        pinStore: InMemoryFinancePinStore,
        attemptCount: Int = 2,
    ): FinanceAuthSessionManager {
        var now = 1_700_000_001_000L
        return FinanceAuthSessionManager(
            pinStore = pinStore,
            clockMillis = { now },
            pbkdf2Iterations = 10_000,
        ).apply {
            configureFinancePin("2468".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            repeat(attemptCount) { index ->
                val wrongPin = (1000 + index).toString().padStart(4, '0')
                assertFalse(unlockWithPin(wrongPin.toCharArray()))
                now += 600_000L
            }
        }
    }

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
                onResult(VaultBiometricAuthResult.Cancelled)
            }
        }
}
