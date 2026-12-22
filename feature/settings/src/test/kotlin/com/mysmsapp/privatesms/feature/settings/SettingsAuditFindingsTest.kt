package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsAuditFindingsTest {
    private val testDispatcher = StandardTestDispatcher()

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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `finance-lock-only erase triggers biometric fallback when authSessionManager is null`() =
        runTest(testDispatcher) {
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.setFinanceLockEnabled(enabled = true)
            financeManager.flushPendingPersistence()

            val maintenance = AuditFakeMaintenanceGateway()
            val viewModel = buildAuditSettingsViewModel(maintenance, financeManager)
            val biometric = AuditFakeBiometricAuthenticator(VaultBiometricAuthResult.Succeeded)

            composeRule.setContent {
                MySmsTheme {
                    SettingsRoute(
                        viewModel = viewModel,
                        onBackClick = {},
                        authSessionManager = null,
                        biometricAuthenticator = biometric,
                    )
                }
            }
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED)
            composeRule.scrollToSettingsTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_BUTTON)
                .assertContentDescriptionEquals("Erase app data: Erase all app-managed data?")
                .performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertEquals(1, biometric.authenticateCalls)
            assertTrue("Erase must execute after biometric authentication succeeds", maintenance.fullErasureCalled)
        }

    @Test
    fun `finance-lock-only erase cancels without wiping when biometric fallback is cancelled`() =
        runTest(testDispatcher) {
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.setFinanceLockEnabled(enabled = true)
            financeManager.flushPendingPersistence()

            val maintenance = AuditFakeMaintenanceGateway()
            val viewModel = buildAuditSettingsViewModel(maintenance, financeManager)
            val biometric = AuditFakeBiometricAuthenticator(VaultBiometricAuthResult.Cancelled)

            composeRule.setContent {
                MySmsTheme {
                    SettingsRoute(
                        viewModel = viewModel,
                        onBackClick = {},
                        authSessionManager = null,
                        biometricAuthenticator = biometric,
                    )
                }
            }
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED)
            composeRule.scrollToSettingsTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_BUTTON).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertEquals(1, biometric.authenticateCalls)
            assertFalse("Cancelled biometric auth must never wipe app data", maintenance.fullErasureCalled)
        }

    @Test
    fun `data management card renders storage rows cleanly at 200 percent font scale`() {
        composeRule.setContent {
            val scaledDensity = Density(density = LocalDensity.current.density, fontScale = 2.0f)
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsDataManagementCard(
                            storageBreakdown =
                                LocalStorageBreakdown(
                                    databaseBytes = 2_621_440L,
                                    vaultAttachmentsBytes = 1_536L,
                                    cacheBytes = 512L,
                                ),
                            maintenanceResult = DbMaintenanceResult(),
                            onRefreshStorage = {},
                            onRunIntegrityCheck = {},
                            onRunVacuum = {},
                            onClearCaches = {},
                            onSelectiveClear = {},
                            onEraseAllAppData = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.DATA_MANAGEMENT_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted database").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Total app-managed storage").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `formatStorageSize respects explicit non-US locale decimal formatting`() {
        assertEquals("1,5 KB", formatStorageSize(1_536L, Locale.FRANCE))
        assertEquals("1.5 KB", formatStorageSize(1_536L, Locale.US))
    }

    private fun buildAuditSettingsViewModel(
        maintenance: SettingsDataMaintenanceGateway,
        financeManager: FinanceAuthSessionManager,
    ): SettingsViewModel {
        val roleController = AuditFakeSmsRoleController()
        val onboardingStore = AuditFakeOnboardingStore()
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = testDispatcher,
            )
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = AuditFakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            dataMaintenanceGateway = maintenance,
            financeAuthSessionManager = financeManager,
        )
    }
}

private class AuditFakeInstallSourceDetector : InstallSourceDetector {
    override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

    override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
}

private class AuditFakeSmsRoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

private class AuditFakeOnboardingStore : OnboardingStateStore {
    private val state = MutableStateFlow(OnboardingCompletionState.Completed)
    override val completionState: StateFlow<OnboardingCompletionState> = state

    override fun completionStateSync(): OnboardingCompletionState = state.value

    override suspend fun markOnboardingCompleted() = Unit

    override suspend fun resetOnboarding() = Unit
}

private class AuditFakeBiometricAuthenticator(
    private val nextResult: VaultBiometricAuthResult,
) : VaultBiometricAuthenticator {
    var authenticateCalls: Int = 0
        private set

    override fun checkAvailability(
        context: Context,
        allowDeviceCredentialFallback: Boolean,
    ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

    override fun authenticate(
        activity: Activity,
        request: VaultBiometricPromptRequest,
        onResult: (VaultBiometricAuthResult) -> Unit,
    ) {
        authenticateCalls += 1
        onResult(nextResult)
    }
}

private class AuditFakeMaintenanceGateway : SettingsDataMaintenanceGateway {
    var fullErasureCalled: Boolean = false
        private set

    override suspend fun computeStorageBreakdown(): LocalStorageBreakdown = LocalStorageBreakdown(databaseBytes = 1024L)

    override suspend fun runIntegrityCheck(): DbMaintenanceResult = DbMaintenanceResult(status = DbMaintenanceStatus.PASS, message = "OK")

    override suspend fun runVacuum(): DbMaintenanceResult = DbMaintenanceResult(status = DbMaintenanceStatus.PASS, message = "Compacted")

    override suspend fun clearCaches(): String = "Cleared"

    override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String = "Cleared"

    override suspend fun eraseAllAppManagedData(): String {
        fullErasureCalled = true
        return "Erased"
    }
}
