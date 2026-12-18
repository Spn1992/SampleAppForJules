package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseResetResult
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveCrossCuttingAppFixesTest {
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
    fun databaseRecoveryOverlay_mapsAllReasonsToPlainLanguage_andExposesPoliteLiveRegion() {
        val rawEnumNames = DatabaseKeyFailureReason.entries.map { it.name }
        val internalMessage = "javax.crypto.AEADBadTagException: tag mismatch in AndroidKeyStore"

        var activeReason by mutableStateOf(DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING)
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                DatabaseRecoveryOverlay(
                    recoveryState =
                        DatabaseKeyRecoveryState.KeyUnwrapFailed(
                            reason = activeReason,
                            existingDatabasePreserved = true,
                            preservedDatabasePath = "/data/user/0/app/databases/privatesms_encrypted.db",
                            message = internalMessage,
                        ),
                    onConfirmReset = { DatabaseResetResult.Failed(message = "") },
                    onContinueTemporarySession = {},
                    onRestartApp = {},
                )
            }
        }

        DatabaseKeyFailureReason.entries.forEach { reason ->
            composeRule.runOnIdle { activeReason = reason }
            composeRule.waitForIdle()

            val allText =
                composeRule
                    .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
                    .joinToString(" ")

            rawEnumNames.forEach { enumName ->
                assertFalse("Should not leak raw enum name $enumName", allText.contains(enumName))
            }
            assertFalse("Should not leak raw exception message", allText.contains("AEADBadTagException"))
            assertFalse("Should not leak AndroidKeyStore jargon", allText.contains("AndroidKeyStore"))
            composeRule.onNodeWithTag(DatabaseRecoveryTestTags.FAILURE_REASON).assertIsDisplayed()
        }

        // Recovery card must expose polite live region semantics.
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
    }

    @Test
    fun databaseRecoveryOverlay_resetInProgress_exposesContentDescriptionAndLiveRegion() {
        val gate = CompletableDeferred<DatabaseResetResult>()
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                DatabaseRecoveryOverlay(
                    recoveryState =
                        DatabaseKeyRecoveryState.KeyUnwrapFailed(
                            reason = DatabaseKeyFailureReason.AEAD_TAG_MISMATCH,
                            existingDatabasePreserved = true,
                            preservedDatabasePath = null,
                            message = "raw internal error",
                        ),
                    onConfirmReset = { gate.await() },
                    onContinueTemporarySession = {},
                    onRestartApp = {},
                )
            }
        }

        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_RESET_BUTTON).performClick()
        composeRule.waitForIdle()

        val resettingDescription =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.database_recovery_resetting_cd)
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf(resettingDescription),
                ) and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        gate.complete(DatabaseResetResult.Failed(message = "Cancelled"))
    }

    @Test
    fun dataErasureNotifier_clearsAppSecurityPrefs_otpExpiryPrefs_andAvatarCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val securityStore = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        val otpExpiryStore = SharedPreferencesOtpExpiryPreferencesStore(context, Dispatchers.Unconfined)

        securityStore.setWholeAppFlagSecureEnabled(true)
        securityStore.setOtpClipboardAutoClearSeconds(120)
        otpExpiryStore.setExpiryMinutes(30)
        InboxAvatarBitmapCache.put("contact://1", ImageBitmap(4, 4))

        assertTrue(securityStore.isWholeAppFlagSecureEnabled())
        assertEquals(120, securityStore.currentOtpClipboardAutoClearSeconds())
        assertEquals(30, otpExpiryStore.currentExpiryMinutes())
        assertTrue(InboxAvatarBitmapCache.get("contact://1") != null)

        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        assertFalse(securityStore.isWholeAppFlagSecureEnabled())
        assertEquals(0, securityStore.currentOtpClipboardAutoClearSeconds())
        assertEquals(DEFAULT_OTP_EXPIRY_MINUTES, otpExpiryStore.currentExpiryMinutes())
        assertNull(InboxAvatarBitmapCache.get("contact://1"))

        // Reload from SharedPreferences to verify persisted values were also wiped.
        val reloadedSecurity = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        val reloadedOtp = SharedPreferencesOtpExpiryPreferencesStore(context, Dispatchers.Unconfined)
        assertFalse(reloadedSecurity.isWholeAppFlagSecureEnabled())
        assertEquals(0, reloadedSecurity.currentOtpClipboardAutoClearSeconds())
        assertEquals(DEFAULT_OTP_EXPIRY_MINUTES, reloadedOtp.currentExpiryMinutes())
    }

    @Test
    fun batchIngestor_autoUnarchive_usesBatchedGetAllAndUpsertAllWithoutPerThreadQueries() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val countingDao = CountingThreadTriageStateDao(db.threadTriageStateDao())
                val archived =
                    (1..5).map { idx ->
                        ThreadTriageStateEntity(
                            threadKey = "thread:$idx",
                            isArchived = true,
                            updatedAtMillis = 1_000L,
                        )
                    }
                db.threadTriageStateDao().upsertAll(archived)

                val ingestor =
                    SqlCipherTelephonySmsBatchIngestor(
                        scopedInboxRepository = ScopedInboxRepository(db),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        clockMillis = { 5_000L },
                        threadTriageStateDao = countingDao,
                    )

                val messages =
                    (1..5).map { idx ->
                        IngestedTelephonyMessage(
                            smsId = "sms:$idx",
                            senderAddress = "+1555000000$idx",
                            body = "New message $idx",
                            timestampEpochMs = 2_000L,
                            formattedTime = "10:00 AM",
                            simSlot = 0,
                            isMms = false,
                            threadId = idx.toLong(),
                        )
                    }

                ingestor.ingestBatch(messages)

                assertEquals("Must not execute N+1 per-thread getByThreadKey queries", 0, countingDao.getByThreadKeyCalls.get())
                assertEquals("Should fetch existing triage state in a single batched getAll() call", 1, countingDao.getAllCalls.get())
                assertEquals("Should batch unarchive writes via upsertAll()", 1, countingDao.upsertAllCalls.get())

                val updated = db.threadTriageStateDao().getAll().associateBy { it.threadKey }
                (1..5).forEach { idx ->
                    assertFalse("thread:$idx should be unarchived", updated.getValue("thread:$idx").isArchived)
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun recentOtpsStrip_exposesWindowStateDescription_andWrapsAt200PercentScaleOn320dp() {
        val now = 1_750_000_000_000L
        val items =
            listOf(
                RecentOtpItem(
                    threadKey = "thread:1",
                    senderTitle = "HDFC Bank",
                    code = "482910",
                    receivedEpochMs = now - 60_000L,
                    isExpired = false,
                ),
            )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val collapsedState = context.getString(R.string.recent_otps_window_collapsed_state)
        val expandedState = context.getString(R.string.recent_otps_window_expanded_state)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    var expiryMinutes by remember { mutableStateOf(10) }
                    RecentOtpsStrip(
                        items = items,
                        expiryMinutes = expiryMinutes,
                        nowEpochMs = now,
                        onCopyOtp = {},
                        onSelectExpiryMinutes = { expiryMinutes = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.TestTag, RecentOtpsTestTags.EXPIRY_SELECTOR) and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, collapsedState),
            ).assertIsDisplayed()

        composeRule.onNodeWithTag(RecentOtpsTestTags.EXPIRY_SELECTOR).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.TestTag, RecentOtpsTestTags.EXPIRY_SELECTOR) and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expandedState),
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("thread:1")).assertIsDisplayed()

        val screenshot = File("/tmp/wave_cross_cutting_recent_otps_200pct_320dp.png")
        captureScreenshot(screenshot)
        assertTrue(screenshot.exists() && screenshot.length() > 0L)
    }

    @Test
    fun inboxHomeAndMoveToSheet_wrapCleanlyAt200PercentScaleOn320dp() {
        val sampleThread =
            InboxThreadSummary(
                threadKey = "thread:42",
                threadId = 42L,
                displayTitle = "HDFC Bank Alerts",
                senderAddress = "AD-HDFCBK-S",
                avatarInitials = "HB",
                snippet = "Your account statement is ready for review.",
                formattedTimestamp = "10:15 AM",
                timestampEpochMs = 1_750_000_000_000L,
                category = SmsCategory.TRANSACTIONS,
                unreadCount = 2,
                isMms = false,
                isOtp = true,
                hasAutoPayNotice = true,
                isArchived = true,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(1),
                        onOpenSettingsClick = {},
                        threads = listOf(sampleThread),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inbox_open_reminders_card").assertIsDisplayed()
        composeRule.onNodeWithTag("inbox_open_scheduler_card").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_BLOCKING_BUTTON).assertIsDisplayed()

        val inboxScreenshot = File("/tmp/wave_cross_cutting_inbox_200pct_320dp.png")
        captureScreenshot(inboxScreenshot)
        assertTrue(inboxScreenshot.exists() && inboxScreenshot.length() > 0L)
    }

    @Test
    fun moveToBottomSheet_wrapsCategoryAndActionButtonsAt200PercentScaleOn320dp() {
        val sampleThread =
            InboxThreadSummary(
                threadKey = "thread:99",
                threadId = 99L,
                displayTitle = "Acme Bank",
                senderAddress = "AX-ACMEBK-S",
                avatarInitials = "AB",
                snippet = "Monthly statement generated.",
                formattedTimestamp = "9:30 AM",
                timestampEpochMs = 1_750_000_000_000L,
                category = SmsCategory.PROMOTIONS,
                unreadCount = 0,
                isMms = false,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    InboxMoveToBottomSheet(
                        targetThreads = listOf(sampleThread),
                        onDismiss = {},
                        onConfirmMove = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.moveToCategoryOption(SmsCategory.PERSONAL)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.moveToCategoryOption(SmsCategory.TRANSACTIONS)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.moveToCategoryOption(SmsCategory.PROMOTIONS)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CANCEL_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun appSourceAndResources_haveNoHardcodedSharedMmsLabel_obsoleteShim_orUnusedStrings() {
        val composeEntryFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/ComposeSmsEntryActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/ComposeSmsEntryActivity.kt"),
            ).first(File::exists)
        val mainActivityFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
            ).first(File::exists)
        val stringsFile =
            listOf(
                File("src/main/res/values/strings.xml"),
                File("app/src/main/res/values/strings.xml"),
            ).first(File::exists)

        assertFalse(composeEntryFile.readText().contains("\"Shared MMS attachments\""))
        assertFalse(mainActivityFile.readText().contains("internal fun OfflineSearchTab("))
        val stringsXml = stringsFile.readText()
        assertFalse(stringsXml.contains("name=\"action_open_settings\""))
        assertFalse(stringsXml.contains("name=\"recent_otps_window_label\""))
    }

    private fun captureScreenshot(targetFile: File) {
        composeRule.runOnUiThread {
            val rootView = composeRule.activity.window.decorView.rootView
            val width = rootView.width.coerceAtLeast(1)
            val height = rootView.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            rootView.draw(canvas)
            FileOutputStream(targetFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bitmap.recycle()
        }
    }

    private class CountingThreadTriageStateDao(
        private val delegate: ThreadTriageStateDao,
    ) : ThreadTriageStateDao {
        val getAllCalls = AtomicInteger(0)
        val getByThreadKeyCalls = AtomicInteger(0)
        val upsertAllCalls = AtomicInteger(0)

        override fun observeAll(): Flow<List<ThreadTriageStateEntity>> = delegate.observeAll()

        override suspend fun getAll(): List<ThreadTriageStateEntity> {
            getAllCalls.incrementAndGet()
            return delegate.getAll()
        }

        override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
            getByThreadKeyCalls.incrementAndGet()
            return delegate.getByThreadKey(threadKey)
        }

        override suspend fun upsert(entity: ThreadTriageStateEntity) = delegate.upsert(entity)

        override suspend fun upsertAll(entities: List<ThreadTriageStateEntity>) {
            upsertAllCalls.incrementAndGet()
            delegate.upsertAll(entities)
        }

        override suspend fun deleteByThreadKey(threadKey: String) = delegate.deleteByThreadKey(threadKey)

        override suspend fun clearArchivedForThreadKeysChunk(
            threadKeys: List<String>,
            updatedAtMillis: Long,
        ): Int = delegate.clearArchivedForThreadKeysChunk(threadKeys, updatedAtMillis)
    }
}
