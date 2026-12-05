package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class TelephonyGuardAndInstallSourceTest {

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `AndroidInstallSourceDetector detects PACKAGE_SOURCE_DOWNLOADED_FILE on API 34`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        shadowPm.setInstallSourceInfo(
            context.packageName,
            "com.android.chrome",
            null,
            null,
            "com.android.packageinstaller",
            null,
            PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE,
        )

        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(34, classification.sdkInt)
        assertEquals(PackageSourceKind.DOWNLOADED_FILE, classification.sourceKind)
        assertTrue(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `AndroidInstallSourceDetector detects PACKAGE_SOURCE_LOCAL_FILE on API 35`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        shadowPm.setInstallSourceInfo(
            context.packageName,
            "com.google.android.documentsui",
            null,
            null,
            "com.google.android.packageinstaller",
            null,
            PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE,
        )

        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(35, classification.sdkInt)
        assertEquals(PackageSourceKind.LOCAL_FILE, classification.sourceKind)
        assertTrue(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `AndroidInstallSourceDetector handles API 33 default unspecified install source`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(33, classification.sdkInt)
        assertEquals(PackageSourceKind.UNSPECIFIED, classification.sourceKind)
        assertFalse(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `AndroidInstallSourceDetector classifies API 28 as legacy non-guarded`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(28, classification.sdkInt)
        assertEquals(PackageSourceKind.LEGACY_PRE_API_33, classification.sourceKind)
        assertFalse(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `createAppInfoSettingsIntent targets Settings ACTION_APPLICATION_DETAILS_SETTINGS with package Uri`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = AndroidSmsRoleController(context)
        val intent = roleController.createAppInfoSettingsIntent()

        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:${context.packageName}", intent.dataString)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `BackgroundInboxSorter never queries Telephony while onboarding is incomplete and pauses on role loss`() = runTest {
        val queryCount = AtomicInteger(0)
        val fakeStore = FakeOnboardingStore(initialCompleted = false)
        val fakeRole = FakeRoleController(roleHeld = true)
        val guard = TelephonyAccessGuard(fakeStore, fakeRole)
        val counter = object : TelephonyInboxCounter {
            override suspend fun countInboxMessagesReadOnly(): Int {
                check(guard.canAccessTelephonyProvider())
                return queryCount.incrementAndGet() * 42
            }
        }
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = fakeStore,
            smsRoleController = fakeRole,
            accessGuard = guard,
            inboxCounter = counter,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        // Attempt to start while onboarding is incomplete -> zero provider reads!
        sorter.startInitialSortIfAuthorized()
        assertEquals(0, queryCount.get())
        assertEquals(InboxSortingState.BlockedUntilOnboardingComplete, sorter.sortingState.value)

        // Complete onboarding with ROLE_SMS held -> provider read succeeds once!
        fakeStore.markOnboardingCompleted()
        sorter.startInitialSortIfAuthorized()
        assertEquals(1, queryCount.get())
        assertEquals(InboxSortingState.UpToDate(categorizedMessages = 42), sorter.sortingState.value)

        // Lose ROLE_SMS -> immediately transitions to PausedDefaultSmsRoleLost!
        fakeRole.roleHeld = false
        sorter.syncAuthorizationState()
        assertEquals(InboxSortingState.PausedDefaultSmsRoleLost, sorter.sortingState.value)
        assertFalse(guard.canAccessTelephonyProvider())
    }

    private class FakeOnboardingStore(initialCompleted: Boolean) : OnboardingStateStore {
        private val flow = MutableStateFlow(initialCompleted)
        override val isOnboardingCompleted: StateFlow<Boolean> = flow
        override fun isOnboardingCompletedSync(): Boolean = flow.value
        override suspend fun markOnboardingCompleted() {
            flow.value = true
        }
        override suspend fun resetOnboarding() {
            flow.value = false
        }
    }

    private class FakeRoleController(var roleHeld: Boolean) : SmsRoleController {
        override val packageName: String = "com.MySMSApp.privatesms"
        override val sdkInt: Int = 34
        override fun isSmsRoleAvailable(): Boolean = true
        override fun isSmsRoleHeld(): Boolean = roleHeld
        override fun isNotificationsPermissionGranted(): Boolean = true
        override fun createRequestSmsRoleIntent() = android.content.Intent("TEST_ROLE")
        override fun createAppInfoSettingsIntent() = android.content.Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
