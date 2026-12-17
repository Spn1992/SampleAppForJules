package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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
    fun loadStarredMessageThreadIndex_returnsOnlyProviderBackedStarredThreadsAndUpdatesOnUnstar() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                db.vaultTrashDao().insertMessageMeta(
                    testMetaEntity(
                        threadId = 10L,
                        address = "+919876543210",
                        providerMessageId = 101L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_796_405_000_000L,
                    ),
                )
                db.vaultTrashDao().insertMessageMeta(
                    testMetaEntity(
                        threadId = 20L,
                        address = "VM-VAULT-X",
                        providerMessageId = 102L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_796_404_000_000L,
                    ),
                )
                db.vaultTrashDao().insertMessageMeta(
                    testMetaEntity(
                        threadId = 30L,
                        address = "VM-TRASH-X",
                        providerMessageId = 103L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 1_796_403_000_000L,
                    ),
                )
                db.starredMessageDao().star(StarredMessageEntity(messageId = "sms:101", starredAtEpochMillis = 1L))
                db.starredMessageDao().star(StarredMessageEntity(messageId = "sms:102", starredAtEpochMillis = 2L))
                db.starredMessageDao().star(StarredMessageEntity(messageId = "sms:103", starredAtEpochMillis = 3L))

                val index =
                    loadStarredMessageThreadIndex(
                        starredMessageDao = db.starredMessageDao(),
                        boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    )
                assertEquals(setOf(10L), index.threadIds)
                assertTrue(index.fallbackAddresses.isEmpty())

                db.starredMessageDao().unstar("sms:101")
                val afterUnstar =
                    loadStarredMessageThreadIndex(
                        starredMessageDao = db.starredMessageDao(),
                        boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    )
                assertTrue(afterUnstar.threadIds.isEmpty())
                assertTrue(afterUnstar.fallbackAddresses.isEmpty())
            } finally {
                db.close()
            }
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
            composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performClick()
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
    fun selectConversationMetaIdsForVaultTrash_prefersThreadIdOverSharedSenderAddress() {
        val metas =
            listOf(
                MessageMetaEntity(
                    messageMetaId = 1001L,
                    threadId = 42L,
                    address = "+919876543210",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = 1L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 1_000L,
                    isRead = true,
                    displayTitle = "Group Chat",
                    previewSummary = "Group thread row",
                    createdAtMillis = 1_000L,
                    updatedAtMillis = 1_000L,
                ),
                MessageMetaEntity(
                    messageMetaId = 1002L,
                    threadId = 99L,
                    address = "+919876543210",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 2L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 2_000L,
                    isRead = true,
                    displayTitle = "Aarav Sharma",
                    previewSummary = "1:1 thread row with same sender address",
                    createdAtMillis = 2_000L,
                    updatedAtMillis = 2_000L,
                ),
            )

        // When threadId > 0, only rows in threadId 42 are matched (thread 99 is untouched).
        assertEquals(
            listOf(1001L),
            selectConversationMetaIdsForVaultTrash(
                providerBackedMessages = metas,
                senderAddress = "+919876543210",
                threadId = 42L,
            ),
        )

        // When threadId <= 0, falls back to case-insensitive address match across PROVIDER_BACKED rows.
        assertEquals(
            listOf(1001L, 1002L),
            selectConversationMetaIdsForVaultTrash(
                providerBackedMessages = metas,
                senderAddress = "+919876543210",
                threadId = 0L,
            ),
        )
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
    fun resolveTrashedMetaIdsForUndo_awaitsInFlightDeferredAndFallsBackToSuppressionTombstone() =
        runBlocking {
            val db = buildInMemoryDatabase()
            try {
                val inFlight = CompletableDeferred<List<Long>>()
                val undoDeferred =
                    async {
                        resolveTrashedMetaIdsForUndo(
                            messageId = "sms:501",
                            inFlightTrashDeferred = inFlight,
                            vaultTrashDao = db.vaultTrashDao(),
                        )
                    }
                inFlight.complete(listOf(42L))
                assertEquals(listOf(42L), undoDeferred.await())

                // When moveToTrash clears providerMessageId and records suppression_tombstone, fallback resolves it.
                val trashedMetaId =
                    insertTombstonedMessageMeta(
                        db = db,
                        providerId = 502L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 1_796_406_000_000L,
                    )
                assertEquals(
                    listOf(trashedMetaId),
                    resolveTrashedMetaIdsForUndo(
                        messageId = "sms:502",
                        inFlightTrashDeferred = null,
                        vaultTrashDao = db.vaultTrashDao(),
                    ),
                )

                // Non-TRASH_OWNED tombstones (e.g. VAULT_OWNED) must not be restored by Trash Undo.
                insertTombstonedMessageMeta(
                    db = db,
                    providerId = 503L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_796_406_100_000L,
                )
                assertEquals(
                    emptyList<Long>(),
                    resolveTrashedMetaIdsForUndo(
                        messageId = "sms:503",
                        inFlightTrashDeferred = null,
                        vaultTrashDao = db.vaultTrashDao(),
                    ),
                )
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
            composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).assertIsDisplayed()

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

private suspend fun insertTombstonedMessageMeta(
    db: PrivateSmsDatabase,
    providerId: Long,
    storageState: MessageStorageState,
    timestampMillis: Long,
): Long {
    val metaId =
        db.vaultTrashDao().insertMessageMeta(
            testMetaEntity(
                threadId = 10L,
                address = "+919876543210",
                providerMessageId = null,
                storageState = storageState,
                timestampMillis = timestampMillis,
            ),
        )
    db.vaultTrashDao().upsertSuppressionTombstone(
        SuppressionTombstoneEntity(
            messageMetaId = metaId,
            protocol = MessageProtocol.SMS,
            suppressedProviderId = providerId,
            suppressedProviderUri = "content://sms/$providerId",
            envelopeFingerprint = "fp-$providerId",
            ownershipState = storageState,
            createdAtMillis = timestampMillis,
        ),
    )
    return metaId
}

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
