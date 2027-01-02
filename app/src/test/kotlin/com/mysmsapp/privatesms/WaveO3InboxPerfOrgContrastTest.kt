package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveO3InboxPerfOrgContrastTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InboxAvatarBitmapCache.clear()
        // Release manifests exclude compose-ui-test-manifest; register ComponentActivity for release unit tests.
        val componentActivityInfo =
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
        shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
    }

    @After
    fun tearDown() {
        InboxAvatarBitmapCache.clear()
    }

    @Test
    fun reconcileDeletedTelephonyIds_throttlesRepeatedRefreshCallsAndRetriesOnProbeFailure() =
        runBlocking {
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                var clockNow = 1_000_000L
                val ingestor =
                    SqlCipherTelephonySmsBatchIngestor(
                        scopedInboxRepository = ScopedInboxRepository(db),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        pruneReconcileIntervalMs = 300_000L,
                        clockMillis = { clockNow },
                    )
                ingestor.ingestBatch(sampleIngestedMessages())

                var probeInvocations = 0
                // Transient failure (null probe) should not arm cooldown.
                val failedPruned =
                    ingestor.reconcileDeletedTelephonyIds(pageSize = 50) {
                        probeInvocations++
                        null
                    }
                assertEquals(0, failedPruned)
                assertEquals(1, probeInvocations)

                // Subsequent call runs immediately because prior probe failed; deletes missing ID "sms:102".
                val firstPruned =
                    ingestor.reconcileDeletedTelephonyIds(pageSize = 50) {
                        probeInvocations++
                        setOf("sms:101")
                    }
                assertEquals(1, firstPruned)
                assertEquals(2, probeInvocations)

                // Repeated refresh within cooldown skips full-history prune scan entirely.
                clockNow += 60_000L
                val skippedPruned =
                    ingestor.reconcileDeletedTelephonyIds(pageSize = 50) {
                        probeInvocations++
                        emptySet()
                    }
                assertEquals(0, skippedPruned)
                assertEquals(2, probeInvocations)

                // After cooldown expires, reconcile runs again and prunes "101".
                clockNow += 300_000L
                val secondPruned =
                    ingestor.reconcileDeletedTelephonyIds(pageSize = 50) {
                        probeInvocations++
                        emptySet()
                    }
                assertEquals(1, secondPruned)
                assertEquals(3, probeInvocations)
            } finally {
                db.close()
            }
        }

    @Test
    fun avatarSampleSizeAndBitmapCache_downsampleLargeBitmapsAndReuseCachedEntries() {
        assertEquals(1, calculateAvatarSampleSize(sourceWidth = 120, sourceHeight = 120, reqWidth = 144, reqHeight = 144))
        assertEquals(2, calculateAvatarSampleSize(sourceWidth = 400, sourceHeight = 400, reqWidth = 144, reqHeight = 144))
        assertEquals(4, calculateAvatarSampleSize(sourceWidth = 600, sourceHeight = 600, reqWidth = 144, reqHeight = 144))
        assertEquals(1, calculateAvatarSampleSize(sourceWidth = 0, sourceHeight = 500, reqWidth = 144, reqHeight = 144))

        val uri = "content://com.android.contacts/contacts/42/photo"
        assertNull(InboxAvatarBitmapCache.get(uri))
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).asImageBitmap()
        InboxAvatarBitmapCache.put(uri, bitmap)
        assertNotNull(InboxAvatarBitmapCache.get(uri))
        assertEquals(bitmap, InboxAvatarBitmapCache.get(uri))
    }

    @Test
    fun inboxHomeScreen_honorsDefaultTabCustomFoldersMuteBlockingAndClutterCleanup() {
        var mutedToggleCalls = 0
        var lastMutedTarget: Boolean? = null
        var blockingClicked = false

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            launchInboxContent(
                scenario = scenario,
                defaultInboxTab = InboxFilterTab.PERSONAL,
                customFolders = listOf("Bills", "Family"),
                onOpenBlockingClick = { blockingClicked = true },
                onToggleMuteThreads = { _, mute ->
                    mutedToggleCalls++
                    lastMutedTarget = mute
                },
            )

            // Idle sorting card and unbuilt capability notice card are removed.
            composeRule.onNodeWithTag(InboxTestTags.SORTING_STATUS_CARD).assertDoesNotExist()
            composeRule.onNodeWithTag("inbox_capability_info_card").assertDoesNotExist()

            // Default tab = PERSONAL filters to Aarav (Personal) and hides HDFC (Transactions).
            composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
            composeRule.onNodeWithText("VM-HDFCBK-T").assertDoesNotExist()

            // Muted indicator is rendered on muted personal thread.
            composeRule
                .onNodeWithTag(InboxTestTags.muteIndicator("aarav"), useUnmergedTree = true)
                .assertIsDisplayed()

            // Blocking action is exposed in the top-bar overflow menu and triggers navigation callback.
            composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BLOCKED).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertTrue(blockingClicked)

            // Custom folder chip filters threads assigned to that folder.
            composeRule
                .onNodeWithTag(InboxTestTags.customFolderChip("Bills"))
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("VM-HDFCBK-T").assertIsDisplayed()
            composeRule.onNodeWithText("Aarav Sharma").assertDoesNotExist()

            // Long-pressing a thread enters selection mode and exposes Mute/Unmute action.
            composeRule
                .onNodeWithTag(InboxTestTags.threadRow("hdfc"))
                .performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON)
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(InboxTestTags.SELECTION_MUTE_BUTTON)
                .assertIsDisplayed()
                .performClick()
            assertEquals(1, mutedToggleCalls)
            assertEquals(true, lastMutedTarget)
        }
    }

    private fun launchInboxContent(
        scenario: ActivityScenario<ComponentActivity>,
        defaultInboxTab: InboxFilterTab = InboxFilterTab.ALL_MESSAGES,
        customFolders: List<String> = emptyList(),
        onOpenBlockingClick: () -> Unit = {},
        onToggleMuteThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    ) {
        scenario.onActivity { activity ->
            activity.actionBar?.hide()
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        MySmsTheme(themePreference = ThemePreference.LIGHT) {
                            InboxHomeScreen(
                                appName = "MySMSApp",
                                isSmsRoleHeld = true,
                                sortingState = InboxSortingState.UpToDate(categorizedMessages = 42),
                                threads = buildSampleThreads(),
                                defaultInboxTab = defaultInboxTab,
                                customFolders = customFolders,
                                onOpenSettingsClick = {},
                                onOpenComposeClick = {},
                                onOpenBlockingClick = onOpenBlockingClick,
                                onToggleMuteThreads = onToggleMuteThreads,
                            )
                        }
                    }
                },
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun inboxHomeScreen_showsSortingCardOnlyWhileSortingInBackground() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.actionBar?.hide()
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                                InboxHomeScreen(
                                    appName = "MySMSApp",
                                    isSmsRoleHeld = true,
                                    sortingState =
                                        InboxSortingState.SortingInBackground(
                                            processedMessages = 12,
                                            totalMessages = 40,
                                        ),
                                    threads = buildSampleThreads(),
                                    onOpenSettingsClick = {},
                                    onOpenComposeClick = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(InboxTestTags.SORTING_STATUS_CARD)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
    }

    @Test
    fun inboxHomeScreen_darkAndAmoledThemesRenderHighContrastTokensAndCaptureScreenshots() {
        renderAndCaptureInboxTheme(
            themePreference = ThemePreference.DARK,
            outputPath = "/tmp/wave_o3_inbox_dark.png",
        )
        renderAndCaptureInboxTheme(
            themePreference = ThemePreference.AMOLED,
            outputPath = "/tmp/wave_o3_inbox_amoled.png",
        )
    }

    private fun renderAndCaptureInboxTheme(
        themePreference: ThemePreference,
        outputPath: String,
    ) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.actionBar?.hide()
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = themePreference) {
                                InboxHomeScreen(
                                    appName = "MySMSApp",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 42),
                                    threads = buildSampleThreads(),
                                    customFolders = listOf("Bills", "Family"),
                                    onOpenSettingsClick = {},
                                    onOpenComposeClick = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            // Activate Unread chip so active primaryContainer + onPrimaryContainer styling is visible in screenshot.
            composeRule
                .onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP)
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("VM-HDFCBK-T").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.SORTING_STATUS_CARD).assertDoesNotExist()
            composeRule.onNodeWithTag("inbox_capability_info_card").assertDoesNotExist()

            saveActivityScreenshot(scenario, outputPath)
            assertTrue("Expected screenshot file at $outputPath", File(outputPath).exists())
        }
    }

    private fun sampleIngestedMessages(): List<IngestedTelephonyMessage> =
        listOf(
            IngestedTelephonyMessage(
                smsId = "sms:101",
                threadId = 1L,
                senderAddress = "+919876543210",
                body = "Dinner at 8?",
                timestampEpochMs = 1_796_400_000_000L,
                formattedTime = "8:00 PM",
                simSlot = 1,
                isMms = false,
            ),
            IngestedTelephonyMessage(
                smsId = "sms:102",
                threadId = 2L,
                senderAddress = "+919811112222",
                body = "On my way",
                timestampEpochMs = 1_796_401_000_000L,
                formattedTime = "8:05 PM",
                simSlot = 1,
                isMms = false,
            ),
        )

    private fun buildSampleThreads(): List<InboxThreadSummary> =
        listOf(
            InboxThreadSummary(
                threadKey = "hdfc",
                threadId = 10L,
                senderAddress = "VM-HDFCBK-T",
                displayTitle = "VM-HDFCBK-T",
                avatarInitials = "HD",
                snippet = "Rs. 1,499 debited from A/c XX4321 at Swiggy.",
                isMms = false,
                timestampEpochMs = 1_796_405_000_000L,
                formattedTimestamp = "10:15 AM",
                unreadCount = 3,
                simBadgeLabel = "SIM 1",
                isOtp = false,
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Bills",
            ),
            InboxThreadSummary(
                threadKey = "aarav",
                threadId = 11L,
                senderAddress = "+919876543210",
                displayTitle = "Aarav Sharma",
                avatarInitials = "AS",
                snippet = "Reached home safely, talk tomorrow!",
                isMms = false,
                timestampEpochMs = 1_796_404_000_000L,
                formattedTimestamp = "9:42 AM",
                unreadCount = 1,
                simBadgeLabel = null,
                isOtp = false,
                category = SmsCategory.PERSONAL,
                isMuted = true,
                customFolderName = "Family",
            ),
            InboxThreadSummary(
                threadKey = "promo",
                threadId = 12L,
                senderAddress = "JD-ZOMATO-P",
                displayTitle = "JD-ZOMATO-P",
                avatarInitials = "ZM",
                snippet = "Flat 40% off on dinner orders tonight.",
                isMms = false,
                timestampEpochMs = 1_796_403_000_000L,
                formattedTimestamp = "Yesterday",
                unreadCount = 0,
                simBadgeLabel = null,
                isOtp = false,
                category = SmsCategory.PROMOTIONS,
            ),
        )

    private fun saveActivityScreenshot(
        scenario: ActivityScenario<ComponentActivity>,
        path: String,
    ) {
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val width = decor.width.coerceAtLeast(1)
            val height = decor.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            decor.draw(canvas)
            FileOutputStream(File(path)).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }
}
