package com.mysmsapp.privatesms

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveU1AppSecurityHardeningTest {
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

    @Test
    fun sharedPreferencesAppSecurityPreferencesStore_defaultsFalse_andPersistsUpdates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context
            .getSharedPreferences(
                SharedPreferencesAppSecurityPreferencesStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            ).edit()
            .clear()
            .commit()

        val firstStore = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        assertFalse(firstStore.isWholeAppFlagSecureEnabled())
        assertFalse(firstStore.wholeAppFlagSecureEnabled.value)
        assertFalse(firstStore.isIncognitoKeyboardEnabled())
        assertFalse(firstStore.incognitoKeyboardEnabled.value)

        firstStore.setWholeAppFlagSecureEnabled(true)
        firstStore.setIncognitoKeyboardEnabled(true)
        assertTrue(firstStore.isWholeAppFlagSecureEnabled())
        assertTrue(firstStore.wholeAppFlagSecureEnabled.value)
        assertTrue(firstStore.isIncognitoKeyboardEnabled())
        assertTrue(firstStore.incognitoKeyboardEnabled.value)

        val reloadedStore = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        assertTrue(reloadedStore.isWholeAppFlagSecureEnabled())
        assertTrue(reloadedStore.isIncognitoKeyboardEnabled())

        reloadedStore.setWholeAppFlagSecureEnabled(false)
        reloadedStore.setIncognitoKeyboardEnabled(false)
        val afterDisable = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        assertFalse(afterDisable.isWholeAppFlagSecureEnabled())
        assertFalse(afterDisable.isIncognitoKeyboardEnabled())

        // Database erasure must reset incognitoKeyboardEnabled back to false and clear SharedPreferences.
        afterDisable.setIncognitoKeyboardEnabled(true)
        assertTrue(afterDisable.isIncognitoKeyboardEnabled())
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        assertFalse(afterDisable.isIncognitoKeyboardEnabled())
        assertFalse(
            SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined).isIncognitoKeyboardEnabled(),
        )
    }

    @Test
    fun sharedPreferencesAppSecurityPreferencesStore_hydratesAsynchronously_andPreservesPreHydrationWrites() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        baseContext
            .getSharedPreferences(
                SharedPreferencesAppSecurityPreferencesStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            ).edit()
            .putBoolean(SharedPreferencesAppSecurityPreferencesStore.KEY_WHOLE_APP_FLAG_SECURE_ENABLED, true)
            .commit()

        val getPrefsCalls = AtomicInteger(0)
        val spyContext =
            object : ContextWrapper(baseContext) {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences {
                    getPrefsCalls.incrementAndGet()
                    return super.getSharedPreferences(name, mode)
                }
            }

        val hydrationDispatcher = StandardTestDispatcher()
        val hydratingStore = SharedPreferencesAppSecurityPreferencesStore(spyContext, hydrationDispatcher)
        assertEquals(
            "Constructor must not call getSharedPreferences synchronously",
            0,
            getPrefsCalls.get(),
        )
        assertFalse(hydratingStore.isWholeAppFlagSecureEnabled())

        hydrationDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, getPrefsCalls.get())
        assertTrue(hydratingStore.isWholeAppFlagSecureEnabled())

        // Pre-hydration write must win over older persisted true value once hydration completes.
        val preWriteDispatcher = StandardTestDispatcher()
        val preWriteStore = SharedPreferencesAppSecurityPreferencesStore(spyContext, preWriteDispatcher)
        preWriteStore.setWholeAppFlagSecureEnabled(false)
        preWriteDispatcher.scheduler.advanceUntilIdle()
        assertFalse(preWriteStore.isWholeAppFlagSecureEnabled())
        assertFalse(
            baseContext
                .getSharedPreferences(
                    SharedPreferencesAppSecurityPreferencesStore.PREFS_NAME,
                    Context.MODE_PRIVATE,
                ).getBoolean(SharedPreferencesAppSecurityPreferencesStore.KEY_WHOLE_APP_FLAG_SECURE_ENABLED, true),
        )
    }

    @Test
    fun sharedPreferencesAppSecurityPreferencesStore_handlesReadErrorsSafely() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val failingContext =
            object : ContextWrapper(baseContext) {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences = throw SecurityException("simulated direct-boot read failure")
            }
        val failingDispatcher = StandardTestDispatcher()
        val failingStore = SharedPreferencesAppSecurityPreferencesStore(failingContext, failingDispatcher)
        failingDispatcher.scheduler.advanceUntilIdle()
        assertFalse(failingStore.isWholeAppFlagSecureEnabled())
    }

    @Test
    fun localDeviceIntegrityDetector_cachesAssessment_andAvoidsRepeatedSyscallsAndIpc() {
        val fileChecks = AtomicInteger(0)
        val packageChecks = AtomicInteger(0)
        val detector =
            buildDetector(
                fileExists = {
                    fileChecks.incrementAndGet()
                    false
                },
                isPackageInstalled = {
                    packageChecks.incrementAndGet()
                    false
                },
            )

        val first = detector.assess()
        val firstFileChecks = fileChecks.get()
        val firstPackageChecks = packageChecks.get()
        assertTrue(firstFileChecks > 0)
        assertTrue(firstPackageChecks > 0)

        val second = detector.assess()
        val third = detector.assess()
        assertEquals(first, second)
        assertEquals(first, third)
        assertEquals(firstFileChecks, fileChecks.get())
        assertEquals(firstPackageChecks, packageChecks.get())
    }

    @Test
    fun wholeAppFlagSecurePreference_usesReferenceCountedTokens_neverClearsProtectedScreens() {
        val prefsStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        var screenRequiresFlagSecure by mutableStateOf(false)

        composeRule.setContent {
            val wholeAppEnabled by prefsStore.wholeAppFlagSecureEnabled.collectAsStateWithLifecycle()
            FlagSecureScreenEffect(enabled = wholeAppEnabled)
            FlagSecureScreenEffect(enabled = screenRequiresFlagSecure)
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))

        prefsStore.setWholeAppFlagSecureEnabled(true)
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        screenRequiresFlagSecure = true
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Toggling whole-app FLAG_SECURE off must NOT clear FLAG_SECURE while a protected screen holds a token.
        prefsStore.setWholeAppFlagSecureEnabled(false)
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Releasing the protected screen's token clears FLAG_SECURE when no holders remain.
        screenRequiresFlagSecure = false
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun mainActivityNavHost_vaultHubRouteAppliesFlagSecure_andWholeAppPreferenceWired() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val mainActivitySource =
            File(
                repoRoot,
                "app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt",
            ).readText()

        val vaultRouteBlock =
            mainActivitySource
                .substringAfter("composable<AppRoutes.VaultAndRecycleBin>")
                .substringBefore("composable<AppRoutes.Backup>")
        assertTrue(
            "Vault & Recycle Bin route wrapper in MainActivity must acquire FlagSecureScreenEffect(enabled = true)",
            vaultRouteBlock.contains("FlagSecureScreenEffect(enabled = true)"),
        )
        val appSecurityHostsSource =
            File(
                repoRoot,
                "app/src/main/kotlin/com/mysmsapp/privatesms/AppSecurityHosts.kt",
            ).readText()
        assertTrue(
            "MainActivity must delegate whole-app lock and FLAG_SECURE wiring to AppLockSecurityGateHost",
            mainActivitySource.contains("AppLockSecurityGateHost("),
        )
        assertTrue(
            "AppLockSecurityGateHost must wire wholeAppFlagSecureEnabled into FlagSecureScreenEffect",
            appSecurityHostsSource.contains("FlagSecureScreenEffect(enabled = securityState.wholeAppFlagSecureEnabled)"),
        )
        assertTrue(
            "MainActivity must hydrate incognitoKeyboardEnabled from WholeAppFlagSecurePreferencesStore",
            mainActivitySource.contains("getExplicitIncognitoKeyboardEnabled()"),
        )
        assertTrue(
            "MainActivity SettingsRoute must pass onIncognitoKeyboardChanged",
            mainActivitySource.contains("onIncognitoKeyboardChanged ="),
        )
        assertTrue(
            "AppLockSecurityGateHost must wrap subtree with IncognitoKeyboardTextInputInterceptor",
            appSecurityHostsSource.contains("IncognitoKeyboardTextInputInterceptor(enabled = securityState.incognitoKeyboardEnabled)"),
        )
    }

    @Test
    fun mainActivityNavHost_appIconDisguiseRouteAppliesFlagSecure_andDirectRoutingWired() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val mainActivitySource =
            File(
                repoRoot,
                "app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt",
            ).readText()

        val appIconDisguiseRouteBlock =
            mainActivitySource
                .substringAfter("composable<AppRoutes.AppIconDisguise>")
                .substringBefore("composable<SchedulerDestination>")
        assertTrue(
            "App Icon Disguise route wrapper in MainActivity must acquire FlagSecureScreenEffect(enabled = true)",
            appIconDisguiseRouteBlock.contains("FlagSecureScreenEffect(enabled = true)"),
        )
        val appLockRouteBlock =
            mainActivitySource
                .substringAfter("composable<ApplockDestination>")
                .substringBefore("composable<AppRoutes.AppIconDisguise>")
        assertTrue(
            "App Lock shortcut must route directly to AppRoutes.AppIconDisguise",
            appLockRouteBlock.contains("navController.navigate(AppRoutes.AppIconDisguise)"),
        )
        assertFalse(
            "App Lock shortcut must not route to AppRoutes.VaultAndRecycleBin",
            appLockRouteBlock.contains("AppRoutes.VaultAndRecycleBin"),
        )
        val settingsRouteBlock =
            mainActivitySource
                .substringAfter("composable<AppRoutes.Settings>")
                .substringBefore("composable<ApplockDestination>")
        assertTrue(
            "SettingsRoute must wire onOpenAppIconDisguiseClick to AppRoutes.AppIconDisguise",
            settingsRouteBlock.contains("onOpenAppIconDisguiseClick =") &&
                settingsRouteBlock.contains("navController.navigate(AppRoutes.AppIconDisguise)"),
        )
    }

    @Test
    fun localDeviceIntegrityDetector_detectsAllOfflineIndicators_andStaysCleanOnNormalDevice() {
        assertFalse(buildDetector().assess().isRootOrTamperDetected)
        assertEquals(
            setOf(DeviceIntegrityIndicator.SU_BINARY_PRESENT),
            buildDetector(fileExists = { it == "/system/xbin/su" }).assess().indicators,
        )
        assertEquals(
            setOf(DeviceIntegrityIndicator.TEST_KEYS_BUILD_TAGS),
            buildDetector(buildTags = "test-keys").assess().indicators,
        )
        assertEquals(
            setOf(DeviceIntegrityIndicator.ROOT_MANAGEMENT_INDICATOR),
            buildDetector(isPackageInstalled = { it == "com.topjohnwu.magisk" }).assess().indicators,
        )
        assertEquals(
            setOf(DeviceIntegrityIndicator.UNEXPECTED_DEBUGGABLE_FLAG),
            buildDetector(isDebugBuild = false, isAppDebuggable = true).assess().indicators,
        )
        assertFalse(buildDetector(isDebugBuild = true, isAppDebuggable = true).assess().isRootOrTamperDetected)
    }

    private fun buildDetector(
        fileExists: (String) -> Boolean = { false },
        isPackageInstalled: (String) -> Boolean = { false },
        buildTags: String? = "release-keys",
        isDebugBuild: Boolean = false,
        isAppDebuggable: Boolean = false,
    ): AndroidLocalDeviceIntegrityDetector =
        AndroidLocalDeviceIntegrityDetector(
            fileExists = fileExists,
            isPackageInstalled = isPackageInstalled,
            buildTagsProvider = { buildTags },
            isDebugBuildProvider = { isDebugBuild },
            isApplicationDebuggableProvider = { isAppDebuggable },
        )

    @Test
    fun deviceIntegrityWarningBanner_isNonBlockingDismissible_has48dpTargetAndLiveRegion() {
        var showWarning by mutableStateOf(true)
        var settingsClicked = false

        composeRule.setContent {
            MySmsTheme {
                MainWorkspaceShell(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                    activeSection = PrimarySectionTab.MESSAGES,
                    onSelectSection = {},
                    onOpenSettingsClick = { settingsClicked = true },
                    showDeviceIntegrityWarning = showWarning,
                    onDismissDeviceIntegrityWarning = { showWarning = false },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxTestTags.DEVICE_INTEGRITY_WARNING_BANNER)
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(InboxTestTags.DEVICE_INTEGRITY_WARNING_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        // App features remain fully interactive (non-blocking) while warning is visible.
        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_SETTINGS_BUTTON).assertIsDisplayed().performClick()
        assertTrue(settingsClicked)

        // Dismiss action has >= 48.dp touch target and hides the banner on tap.
        composeRule
            .onNodeWithTag(InboxTestTags.DEVICE_INTEGRITY_DISMISS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertFalse(showWarning)
        assertEquals(0, composeRule.onAllNodesWithTag(InboxTestTags.DEVICE_INTEGRITY_WARNING_BANNER).fetchSemanticsNodes().size)
    }
}
