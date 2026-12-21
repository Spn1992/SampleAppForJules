package com.mysmsapp.privatesms

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.UriPermission
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.KeystoreFinancePinStore
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV16AppSecurityAndSkippabilityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // Application release manifests exclude compose-ui-test-manifest; register ComponentActivity
    // before createComposeRule() launches it in StandardRelease/OfflineRelease Robolectric tests.
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `AppDataErasureCleaner deletes all PIN files, resets sessions, releases SAF URIs, and cancels backup work`() =
        runBlocking {
            val noBackupDir = tempFolder.newFolder("app_erasure_no_backup")
            AppDataErasureCleaner.NO_BACKUP_PIN_FILE_NAMES.forEach { fileName ->
                File(noBackupDir, fileName).writeText("encrypted-placeholder")
            }

            val vaultManager =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    pbkdf2Iterations = 1_000,
                )
            vaultManager.awaitHydration()
            vaultManager.configureVaultPin("1234".toCharArray())
            vaultManager.setAppLockEnabled(true)

            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 1_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("4321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)

            val grantedUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups")
            val releasedCalls = mutableListOf<Pair<Uri, Int>>()
            val baseContext = RuntimeEnvironment.getApplication()
            val fakeResolver =
                object : ContentResolver(baseContext) {
                    override fun getPersistedUriPermissions(): MutableList<UriPermission> =
                        mutableListOf(createFakeUriPermission(grantedUri, read = true, write = true))

                    override fun releasePersistableUriPermission(
                        uri: Uri,
                        modeFlags: Int,
                    ) {
                        releasedCalls += uri to modeFlags
                    }
                }
            val fakeContext =
                object : ContextWrapper(baseContext) {
                    override fun getNoBackupFilesDir(): File = noBackupDir

                    override fun getContentResolver(): ContentResolver = fakeResolver
                }
            val backupCancelled = AtomicBoolean(false)

            AppDataErasureCleaner.eraseAppManagedSecurityAndBackupState(
                context = fakeContext,
                vaultAuthSessionManager = vaultManager,
                financeAuthSessionManager = financeManager,
                cancelScheduledBackupWork = { backupCancelled.set(true) },
            )

            AppDataErasureCleaner.NO_BACKUP_PIN_FILE_NAMES.forEach { fileName ->
                assertFalse(
                    "Expected $fileName to be deleted during erasure",
                    File(noBackupDir, fileName).exists(),
                )
            }
            assertFalse(vaultManager.isPinConfigured.value)
            assertFalse(vaultManager.isAppLockEnabled.value)
            assertFalse(financeManager.isPinConfigured.value)
            assertFalse(financeManager.isFinanceLockEnabled.value)
            assertTrue("Expected scheduled backup cancellation on cold start", backupCancelled.get())
            assertEquals(1, releasedCalls.size)
            assertEquals(grantedUri, releasedCalls.single().first)
            assertEquals(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                releasedCalls.single().second,
            )
        }

    @Test
    fun `PrivateSmsApplication cold-start erasure listener deletes no-backup PIN files`() {
        val noBackupDir = RuntimeEnvironment.getApplication().noBackupFilesDir
        val pinFiles =
            listOf(
                File(noBackupDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME),
                File(noBackupDir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME),
                File(noBackupDir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME),
                File(noBackupDir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME),
            )
        pinFiles.forEach { it.writeText("placeholder") }

        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        pinFiles.forEach { file ->
            assertFalse("Expected ${file.name} to be deleted via cold-start erasure listener", file.exists())
        }
    }

    @Test
    fun `AppSimColorResolver guards negative subscriptionId and zero tint while delegating to SimColorResolver`() {
        val negativeSubSim =
            ActiveSimSlot(
                subscriptionId = -1,
                simSlotIndex = 0,
                displayName = "SIM 1",
                carrierName = "Carrier",
                iconTintArgb = 0,
            )
        val surface = Color(0xFFFCFBF8)
        val resolved =
            AppSimColorResolver.resolveColorsForSim(
                sim = negativeSubSim,
                subscriptionTints = mapOf(-1 to 0xFFFF0000.toInt()),
                isDarkTheme = false,
                surfaceColor = surface,
            )
        val expectedFallback =
            SimColorResolver.resolveColors(
                iconTint = null,
                slotIndex = 0,
                surfaceColor = surface,
                isDarkTheme = false,
            )

        assertEquals(expectedFallback.containerColor, resolved.containerColor)
        assertEquals(expectedFallback.contentColor, resolved.contentColor)
        assertEquals(expectedFallback.borderColor, resolved.borderColor)
        assertTrue(
            "Expected WCAG AA text contrast >= 4.5:1",
            SimColorResolver.contrastRatio(resolved.contentColor, resolved.containerColor) >= 4.5,
        )
    }

    @Test
    fun `AppSimColorResolver disambiguates colliding OEM tints identically to SimColorResolver across themes`() {
        val collidingTint = 0xFF1976D2.toInt()
        val sim1 = ActiveSimSlot(1, 0, "Airtel", "Airtel", iconTintArgb = collidingTint)
        val sim2 = ActiveSimSlot(2, 1, "Jio", "Jio", iconTintArgb = collidingTint)
        val sims = listOf(sim1, sim2)
        val options =
            listOf(
                SimSelectorOption(1, sim1.chipLabel, collidingTint, 0),
                SimSelectorOption(2, sim2.chipLabel, collidingTint, 1),
            )
        val themeSurfaces =
            listOf(
                Triple("Light", Color(0xFFFCFBF8), false),
                Triple("Dark", Color(0xFF121413), true),
                Triple("AMOLED", Color(0xFF000000), true),
            )

        for ((themeName, surface, isDark) in themeSurfaces) {
            val expectedMap = SimColorResolver.resolveColorsForOptions(options, surface, isDark)
            val appMap = AppSimColorResolver.resolveColorsForSims(sims, isDarkTheme = isDark, surfaceColor = surface)
            assertEquals("$themeName: AppSimColorResolver map must match SimColorResolver", expectedMap, appMap)

            val badge1 = AppSimColorResolver.resolveColorsForSimBadgeLabel("SIM 1", sims, isDarkTheme = isDark, surfaceColor = surface)
            val badge2 = AppSimColorResolver.resolveColorsForSimBadgeLabel("SIM 2", sims, isDarkTheme = isDark, surfaceColor = surface)
            assertEquals("$themeName: SIM 1 badge must match disambiguated map", expectedMap[1], badge1)
            assertEquals("$themeName: SIM 2 badge must match disambiguated map", expectedMap[2], badge2)
            assertTrue("$themeName: colliding SIMs must produce distinct containers", badge1!!.containerColor != badge2!!.containerColor)
            assertTrue(
                "$themeName SIM 1 text contrast >= 4.5",
                SimColorResolver.contrastRatio(badge1.contentColor, badge1.containerColor) >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
            )
            assertTrue(
                "$themeName SIM 2 border contrast >= 3.0",
                SimColorResolver.contrastRatio(badge2.borderColor, surface) >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            )
        }
    }

    @Test(expected = CancellationException::class)
    fun `AppSimColorResolver readSubscriptionTintMap propagates CancellationException`() {
        val baseContext = RuntimeEnvironment.getApplication()
        val cancellingContext =
            object : ContextWrapper(baseContext) {
                override fun checkPermission(
                    permission: String,
                    pid: Int,
                    uid: Int,
                ): Int =
                    if (permission == Manifest.permission.READ_PHONE_STATE) {
                        PackageManager.PERMISSION_GRANTED
                    } else {
                        super.checkPermission(permission, pid, uid)
                    }

                override fun getSystemService(name: String): Any? {
                    if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) {
                        throw CancellationException("cancelled")
                    }
                    return super.getSystemService(name)
                }
            }
        AppSimColorResolver.readSubscriptionTintMap(cancellingContext)
    }

    @Test(expected = CancellationException::class)
    fun `runCatchingNonCancellation rethrows CancellationException`() {
        runCatchingNonCancellation {
            throw CancellationException("cancelled")
        }
    }

    @Test
    fun `PrivateSmsApplication source offloads notification channels and onboarding hydration to Dispatchers IO`() {
        val appFile = File("src/main/kotlin/com/mysmsapp/privatesms/PrivateSmsApplication.kt")
        val source = appFile.readText()
        assertTrue(
            "Expected notification channel registration to run on Dispatchers.IO",
            source.contains(
                "applicationScope.launch(Dispatchers.IO) {\n                runCatching { notificationDispatcher.ensureChannelsRegistered() }",
            ),
        )
        assertTrue(
            "Expected cold-start erasure cleaner to be registered in PrivateSmsApplication",
            source.contains("AppDataErasureCleaner.eraseAppManagedSecurityAndBackupState("),
        )
    }

    @Test
    fun `InboxThreadRow skips recomposition when unrelated parent state changes`() {
        val thread = sampleSkippabilityThread()
        val simPalette =
            AppSimTintPalette(
                availableSims =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            displayName = "SIM 1",
                            carrierName = "Carrier",
                        ),
                    ),
                subscriptionTints = mapOf(1 to 0xFF006D5B.toInt()),
            )
        val rowCompositions = AtomicInteger(0)
        var unrelatedCounter by mutableIntStateOf(0)

        composeRule.setContent {
            MySmsTheme {
                val unused = unrelatedCounter
                val menuActions = remember { InboxThreadMenuActions() }
                val onClick = remember { {} }
                val onLongClick = remember { {} }
                val onSwipe = remember { { _: InboxSwipeAction -> } }
                val onRetry = remember { {} }
                TrackedInboxRowHost(
                    recompositionCounter = rowCompositions,
                    thread = thread,
                    menuActions = menuActions,
                    simTintPalette = simPalette,
                    onSwipe = onSwipe,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onRetry = onRetry,
                )
                assertTrue(unused >= 0)
            }
        }
        composeRule.waitForIdle()
        val initialCount = rowCompositions.get()
        assertEquals(1, initialCount)

        composeRule.runOnIdle { unrelatedCounter = 1 }
        composeRule.waitForIdle()

        assertEquals(
            "Expected InboxThreadRow wrapper with stable params to skip recomposition",
            initialCount,
            rowCompositions.get(),
        )
    }

    private fun sampleSkippabilityThread(): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "t-skip-1",
            threadId = 42L,
            senderAddress = "+15551234567",
            displayTitle = "Alex Rivera",
            avatarInitials = "AR",
            snippet = "See you at 5pm",
            timestampEpochMs = 1_700_000_000_000L,
            formattedTimestamp = "5:00 PM",
            unreadCount = 1,
            isMms = false,
            category = SmsCategory.PERSONAL,
            simBadgeLabel = "SIM 1",
        )

    @Test
    fun `RecentOtpsStrip renders cleanly with stabilized per-item callbacks across timer ticks`() {
        val baseTime = 1_700_000_000_000L
        val items =
            listOf(
                RecentOtpItem(
                    threadKey = "otp-1",
                    senderTitle = "HDFCBK",
                    code = "482910",
                    receivedEpochMs = baseTime,
                    isUnread = true,
                ),
            )
        var nowEpochMs by mutableLongStateOf(baseTime + 10_000L)
        val copiedCodes = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                val onCopy =
                    remember {
                        { item: RecentOtpItem ->
                            copiedCodes += item.code
                            Unit
                        }
                    }
                RecentOtpsStrip(
                    items = items,
                    nowEpochMs = nowEpochMs,
                    onCopyOtp = onCopy,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            nowEpochMs = baseTime + 40_000L
        }
        composeRule.waitForIdle()
        assertTrue(copiedCodes.isEmpty())
    }

    @Composable
    private fun TrackedInboxRowHost(
        recompositionCounter: AtomicInteger,
        thread: InboxThreadSummary,
        menuActions: InboxThreadMenuActions,
        simTintPalette: AppSimTintPalette,
        onSwipe: (InboxSwipeAction) -> Unit,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
        onRetry: () -> Unit,
    ) {
        SideEffect {
            recompositionCounter.incrementAndGet()
        }
        InboxThreadRow(
            thread = thread,
            paletteIndex = 0,
            isSelected = false,
            menuActions = menuActions,
            simTintPalette = simTintPalette,
            onTriggerSwipeAction = onSwipe,
            onClick = onClick,
            onLongClick = onLongClick,
            onRetryMmsClick = onRetry,
        )
    }

    private fun createFakeUriPermission(
        uri: Uri,
        read: Boolean,
        write: Boolean,
    ): UriPermission {
        val ctor =
            UriPermission::class.java.getDeclaredConstructor(
                Uri::class.java,
                Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
            )
        ctor.isAccessible = true
        var flags = 0
        if (read) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (write) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return ctor.newInstance(uri, flags, 1_700_000_000_000L)
    }
}
