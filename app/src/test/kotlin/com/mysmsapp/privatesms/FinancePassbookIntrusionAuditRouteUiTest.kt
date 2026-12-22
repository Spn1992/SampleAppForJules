package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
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
    fun financePassbookSection_hidesWhenLockedOrLockDisabled_showsWhenUnlocked_andPersistsDismiss() {
        val pinStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(pinStore)
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()

        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        composeRule.waitUntil(timeoutMillis = 5_000L) { !viewModel.uiState.value.isFinanceLocked }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag("${FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX}0")
            .assertContentDescriptionContains("Finance Passbook", substring = true)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(0, financeAuth.unacknowledgedFailedAttempts.value)
        assertEquals(2, financeAuth.intrusionAuditEntries.value.size)
        assertEquals(0, pinStore.read().unacknowledgedFailedAttempts)
        assertEquals(2, pinStore.read().intrusionAuditEntries.size)
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertIsDisplayed()

        viewModel.setFinanceLockEnabled(enabled = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
    }

    @Test
    fun financePassbookSection_clearHistoryConfirmDialog_clearsPersistedAuditLog() {
        val pinStore = InMemoryFinancePinStore()
        val financeAuth = createFinanceAuthWithFailedAttempts(pinStore)
        assertTrue(financeAuth.unlockWithPin("2468".toCharArray()))
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        renderSection(financeAuth, viewModel)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, financeAuth.intrusionAuditEntries.value.size)

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(0, financeAuth.unacknowledgedFailedAttempts.value)
        assertTrue(financeAuth.intrusionAuditEntries.value.isEmpty())
        assertEquals(0, pinStore.read().unacknowledgedFailedAttempts)
        assertTrue(pinStore.read().intrusionAuditEntries.isEmpty())
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CARD).assertDoesNotExist()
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

        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FinanceIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertTrue(financeAuth.intrusionAuditEntries.value.isEmpty())
        assertEquals(1, vaultAuth.unacknowledgedFailedAttempts.value)
        assertEquals(1, vaultAuth.intrusionAuditEntries.value.size)
        assertEquals(1, vaultStore.read().intrusionAuditEntries.size)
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

    private fun createFinanceAuthWithFailedAttempts(pinStore: InMemoryFinancePinStore): FinanceAuthSessionManager {
        var now = 1_700_000_001_000L
        return FinanceAuthSessionManager(
            pinStore = pinStore,
            clockMillis = { now },
            pbkdf2Iterations = 10_000,
        ).apply {
            configureFinancePin("2468".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            assertFalse(unlockWithPin("0000".toCharArray()))
            now += 60_000L
            assertFalse(unlockWithPin("1111".toCharArray()))
            now += 60_000L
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
