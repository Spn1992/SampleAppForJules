package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.telephony.PhoneNumberUtils
import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ1AppStarredA11yMmsTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val componentActivityInfo =
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
        shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
    }

    @Test
    fun inboxHomeScreen_starredTabFiltersMessageAndThreadStarsComposesUnreadAndNavigates() {
        val threads = sampleThreadsForStarredTab()
        val starredIndex =
            StarredMessageThreadIndex(
                threadIds = setOf(11L),
                fallbackAddresses = setOf("+919876543210"),
            )
        var openedThreadKey: String? = null

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 3),
                                    onOpenSettingsClick = {},
                                    threads = threads,
                                    starredMessageIndex = starredIndex,
                                    defaultInboxTab = InboxFilterTab.STARRED,
                                    onOpenThreadClick = { openedThreadKey = it.threadKey },
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            // Both thread-starred ("HDFC Bank") and message-starred ("Aarav Sharma") are visible; unstarred promo is hidden.
            composeRule.onNodeWithText("HDFC Bank").assertIsDisplayed()
            composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
            composeRule.onNodeWithText("Zomato Deals").assertDoesNotExist()

            // Toggling Unread chip keeps only unread starred thread ("HDFC Bank").
            composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("HDFC Bank").assertIsDisplayed()
            composeRule.onNodeWithText("Aarav Sharma").assertDoesNotExist()

            // Clicking the starred thread navigates to conversation.
            composeRule.onNodeWithText("HDFC Bank").performClick()
            composeRule.waitForIdle()
            assertEquals("hdfc", openedThreadKey)
        }
    }

    @Test
    fun passbookPinGateOverlay_rendersFinanceLocalizedPinStringsFromComposeResources() {
        val financeAuth = FinanceAuthSessionManager()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            val scope = rememberCoroutineScope()
                            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                                PassbookPinGateOverlay(
                                    activeMode = PassbookAuthMode.UNLOCK,
                                    isFinancePinConfigured = true,
                                    passbookThrottleSeconds = 0L,
                                    passbookPinError = null,
                                    isVerifyingPassbookPin = false,
                                    authScope = scope,
                                    financeAuthSessionManager = financeAuth,
                                    passbookViewModel = null,
                                    onDismiss = {},
                                    onLaunchBiometric = {},
                                    onVerifyingChanged = {},
                                    onAuthSucceeded = {},
                                    onPinError = {},
                                    onThrottleUpdated = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText(context.getString(R.string.finance_pin_title_enter)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.finance_pin_forgot_cta)).assertIsDisplayed()
        }
    }

    @Test
    fun inboxHomeScreen_starredTabEmptyStateShowsCtaAndReturnsToAllMessages() {
        val unstarredOnly =
            listOf(
                InboxThreadSummary(
                    threadKey = "promo",
                    threadId = 12L,
                    senderAddress = "JD-ZOMATO-P",
                    displayTitle = "Zomato Deals",
                    avatarInitials = "ZD",
                    snippet = "Flat 40% off tonight.",
                    isMms = false,
                    timestampEpochMs = 1_796_403_000_000L,
                    formattedTimestamp = "Yesterday",
                    unreadCount = 0,
                    simBadgeLabel = null,
                    isOtp = false,
                    category = SmsCategory.PROMOTIONS,
                ),
            )

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                                    onOpenSettingsClick = {},
                                    threads = unstarredOnly,
                                    starredMessageIndex = StarredMessageThreadIndex.Empty,
                                    defaultInboxTab = InboxFilterTab.STARRED,
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("No conversations in Starred").assertIsDisplayed()
            composeRule.onNodeWithText("View All Messages").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Zomato Deals").assertIsDisplayed()
        }
    }

    @Test
    fun preLockVaultPinGateOverlay_blocksDismissWhileBusyAndEnablesFlagSecure() {
        var dismissedCount = 0

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.DARK) {
                                PreLockVaultPinGateOverlay(
                                    errorMessage = null,
                                    isBusy = true,
                                    onDismiss = { dismissedCount += 1 },
                                    onRequestBiometricUnlock = {},
                                    onConfirmNewPin = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("pre_lock_vault_pin_gate_overlay").assertIsDisplayed()
            scenario.onActivity { activity ->
                assertTrue(FlagSecureWindowController.isFlagSecureActive(activity.window))
            }

            composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
            composeRule.waitForIdle()
            assertEquals(0, dismissedCount)
        }
    }

    @Test
    fun passbookPinGateOverlay_rendersInModalWithFlagSecureAndGuardsBusyDismiss() {
        var dismissCount = 0
        val financeAuth = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val passbookViewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            val scope = rememberCoroutineScope()
                            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                                PassbookPinGateOverlay(
                                    activeMode = PassbookAuthMode.UNLOCK,
                                    isFinancePinConfigured = true,
                                    passbookThrottleSeconds = 0L,
                                    passbookPinError = null,
                                    isVerifyingPassbookPin = true,
                                    authScope = scope,
                                    financeAuthSessionManager = financeAuth,
                                    passbookViewModel = passbookViewModel,
                                    onDismiss = { dismissCount += 1 },
                                    onLaunchBiometric = {},
                                    onVerifyingChanged = {},
                                    onAuthSucceeded = {},
                                    onPinError = {},
                                    onThrottleUpdated = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("passbook_vault_pin_gate_overlay").assertIsDisplayed()
            scenario.onActivity { activity ->
                assertTrue(FlagSecureWindowController.isFlagSecureActive(activity.window))
            }

            // Busy state must block dismissal via close button.
            composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
            composeRule.waitForIdle()
            assertEquals(0, dismissCount)
        }
    }

    @Test
    fun findExistingOneToOneThreadId_excludesCurrentGroupAndMultiRecipientThreads() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val threads = sampleGroupAndDirectThreads()
                assertEquals(
                    77L,
                    findExistingOneToOneThreadId(
                        participantAddress = "+919876543210",
                        excludeThreadId = 50L,
                        cachedThreads = threads,
                        boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    ),
                )
                assertNull(
                    findExistingOneToOneThreadId(
                        participantAddress = "+919811112222",
                        excludeThreadId = 50L,
                        cachedThreads = threads,
                        boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    ),
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun findExistingOneToOneThreadId_ignoresGroupMmsCachedThreadsWithSingleFromAddress() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val groupMmsWithSingleFrom =
                    listOf(
                        InboxThreadSummary(
                            threadKey = "group_mms_88",
                            threadId = 88L,
                            senderAddress = "+919822223333",
                            displayTitle = "Weekend Trip",
                            avatarInitials = "WT",
                            snippet = "Photo",
                            isMms = true,
                            timestampEpochMs = 1_796_405_000_000L,
                            formattedTimestamp = "8:00 PM",
                            unreadCount = 0,
                            simBadgeLabel = null,
                            isOtp = false,
                            category = SmsCategory.PERSONAL,
                        ),
                    )
                // Must NOT match the Group MMS cached thread even though senderAddress is a single number.
                assertNull(
                    findExistingOneToOneThreadId(
                        participantAddress = "+919822223333",
                        excludeThreadId = 50L,
                        cachedThreads = groupMmsWithSingleFrom,
                        boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    ),
                )

                // Falls through to BoundedMessageQueryDao for an actual 1:1 thread.
                db.vaultTrashDao().insertMessageMeta(
                    testMetaEntity(
                        threadId = 91L,
                        address = "+919822223333",
                        providerMessageId = 901L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_796_405_500_000L,
                    ),
                )
                assertEquals(
                    91L,
                    findExistingOneToOneThreadId(
                        participantAddress = "+919822223333",
                        excludeThreadId = 50L,
                        cachedThreads = groupMmsWithSingleFrom,
                        boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    ),
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun findExistingOneToOneThreadId_matchesInternationalTrunkShortcodesAndExcludesMultiRecipients() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val threads =
                    listOf(
                        singleThreadSummary(threadId = 101L, senderAddress = "+919876543210,+919811112222"),
                        singleThreadSummary(threadId = 102L, senderAddress = "+919876543210;+919811112222"),
                        singleThreadSummary(threadId = 103L, senderAddress = "09876543210"),
                        singleThreadSummary(threadId = 104L, senderAddress = "+1 (650) 555-1234"),
                        singleThreadSummary(threadId = 105L, senderAddress = "+919876541909"),
                        singleThreadSummary(threadId = 106L, senderAddress = "1909"),
                        singleThreadSummary(threadId = 107L, senderAddress = "5676789"),
                    )
                val dao = db.boundedMessageQueryDao()

                assertEquals(103L, findExistingOneToOneThreadId("+91 98765-43210", 50L, threads, dao))
                assertEquals(103L, findExistingOneToOneThreadId("00919876543210", 50L, threads, dao))
                assertEquals(104L, findExistingOneToOneThreadId("6505551234", 50L, threads, dao))

                // Shortcode 1909 delegates suffix collision on +919876541909 to PhoneNumberUtils.compare and matches 106L.
                var shortcodeComparatorCalls = 0
                val matchedShortcode =
                    findExistingOneToOneThreadId("1909", 50L, threads, dao) { candidate, target ->
                        shortcodeComparatorCalls++
                        PhoneNumberUtils.compare(candidate, target)
                    }
                assertEquals(106L, matchedShortcode)
                assertEquals(1, shortcodeComparatorCalls)

                // Shortcode 1909 must never falsely match longer number +919876541909 when 106L is absent.
                assertNull(findExistingOneToOneThreadId("1909", 50L, listOf(threads[4]), dao))
                assertEquals(107L, findExistingOneToOneThreadId("5676789", 50L, threads, dao))
            } finally {
                db.close()
            }
        }

    @Test
    fun findExistingOneToOneThreadId_matchesAlphanumericAndEmailWithoutPhoneComparator() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val threads =
                    listOf(
                        singleThreadSummary(threadId = 201L, senderAddress = "+919876543210"),
                        singleThreadSummary(threadId = 202L, senderAddress = "vm  hdfcbk-t"),
                        singleThreadSummary(threadId = 203L, senderAddress = "\u200Ealerts@example.com"),
                    )
                val dao = db.boundedMessageQueryDao()
                var comparatorCalls = 0
                val countingComparator: (String, String) -> Boolean = { candidate, target ->
                    comparatorCalls++
                    PhoneNumberUtils.compare(candidate, target)
                }

                assertEquals(202L, findExistingOneToOneThreadId("VM  HDFCBK-T", 50L, threads, dao, countingComparator))
                assertEquals(202L, findExistingOneToOneThreadId("VM HDFCBK-T", 50L, threads, dao, countingComparator))
                assertEquals(203L, findExistingOneToOneThreadId("ALERTS@EXAMPLE.COM", 50L, threads, dao, countingComparator))
                assertNull(findExistingOneToOneThreadId("JD-UNKNOWN-P", 50L, threads, dao, countingComparator))
                assertEquals(0, comparatorCalls)
            } finally {
                db.close()
            }
        }

    @Test
    fun findExistingOneToOneThreadId_delegatesNonAsciiDigitsAndDialableSymbolsToComparator() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val threads =
                    listOf(
                        singleThreadSummary(
                            threadId = 301L,
                            senderAddress = "\u0669\u0668\u0667\u0666\u0665\u0664\u0663\u0662\u0661\u0660",
                        ),
                        singleThreadSummary(threadId = 302L, senderAddress = "*123#"),
                        singleThreadSummary(threadId = 303L, senderAddress = "#31#+919876543210"),
                    )
                val dao = db.boundedMessageQueryDao()
                val seenCandidates = mutableListOf<String>()

                val result =
                    findExistingOneToOneThreadId("+919876543210", 50L, threads, dao) { candidate, target ->
                        seenCandidates += candidate
                        candidate == "#31#+919876543210" && target == "+919876543210"
                    }

                assertEquals(303L, result)
                assertEquals(
                    listOf(
                        "\u0669\u0668\u0667\u0666\u0665\u0664\u0663\u0662\u0661\u0660",
                        "*123#",
                        "#31#+919876543210",
                    ),
                    seenCandidates,
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun findExistingOneToOneThreadId_prefiltersFiveThousandCachedThreadsWithMinimalComparatorCalls() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val cachedThreads = largeInboxCachedThreads(nonMatchingCount = 4_999, matchingThreadId = 9_999L)
                val dao = db.boundedMessageQueryDao()
                var comparatorCalls = 0
                val targetAddress = "+91 98765-43210"

                val startNanos = System.nanoTime()
                val matchedId =
                    findExistingOneToOneThreadId(targetAddress, 50L, cachedThreads, dao) { candidate, target ->
                        comparatorCalls++
                        PhoneNumberUtils.compare(candidate, target)
                    }
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

                assertEquals(9_999L, matchedId)
                assertEquals(
                    "Expected only the single matching candidate to invoke PhoneNumberUtils.compare out of 5,000 threads",
                    1,
                    comparatorCalls,
                )
                assertTrue("Expected fast pre-filtered lookup (< 1000ms), took ${elapsedMs}ms", elapsedMs < 1_000.0)
            } finally {
                db.close()
            }
        }

    @Test
    fun parseCanonicalProviderMessageId_handlesSmsMmsAndRejectsInvalid() {
        assertEquals(MessageProtocol.SMS to 42L, parseCanonicalProviderMessageId("sms:42"))
        assertEquals(MessageProtocol.MMS to 99L, parseCanonicalProviderMessageId("mms:99"))
        assertNull(parseCanonicalProviderMessageId("sms:0"))
        assertNull(parseCanonicalProviderMessageId("invalid:12"))
        assertNull(parseCanonicalProviderMessageId("sms:abc"))
    }

    @Test
    fun inboxHomeScreen_capturesContrastScreenshotsAcrossLightDarkAndAmoledThemes() {
        val tempDir = createTempDirectory("wave_q1_inbox_contrast").toFile()
        try {
            captureInboxScreenshot(ThemePreference.LIGHT, File(tempDir, "wave_q1_inbox_light.png").absolutePath)
            captureInboxScreenshot(ThemePreference.DARK, File(tempDir, "wave_q1_inbox_dark.png").absolutePath)
            captureInboxScreenshot(ThemePreference.AMOLED, File(tempDir, "wave_q1_inbox_amoled.png").absolutePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun captureInboxScreenshot(
        themePreference: ThemePreference,
        outputPath: String,
    ) {
        val threads = sampleThreadsForStarredTab()
        val starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L))

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.actionBar?.hide()
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = themePreference) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 3),
                                    onOpenSettingsClick = {},
                                    threads = threads,
                                    starredMessageIndex = starredIndex,
                                    defaultInboxTab = InboxFilterTab.ALL_MESSAGES,
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("HDFC Bank").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().assertIsDisplayed()

            saveActivityScreenshot(scenario, outputPath)
            assertTrue("Expected screenshot at $outputPath", File(outputPath).exists())
            assertFalse("Expected non-empty screenshot at $outputPath", File(outputPath).length() == 0L)
        }
    }

    private fun buildInMemoryDatabase(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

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

private fun sampleThreadsForStarredTab(): List<InboxThreadSummary> =
    listOf(
        InboxThreadSummary(
            threadKey = "hdfc",
            threadId = 10L,
            senderAddress = "VM-HDFCBK-T",
            displayTitle = "HDFC Bank",
            avatarInitials = "HB",
            snippet = "Rs. 1,499 debited from A/c XX4321 at Swiggy.",
            isMms = false,
            timestampEpochMs = 1_796_405_000_000L,
            formattedTimestamp = "10:15 AM",
            unreadCount = 2,
            simBadgeLabel = "SIM 1",
            isOtp = false,
            category = SmsCategory.TRANSACTIONS,
            isStarred = true,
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
            unreadCount = 0,
            simBadgeLabel = null,
            isOtp = false,
            category = SmsCategory.PERSONAL,
            isStarred = false,
        ),
        InboxThreadSummary(
            threadKey = "promo",
            threadId = 12L,
            senderAddress = "JD-ZOMATO-P",
            displayTitle = "Zomato Deals",
            avatarInitials = "ZD",
            snippet = "Flat 40% off on dinner orders tonight.",
            isMms = false,
            timestampEpochMs = 1_796_403_000_000L,
            formattedTimestamp = "Yesterday",
            unreadCount = 0,
            simBadgeLabel = null,
            isOtp = false,
            category = SmsCategory.PROMOTIONS,
            isStarred = false,
        ),
    )

private fun testMetaEntity(
    threadId: Long,
    address: String,
    providerMessageId: Long?,
    storageState: MessageStorageState,
    timestampMillis: Long,
): MessageMetaEntity =
    MessageMetaEntity(
        threadId = threadId,
        address = address,
        protocol = MessageProtocol.SMS,
        providerMessageId = providerMessageId,
        storageState = storageState,
        timestampMillis = timestampMillis,
        isRead = false,
        displayTitle = address,
        previewSummary = "Test message ${providerMessageId ?: "trashed"}",
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
    )

private fun sampleGroupAndDirectThreads(): List<InboxThreadSummary> =
    listOf(
        InboxThreadSummary(
            threadKey = "group_50",
            threadId = 50L,
            senderAddress = "+919876543210,+919811112222",
            displayTitle = "Family Group",
            avatarInitials = "FG",
            snippet = "See you at 7",
            isMms = true,
            timestampEpochMs = 1_796_405_000_000L,
            formattedTimestamp = "7:00 PM",
            unreadCount = 0,
            simBadgeLabel = null,
            isOtp = false,
            category = SmsCategory.PERSONAL,
        ),
        InboxThreadSummary(
            threadKey = "direct_77",
            threadId = 77L,
            senderAddress = "+919876543210",
            displayTitle = "Aarav Sharma",
            avatarInitials = "AS",
            snippet = "Direct message",
            isMms = false,
            timestampEpochMs = 1_796_404_000_000L,
            formattedTimestamp = "6:30 PM",
            unreadCount = 0,
            simBadgeLabel = null,
            isOtp = false,
            category = SmsCategory.PERSONAL,
        ),
    )

private fun singleThreadSummary(
    threadId: Long,
    senderAddress: String,
    isMms: Boolean = false,
): InboxThreadSummary =
    InboxThreadSummary(
        threadKey = "thread_$threadId",
        threadId = threadId,
        senderAddress = senderAddress,
        displayTitle = senderAddress,
        avatarInitials = "TS",
        snippet = "Message",
        isMms = isMms,
        timestampEpochMs = 1_796_404_000_000L,
        formattedTimestamp = "6:30 PM",
        unreadCount = 0,
        simBadgeLabel = null,
        isOtp = false,
        category = SmsCategory.PERSONAL,
    )

private fun largeInboxCachedThreads(
    nonMatchingCount: Int,
    matchingThreadId: Long,
): List<InboxThreadSummary> =
    buildList(nonMatchingCount + 1) {
        for (i in 0 until nonMatchingCount) {
            val subscriber = 700_000_0000L + i
            add(
                singleThreadSummary(
                    threadId = 1_000L + i,
                    senderAddress = "+91$subscriber",
                ),
            )
        }
        add(
            singleThreadSummary(
                threadId = matchingThreadId,
                senderAddress = "09876543210",
            ),
        )
    }
