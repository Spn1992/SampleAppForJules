package com.mysmsapp.privatesms

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseResetResult
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAr8AppPerfA11yTest {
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
    fun otpExpiryStore_avoidsSyncMainThreadIo_andPreservesPreHydrationWrite() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        baseContext
            .getSharedPreferences(SharedPreferencesOtpExpiryPreferencesStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(SharedPreferencesOtpExpiryPreferencesStore.KEY_OTP_EXPIRY_MINUTES, 30)
            .commit()

        val prefsLookups = AtomicInteger(0)
        val countingContext =
            object : ContextWrapper(baseContext) {
                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences {
                    prefsLookups.incrementAndGet()
                    return super.getSharedPreferences(name, mode)
                }
            }

        val scheduler = TestCoroutineScheduler()
        val dispatcher = StandardTestDispatcher(scheduler)
        val store = SharedPreferencesOtpExpiryPreferencesStore(countingContext, dispatcher)

        // Construction must not touch SharedPreferences synchronously on the calling thread.
        assertEquals(0, prefsLookups.get())
        assertEquals(DEFAULT_OTP_EXPIRY_MINUTES, store.currentExpiryMinutes())

        // A user write before hydration completes must win over the stale disk value (30).
        store.setExpiryMinutes(15)
        scheduler.advanceUntilIdle()
        assertEquals(15, store.currentExpiryMinutes())

        val reloaded = SharedPreferencesOtpExpiryPreferencesStore(baseContext, Dispatchers.Unconfined)
        assertEquals(15, reloaded.currentExpiryMinutes())
    }

    @Test
    fun hiddenMessageIdSet_ignoresVaultLockToggle_andTracksHiddenIdChanges() {
        val baseThread =
            HiddenThreadSummary(
                threadId = 10L,
                displayTitle = "Private Contact",
                addressSummary = "+15551234567",
                storageState = MessageStorageState.VAULT_OWNED,
                messageIds = listOf(101L, 102L),
                messageCount = 2,
                mmsAttachmentCount = 0,
                latestTimestampMillis = 1_750_000_000_000L,
            )
        val unlockedInventory =
            VaultTrashInventory(
                vaultConversationCount = 1,
                vaultMessageCount = 2,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = false,
                recycleBinMessageCount = 0,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = null,
                hiddenThreads = listOf(baseThread),
            )
        val lockedInventory = unlockedInventory.copy(isVaultBiometricLocked = true)
        val updatedInventory =
            unlockedInventory.copy(
                vaultMessageCount = 3,
                hiddenThreads = listOf(baseThread.copy(messageIds = listOf(101L, 102L, 103L), messageCount = 3)),
            )

        assertEquals(hiddenMessageIdSet(unlockedInventory), hiddenMessageIdSet(lockedInventory))
        assertNotEquals(hiddenMessageIdSet(unlockedInventory), hiddenMessageIdSet(updatedInventory))
    }

    @Test
    fun mainActivitySource_wiresLazyOtpStore_lightweightVaultCheck_andSpamAndBlockedRoute() {
        val mainActivityFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
            ).first(File::exists)
        val source = mainActivityFile.readText()

        assertTrue(source.contains("lateinit var otpExpiryPreferencesStore: Lazy<OtpExpiryPreferencesStore>"))
        assertFalse(source.contains("observeAllHiddenMessages"))
        assertTrue(source.contains("hasExistingProtectedVaultItems()"))
        assertTrue(source.contains("onOpenSpamAndBlockedClick ="))
        assertTrue(source.contains("BlockingDestination.createRoute()"))
        assertFalse(source.contains("ExperimentalFoundationApi"))
    }

    @Test
    fun databaseRecoveryConfirmDialog_hasHeadingSemantics_plainLanguage_andFits200PercentScale() {
        val state =
            DatabaseKeyRecoveryState.KeyUnwrapFailed(
                reason = DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING,
                existingDatabasePreserved = true,
                preservedDatabasePath = "/data/user/0/app/databases/privatesms_encrypted.db",
                message = "Keystore alias was cleared.",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    DatabaseRecoveryOverlay(
                        recoveryState = state,
                        onConfirmReset = { DatabaseResetResult.Failed(message = "Unused") },
                        onContinueTemporarySession = {},
                        onRestartApp = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and
                    hasAnyAncestor(hasTestTag(DatabaseRecoveryTestTags.CONFIRM_DIALOG)),
            ).assertIsDisplayed()

        val allText =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
                .joinToString(" ")

        assertFalse(allText.contains("SQLCipher", ignoreCase = true))
        assertFalse(allText.contains("Android Keystore", ignoreCase = true))
        assertFalse(allText.contains("TelephonyProvider", ignoreCase = true))
        assertFalse(allText.contains("wrapping key", ignoreCase = true))

        val screenshot = File("/tmp/wave_ar8_db_recovery_dialog_200pct.png")
        captureScreenshot(screenshot)
        assertTrue(screenshot.exists() && screenshot.length() > 0L)
    }

    @Test
    fun inboxEmptyThreadsCard_exposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    threads = emptyList(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
    }

    @Test
    fun recentOtpsStrip_expiredCardMeetsContrastAcrossThemes_andExpiryChipsRenderCheckmark() {
        val capturedSchemes = mutableMapOf<ThemePreference, ColorScheme>()
        val now = 1_750_000_000_000L
        val threads =
            listOf(
                otpThread("otp_active", 1L, "HDFC Bank", "Your HDFC OTP is 482915.", now - 2L * 60_000L),
                otpThread("otp_expired", 2L, "Google", "G-604219 is your verification code.", now - 7L * 60_000L),
            )

        composeRule.setContent {
            listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
                MySmsTheme(themePreference = pref, dynamicColor = false) {
                    capturedSchemes[pref] = MaterialTheme.colorScheme
                }
            }
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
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

        listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
            val scheme = requireNotNull(capturedSchemes[pref])
            val ratio = contrastRatio(scheme.onSurfaceVariant, scheme.surfaceContainerLow)
            assertTrue("Expected >= 4.5:1 contrast in $pref, was $ratio", ratio >= 4.5)
        }

        composeRule.onNodeWithTag(RecentOtpsTestTags.EXPIRY_SELECTOR).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.CARDS_ROW)
            .performScrollToNode(hasTestTag(RecentOtpsTestTags.card("otp_expired")))
        composeRule.waitForIdle()

        val screenshot = File("/tmp/wave_ar8_recent_otps_expired_contrast.png")
        captureScreenshot(screenshot)
        assertTrue(screenshot.exists() && screenshot.length() > 0L)
    }

    private fun otpThread(
        key: String,
        id: Long,
        sender: String,
        snippet: String,
        timestampMs: Long,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = id,
            senderAddress = sender,
            displayTitle = sender,
            avatarInitials = sender.take(2).uppercase(),
            snippet = snippet,
            timestampEpochMs = timestampMs,
            formattedTimestamp = "2m",
            category = SmsCategory.TRANSACTIONS,
            unreadCount = 1,
            isMms = false,
            isOtp = true,
        )

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fgLum = foreground.luminance().toDouble()
        val bgLum = background.luminance().toDouble()
        val lighter = max(fgLum, bgLum)
        val darker = min(fgLum, bgLum)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun captureScreenshot(outFile: File) {
        composeRule.runOnUiThread {
            composeRule.activity.actionBar?.hide()
            val decor = composeRule.activity.window.decorView
            val bitmap =
                Bitmap.createBitmap(
                    decor.width.coerceAtLeast(1),
                    decor.height.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
            decor.draw(Canvas(bitmap))
            FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
