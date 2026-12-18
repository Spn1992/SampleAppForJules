package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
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
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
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
import java.io.File
import java.io.FileOutputStream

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

        // Archived badge renders on thread:503 and Archived chats entry is visible
        composeRule.onNodeWithTag(InboxTestTags.archivedBadge("thread:503"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.ARCHIVED_CHATS_ENTRY).assertIsDisplayed()

        // One-tap Mark all as read button is visible and enabled
        composeRule.onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON).assertIsDisplayed().assertIsEnabled()

        // TalkBack customActions omits OFF and includes Pin/Unpin
        val rowSemantics = composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:502")).fetchSemanticsNode()
        val actionLabels = rowSemantics.config[SemanticsActions.CustomActions].map { it.label }
        assertTrue("Expected Pin in TalkBack custom actions, got $actionLabels", actionLabels.any { it.contains("Pin") })
        assertFalse("OFF must not appear in TalkBack custom actions", actionLabels.any { it.equals("Off", ignoreCase = true) })

        // Capture visual verification screenshot for PR
        captureActivityScreenshot("/tmp/wave_at4_inbox_triage.png")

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

        // Tap Archived chats entry -> switches to ARCHIVED tab and shows only thread:503
        composeRule.onNodeWithTag(InboxTestTags.ARCHIVED_CHATS_ENTRY).performClick()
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

    private fun captureActivityScreenshot(path: String) {
        composeRule.activityRule.scenario.onActivity { activity ->
            val root = activity.window.decorView.rootView
            if (root.width > 0 && root.height > 0) {
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                root.draw(canvas)
                FileOutputStream(File(path)).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
    }
}
