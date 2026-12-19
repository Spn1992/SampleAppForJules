package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import com.mysmsapp.privatesms.feature.settings.SwipeActionUiOption
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAt4InboxTriageUiTest {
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
    fun `resolveEffectiveSwipeAction maps OFF and PIN overrides and falls back to base action`() {
        assertEquals(
            InboxSwipeAction.OFF,
            resolveEffectiveSwipeAction(
                baseAction = InboxSwipeAction.ARCHIVE,
                overrideOption = SwipeActionUiOption.OFF,
            ),
        )
        assertEquals(
            InboxSwipeAction.PIN,
            resolveEffectiveSwipeAction(
                baseAction = InboxSwipeAction.MARK_READ_UNREAD,
                overrideOption = SwipeActionUiOption.PIN,
            ),
        )
        assertEquals(
            InboxSwipeAction.ARCHIVE,
            resolveEffectiveSwipeAction(
                baseAction = InboxSwipeAction.ARCHIVE,
                overrideOption = null,
            ),
        )
    }

    @Test
    fun `swipe OFF disables swipe gestures and swipe PIN triggers pin callback`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:401",
                threadId = 401L,
                senderAddress = "+919820144120",
                displayTitle = "Maa",
                avatarInitials = "M",
                snippet = "Call me when free",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "2m",
                unreadCount = 1,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )
        val triggered = mutableListOf<InboxSwipeAction>()

        composeRule.setContent {
            MySmsTheme {
                InboxSwipeableThreadRow(
                    thread = thread,
                    leftSwipeAction = InboxSwipeAction.OFF,
                    rightSwipeAction = InboxSwipeAction.PIN,
                    isSmsRoleHeld = true,
                    isSelectionMode = false,
                    onTriggerSwipeAction = { _, action -> triggered += action },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("swipe_off_pin_row"),
                    ) {
                        Text(thread.displayTitle)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Left swipe is OFF -> must NOT fire callback
        composeRule.onNodeWithTag("swipe_off_pin_row").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertTrue("Left swipe OFF must not trigger any action", triggered.isEmpty())

        // Right swipe is PIN -> must trigger PIN
        composeRule.onNodeWithTag("swipe_off_pin_row").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(listOf(InboxSwipeAction.PIN), triggered)
    }

    @Test
    @Suppress("LongMethod")
    fun `mark-all-read, per-thread overflow menu, draft badge, archived entry, and screenshot capture`() {
        val now = 1_765_500_000_000L
        val sampleThreads =
            listOf(
                InboxThreadSummary(
                    threadKey = "thread:501",
                    threadId = 501L,
                    senderAddress = "+919820144120",
                    displayTitle = "Maa",
                    avatarInitials = "M",
                    snippet = "Did you reach home safely?",
                    timestampEpochMs = now - 60_000L,
                    formattedTimestamp = "1m",
                    unreadCount = 2,
                    isMms = false,
                    category = SmsCategory.PERSONAL,
                    isPinned = true,
                    pinnedAtMillis = now,
                    draftPreview = "Just reached, calling you in 5 mins",
                    hasDraft = true,
                ),
                InboxThreadSummary(
                    threadKey = "thread:502",
                    threadId = 502L,
                    senderAddress = "AD-HDFCBK-T",
                    displayTitle = "HDFC Bank",
                    avatarInitials = "HB",
                    snippet = "Rs. 2,400.00 debited from A/c XX4821",
                    timestampEpochMs = now - 30_000L,
                    formattedTimestamp = "Just now",
                    unreadCount = 1,
                    isMms = false,
                    category = SmsCategory.TRANSACTIONS,
                ),
                InboxThreadSummary(
                    threadKey = "thread:503",
                    threadId = 503L,
                    senderAddress = "JD-OFFERS-P",
                    displayTitle = "Myntra Offers",
                    avatarInitials = "MO",
                    snippet = "Flat 50% off ends tonight",
                    timestampEpochMs = now - 10_000L,
                    formattedTimestamp = "Just now",
                    unreadCount = 0,
                    isMms = false,
                    category = SmsCategory.PROMOTIONS,
                    isArchived = true,
                ),
            )

        var markAllReadCount = 0
        var pinnedKeys = emptyList<String>()
        var archivedKeys = emptyList<String>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = sampleThreads,
                    onOpenSettingsClick = {},
                    leftSwipeAction = InboxSwipeAction.OFF,
                    rightSwipeAction = InboxSwipeAction.PIN,
                    onMarkAllRead = { unread -> markAllReadCount = unread.size },
                    onTogglePinThreads = { targets, _ -> pinnedKeys = targets.map { it.threadKey } },
                    onToggleArchiveThreads = { targets, _ -> archivedKeys = targets.map { it.threadKey } },
                )
            }
        }
        composeRule.waitForIdle()

        // Draft badge + styled draft preview render on thread:501
        composeRule.onNodeWithTag(InboxTestTags.draftBadge("thread:501"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.draftPreview("thread:501"), useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText("Just reached, calling you in 5 mins", useUnmergedTree = true)
            .assertIsDisplayed()

        // Archived badge renders on thread:503 and duplicate Archived chats entry is removed
        composeRule.onNodeWithTag(InboxTestTags.archivedBadge("thread:503"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.ARCHIVED_CHATS_ENTRY).assertDoesNotExist()

        // One-tap Mark all as read button is visible and enabled
        composeRule.onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON).assertIsDisplayed().assertIsEnabled()

        // TalkBack customActions omits OFF and includes Pin/Unpin
        val rowSemantics = composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:502")).fetchSemanticsNode()
        val actionLabels = rowSemantics.config[SemanticsActions.CustomActions].map { it.label }
        assertTrue("Expected Pin in TalkBack custom actions, got $actionLabels", actionLabels.any { it.contains("Pin") })
        assertFalse("OFF must not appear in TalkBack custom actions", actionLabels.any { it.equals("Off", ignoreCase = true) })

        // Tap Mark all as read
        composeRule.onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, markAllReadCount)

        // Open per-thread overflow menu on thread:502 and tap Pin
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:502")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:502", "pin")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("thread:502"), pinnedKeys)

        // Open per-thread overflow menu on thread:502 and tap Archive
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:502")).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(InboxTestTags.threadOverflowAction("thread:502", "archive"))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("thread:502"), archivedKeys)

        // Tap Archived filter chip -> switches to ARCHIVED tab and shows only thread:503
        composeRule
            .onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ARCHIVED))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:503")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:501")).assertDoesNotExist()
    }

    @Test
    fun `mark-all-read button is disabled when default SMS role is not held`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:601",
                threadId = 601L,
                senderAddress = "+919820144120",
                displayTitle = "Maa",
                avatarInitials = "M",
                snippet = "Hello",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "1m",
                unreadCount = 1,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.UpToDate(1),
                    threads = listOf(thread),
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON).assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    @Suppress("LongMethod")
    fun `SqlCipherTelephonySmsBatchIngestor auto-unarchives archived thread on newer message`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            val scopedRepo = ScopedInboxRepository(database = db, passbookRepository = passbookRepo)
            val archivedAtMs = 1_765_500_000_000L
            runBlocking {
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:777",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
            }

            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = scopedRepo,
                    offlinePassbookRepository = passbookRepo,
                    clockMillis = { archivedAtMs + 120_000L },
                    threadTriageStateDao = db.threadTriageStateDao(),
                )

            // Older message must keep thread archived
            runBlocking {
                ingestor.ingestBatch(
                    listOf(
                        IngestedTelephonyMessage(
                            smsId = "sms-777-old",
                            threadId = 777L,
                            senderAddress = "+919820144120",
                            body = "Older message",
                            timestampEpochMs = archivedAtMs - 10_000L,
                            formattedTime = "10:00",
                            isMms = false,
                            simSlot = 1,
                        ),
                    ),
                )
            }
            assertTrue(
                "Ingesting an older message must keep thread archived",
                runBlocking { db.threadTriageStateDao().getByThreadKey("thread:777")?.isArchived == true },
            )

            // Newer message must auto-unarchive thread
            runBlocking {
                ingestor.ingestBatch(
                    listOf(
                        IngestedTelephonyMessage(
                            smsId = "sms-777-new",
                            threadId = 777L,
                            senderAddress = "+919820144120",
                            body = "Brand new message",
                            timestampEpochMs = archivedAtMs + 30_000L,
                            formattedTime = "10:01",
                            isMms = false,
                            simSlot = 1,
                        ),
                    ),
                )
            }
            assertFalse(
                "Ingesting a newer message must auto-unarchive the thread",
                runBlocking { db.threadTriageStateDao().getByThreadKey("thread:777")?.isArchived == true },
            )
        } finally {
            db.close()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `mergeThreadDraftPreviews merges provider drafts, reflects cleared drafts, and falls back on blank provider draft`() {
        val threadWithProviderDraft =
            InboxThreadSummary(
                threadKey = "thread:801",
                threadId = 801L,
                senderAddress = "+919820144120",
                displayTitle = "Maa",
                avatarInitials = "M",
                snippet = "Reached?",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "1m",
                unreadCount = 0,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )
        val threadWithBlankProviderDraft =
            InboxThreadSummary(
                threadKey = "thread:802",
                threadId = 802L,
                senderAddress = "+919820144121",
                displayTitle = "Dad",
                avatarInitials = "D",
                snippet = "Call me",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "2m",
                unreadCount = 0,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )
        val draftsByKey =
            mapOf(
                "thread:801" to
                    ThreadDraftSummary(
                        threadKey = "thread:801",
                        threadId = 801L,
                        senderAddress = "+919820144120",
                        draftBody = "  On my way!  ",
                        timestampEpochMs = 1_765_500_010_000L,
                        draftRowId = 1L,
                    ),
                "thread:802" to
                    ThreadDraftSummary(
                        threadKey = "thread:802",
                        threadId = 802L,
                        senderAddress = "+919820144121",
                        draftBody = "   ",
                        timestampEpochMs = 1_765_500_010_000L,
                        draftRowId = 2L,
                    ),
            )
        val fallbackDrafts = mapOf("reply_draft:thread:802" to "Fallback draft text")

        val merged =
            mergeThreadDraftPreviews(
                threads = listOf(threadWithProviderDraft, threadWithBlankProviderDraft),
                draftsByThreadKey = draftsByKey,
                fallbackDraftsByKey = fallbackDrafts,
            )

        assertTrue(merged[0].hasDraft)
        assertEquals("On my way!", merged[0].draftPreview)
        assertTrue(
            "Whitespace-only provider draft must fall back to AppMetadata fallback draft",
            merged[1].hasDraft,
        )
        assertEquals("Fallback draft text", merged[1].draftPreview)

        // When draftsByThreadKey is cleared, re-merging must clear the draft state immediately
        val cleared =
            mergeThreadDraftPreviews(
                threads = listOf(threadWithProviderDraft),
                draftsByThreadKey = emptyMap(),
                fallbackDraftsByKey = emptyMap(),
            )
        assertFalse(cleared[0].hasDraft)
        assertEquals(null, cleared[0].draftPreview)
    }

    @Test
    @Suppress("LongMethod")
    fun `SqlCipherTelephonySmsBatchIngestor auto-unarchives sender-keyed threads with normalized keys`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            val scopedRepo = ScopedInboxRepository(database = db, passbookRepository = passbookRepo)
            val archivedAtMs = 1_765_500_000_000L
            runBlocking {
                // BackgroundInboxSorter grouping format (10-digit phone)
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "sender:9820144120",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
                // TelephonyCustodyHandlers canonical E.164 format
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "sender:+919820144121",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
                // Alphanumeric uppercase format
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "sender:VM-HDFCBK-T",
                        isArchived = true,
                        updatedAtMillis = archivedAtMs,
                    ),
                )
            }

            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = scopedRepo,
                    offlinePassbookRepository = passbookRepo,
                    clockMillis = { archivedAtMs + 120_000L },
                    threadTriageStateDao = db.threadTriageStateDao(),
                )

            runBlocking {
                ingestor.ingestBatch(
                    listOf(
                        IngestedTelephonyMessage(
                            smsId = "sms-sender-1",
                            threadId = 0L,
                            senderAddress = "+91 98201-44120",
                            body = "New message 1",
                            timestampEpochMs = archivedAtMs + 30_000L,
                            formattedTime = "10:01",
                            isMms = false,
                            simSlot = 1,
                        ),
                        IngestedTelephonyMessage(
                            smsId = "sms-sender-2",
                            threadId = 0L,
                            senderAddress = "09820144121",
                            body = "New message 2",
                            timestampEpochMs = archivedAtMs + 30_000L,
                            formattedTime = "10:02",
                            isMms = false,
                            simSlot = 1,
                        ),
                        IngestedTelephonyMessage(
                            smsId = "sms-sender-3",
                            threadId = 0L,
                            senderAddress = "vm-hdfcbk-t",
                            body = "New message 3",
                            timestampEpochMs = archivedAtMs + 30_000L,
                            formattedTime = "10:03",
                            isMms = false,
                            simSlot = 1,
                        ),
                    ),
                )
            }

            assertFalse(
                "10-digit grouping sender key must auto-unarchive",
                runBlocking { db.threadTriageStateDao().getByThreadKey("sender:9820144120")?.isArchived == true },
            )
            assertFalse(
                "E.164 canonical sender key must auto-unarchive",
                runBlocking { db.threadTriageStateDao().getByThreadKey("sender:+919820144121")?.isArchived == true },
            )
            assertFalse(
                "Uppercase TRAI sender key must auto-unarchive",
                runBlocking { db.threadTriageStateDao().getByThreadKey("sender:VM-HDFCBK-T")?.isArchived == true },
            )
        } finally {
            db.close()
        }
    }
}
