@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms

import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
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
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxStarredMessageListTest {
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
    fun observeStarredMessageItems_resolvesOnlyStarredProviderBackedReverseChronologicallyAndUnstarsIndividually() =
        runBlocking {
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                seedStarredMessagesDatabase(db)

                val initial = observeStarredMessageItems(db, Dispatchers.IO).first()
                assertEquals(listOf("sms:502", "mms:801", "sms:501"), initial.map { it.messageId })
                assertEquals("Gate code for Saturday is 4829#", initial.last().bodySnippet)
                assertEquals(true, initial.first().isUnread)
                assertEquals(true, initial[1].isMms)
                assertEquals(2, initial[1].mmsPhotoCount)

                // Unstarring sms:502 removes only sms:502 while keeping sms:501 in the same thread.
                db.starredMessageDao().unstar("sms:502")
                val afterUnstar = observeStarredMessageItems(db, Dispatchers.IO).first()
                assertEquals(listOf("mms:801", "sms:501"), afterUnstar.map { it.messageId })
            } finally {
                db.close()
            }
        }

    @Test
    fun inboxHomeScreen_starredTabRendersStarredMessagesJumpToMessageUnstarAndThreadFallback() {
        var starredMessages by mutableStateOf(sampleStarredMessagesForUi())
        var openedStarredItem: InboxStarredMessageItem? = null
        val unstarredIds = mutableListOf<String>()

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            launchStarredInbox(
                scenario = scenario,
                threads = sampleThreadsForStarredMessageUi(),
                starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L)),
                starredMessagesProvider = { starredMessages },
                availableSims = sampleDualSims(),
                onOpenStarredMessageClick = { openedStarredItem = it },
                onUnstarMessageClick = { item ->
                    unstarredIds += item.messageId
                    starredMessages = starredMessages.filterNot { it.messageId == item.messageId }
                },
            )
            scenario.onActivity { activity ->
                captureViewToPng(
                    view = activity.window.decorView.rootView,
                    outputFile = File("/tmp/inbox_starred_message_list.png"),
                )
            }

            assertStarredMessageRowsAndThreadFallbackDisplayed()

            composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).performClick()
            composeRule.waitForIdle()
            assertEquals("sms:501", openedStarredItem?.messageId)
            assertEquals(11L, openedStarredItem?.threadId)
            val route =
                AppRoutes.conversationRoute(
                    senderAddress = openedStarredItem!!.senderAddress,
                    threadId = openedStarredItem!!.threadId,
                    highlightSmsId = openedStarredItem!!.messageId,
                )
            assertEquals("sms:501", route.highlightSmsId)

            composeRule.onNodeWithTag(InboxTestTags.starredMessageUnstarButton("sms:502")).performClick()
            composeRule.waitForIdle()
            assertEquals(listOf("sms:502"), unstarredIds)
            composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertDoesNotExist()
            composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertIsDisplayed()

            composeRule.onNodeWithTag(InboxTestTags.simFilterChip(2)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertIsDisplayed()
            composeRule.onNodeWithText("HDFC Bank").assertIsDisplayed()
            composeRule.onNodeWithText("2 photos").assertDoesNotExist()

            composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("HDFC Bank").assertIsDisplayed()
            composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertDoesNotExist()
        }
    }

    @Test
    fun inboxHomeScreen_starredTabShowsEmptyStateWhenLastStarredMessageIsUnstarred() {
        val singleStarredMessage =
            listOf(
                InboxStarredMessageItem(
                    messageId = "sms:501",
                    threadId = 11L,
                    senderAddress = "+919876543210",
                    senderDisplayName = "Aarav Sharma",
                    bodySnippet = "Only starred message",
                    timestampEpochMs = 1_796_425_000_000L,
                    formattedTimestamp = "Mon",
                ),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            launchStarredInbox(
                scenario = scenario,
                threads = listOf(sampleThreadsForStarredMessageUi().first()),
                starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L)),
                starredMessagesProvider = { singleStarredMessage },
            )
            composeRule.onNodeWithText("Only starred message").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.starredMessageUnstarButton("sms:501")).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()
            composeRule.onNodeWithText("Only starred message").assertDoesNotExist()
        }
    }

    @Test
    fun formatStarredMessageTimestamp_matchesExpectedBucketsAcrossLocalesAndReusesCachedFormatters() {
        val zoneId = ZoneId.of("UTC")
        val nowMs = ZonedDateTime.of(2026, 12, 23, 14, 30, 45, 0, zoneId).toInstant().toEpochMilli()
        val earlierTodayMs = ZonedDateTime.of(2026, 12, 23, 9, 15, 0, 0, zoneId).toInstant().toEpochMilli()
        val yesterdayMs = ZonedDateTime.of(2026, 12, 22, 18, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val sameYearMs = ZonedDateTime.of(2026, 7, 4, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val priorYearMs = ZonedDateTime.of(2025, 11, 19, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        for (locale in listOf(Locale.US, Locale.FRANCE, Locale.JAPAN)) {
            assertEquals("", formatStarredMessageTimestamp(0L, nowMs, zoneId, locale))
            assertEquals("Now", formatStarredMessageTimestamp(nowMs - 30_000L, nowMs, zoneId, locale))
            assertEquals("15m", formatStarredMessageTimestamp(nowMs - 15 * 60_000L, nowMs, zoneId, locale))
            assertEquals(
                TelephonyTimeFormatters.formatTimeOnly(earlierTodayMs, zoneId, locale),
                formatStarredMessageTimestamp(earlierTodayMs, nowMs, zoneId, locale),
            )
            assertEquals("Yesterday", formatStarredMessageTimestamp(yesterdayMs, nowMs, zoneId, locale))
            assertEquals(
                DateTimeFormatter.ofPattern("MMM d", locale).format(Instant.ofEpochMilli(sameYearMs).atZone(zoneId)),
                formatStarredMessageTimestamp(sameYearMs, nowMs, zoneId, locale),
            )
            assertEquals(
                DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(Instant.ofEpochMilli(priorYearMs).atZone(zoneId)),
                formatStarredMessageTimestamp(priorYearMs, nowMs, zoneId, locale),
            )
            assertSame(
                StarredMessageTimeFormatters.monthDayFormatter(locale),
                StarredMessageTimeFormatters.monthDayFormatter(locale),
            )
            assertSame(
                StarredMessageTimeFormatters.monthDayYearFormatter(locale),
                StarredMessageTimeFormatters.monthDayYearFormatter(locale),
            )
        }
    }

    @Test
    fun shouldObserveStarredMessageItems_gatesOnMessagesSectionNoHighlightAndActiveStarredTab() {
        assertTrue(shouldObserveStarredMessageItems(PrimarySectionTab.MESSAGES, null, true))
        assertFalse(shouldObserveStarredMessageItems(PrimarySectionTab.MESSAGES, null, false))
        assertFalse(shouldObserveStarredMessageItems(PrimarySectionTab.MESSAGES, "sms:501", true))
        assertFalse(shouldObserveStarredMessageItems(PrimarySectionTab.FINANCE, null, true))
        assertFalse(shouldObserveStarredMessageItems(PrimarySectionTab.REMINDERS, null, true))
        assertFalse(shouldObserveStarredMessageItems(PrimarySectionTab.SEARCH, null, true))
    }

    @Test
    fun mainWorkspaceShell_gatesStarredFtsObserverWhenStarredTabIsInactive() {
        val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
        try {
            runBlocking { seedStarredMessagesDatabase(db) }
            val subscriptionCount = AtomicInteger(0)
            val emissionCount = AtomicInteger(0)
            var activeSection by mutableStateOf(PrimarySectionTab.MESSAGES)
            var lastReportedStarredActive = false

            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                launchGatedStarredWorkspace(
                    scenario = scenario,
                    db = db,
                    activeSectionProvider = { activeSection },
                    onSelectSection = { activeSection = it },
                    onStarredActiveReported = { lastReportedStarredActive = it },
                    subscriptionCount = subscriptionCount,
                    emissionCount = emissionCount,
                )
                assertFalse(lastReportedStarredActive)
                assertEquals(0, subscriptionCount.get())

                runBlocking {
                    db.vaultTrashDao().insertMessageMeta(
                        metaEntity(505L, "+14155550505", 901L, 1_796_460_000_000L, displayTitle = "Bg", previewSummary = "No wake"),
                    )
                }
                composeRule.waitForIdle()
                assertEquals(0, subscriptionCount.get())
                assertEquals(0, emissionCount.get())

                composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.STARRED)).performScrollTo().performClick()
                composeRule.waitForIdle()
                assertTrue(lastReportedStarredActive)
                composeRule.waitUntil(timeoutMillis = 5_000L) { emissionCount.get() >= 1 }
                composeRule.waitForIdle()
                assertEquals(1, subscriptionCount.get())
                composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertIsDisplayed()

                val emissionsBeforeDeactivate = emissionCount.get()
                activeSection = PrimarySectionTab.FINANCE
                composeRule.waitForIdle()
                runBlocking {
                    db.vaultTrashDao().insertMessageMeta(
                        metaEntity(506L, "+14155550506", 902L, 1_796_470_000_000L, displayTitle = "Fin", previewSummary = "No wake"),
                    )
                }
                composeRule.waitForIdle()
                assertEquals(1, subscriptionCount.get())
                assertEquals(emissionsBeforeDeactivate, emissionCount.get())
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun inboxHomeScreen_starredTabStabilizesNowEpochMsInsteadOfCallingProviderPerRow() {
        val baseNowMs = 1_796_450_000_000L
        val clockCalls = AtomicInteger(0)
        val clockProvider: () -> Long = {
            clockCalls.incrementAndGet()
            baseNowMs
        }
        var bannerMessage by mutableStateOf<String?>(null)
        val items =
            listOf(
                InboxStarredMessageItem("sms:601", 11L, "+919876543210", "Aarav Sharma", "Recent note", baseNowMs - 20_000L),
                InboxStarredMessageItem("sms:602", 12L, "+919811112222", "Priya Nair", "Five min note", baseNowMs - 5 * 60_000L),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            launchStarredInbox(
                scenario = scenario,
                threads = sampleThreadsForStarredMessageUi(),
                starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L)),
                starredMessagesProvider = { items },
                statusBannerProvider = { bannerMessage },
                nowEpochMsProvider = clockProvider,
            )
            composeRule.onNodeWithText("Now").assertIsDisplayed()
            composeRule.onNodeWithText("5m").assertIsDisplayed()
            val callsAfterInitialComposition = clockCalls.get()

            bannerMessage = "Recompose trigger"
            composeRule.waitForIdle()
            assertEquals(callsAfterInitialComposition, clockCalls.get())
        }
    }

    @Test
    fun inboxHomeScreen_starredTabUnstarShowsUndoBannerAndUndoRestoresMessageInDbAndUi() {
        val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
        try {
            runBlocking { seedStarredMessagesDatabase(db) }
            val messages =
                StarredMessageUnstarMessages(
                    unstarredMessage = context.getString(R.string.inbox_feedback_unstarred_message),
                    unstarFailedMessage = context.getString(R.string.inbox_feedback_unstar_message_failed),
                    restarFailedMessage = context.getString(R.string.inbox_feedback_restar_message_failed),
                )
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContentView(
                        ComposeView(activity).apply {
                            setContent {
                                StarredInboxDbUndoTestHost(db = db, messages = messages)
                            }
                        },
                    )
                }
                composeRule.waitForIdle()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()
                    }.isSuccess
                }

                composeRule.onNodeWithTag(InboxTestTags.starredMessageUnstarButton("sms:502")).performClick()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).assertIsDisplayed()
                    }.isSuccess
                }
                composeRule.onNodeWithText(messages.unstarredMessage).assertIsDisplayed()
                composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertDoesNotExist()
                assertFalse(runBlocking { db.starredMessageDao().isStarred("sms:502") })
                scenario.onActivity { activity ->
                    captureViewToPng(
                        view = activity.window.decorView.rootView,
                        outputFile = File("/tmp/inbox_starred_unstar_undo_banner.png"),
                    )
                }

                composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).performClick()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()
                    }.isSuccess
                }
                composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).assertDoesNotExist()
                assertTrue(runBlocking { db.starredMessageDao().isStarred("sms:502") })
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun inboxHomeScreen_starredTabUnstarFailureImmediatelyRestoresRowBesideErrorBanner() {
        val unstarGate = CompletableDeferred<Unit>()
        val pendingIdsState = mutableStateOf(emptySet<String>())
        val messages =
            StarredMessageUnstarMessages(
                unstarredMessage = context.getString(R.string.inbox_feedback_unstarred_message),
                unstarFailedMessage = context.getString(R.string.inbox_feedback_unstar_message_failed),
                restarFailedMessage = context.getString(R.string.inbox_feedback_restar_message_failed),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            StarredInboxFailureRollbackTestHost(
                                pendingIdsState = pendingIdsState,
                                unstarGate = unstarGate,
                                messages = messages,
                            )
                        }
                    },
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()

            composeRule.onNodeWithTag(InboxTestTags.starredMessageUnstarButton("sms:502")).performClick()
            composeRule.waitForIdle()
            assertTrue("sms:502" in pendingIdsState.value)
            composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertDoesNotExist()

            unstarGate.complete(Unit)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText(messages.unstarFailedMessage).assertIsDisplayed()
                }.isSuccess
            }
            assertFalse("sms:502" in pendingIdsState.value)
            composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).assertDoesNotExist()
            scenario.onActivity { activity ->
                captureViewToPng(
                    view = activity.window.decorView.rootView,
                    outputFile = File("/tmp/inbox_starred_unstar_failure_rollback.png"),
                )
            }
        }
    }

    @Test
    fun launchStarredMessageUnstar_isIdempotentOnRapidTapsAndShowsErrorOnUndoFailure() =
        runBlocking {
            val item = sampleStarredMessagesForUi().first()
            val pendingIdsState = mutableStateOf(emptySet<String>())
            val unstarGate = CompletableDeferred<Unit>()
            val unstarCalls = AtomicInteger(0)
            var lastMessage: String? = null
            var lastIsError = false
            var capturedUndo: (() -> Unit)? = null
            val messages =
                StarredMessageUnstarMessages(
                    unstarredMessage = "Removed star from message.",
                    unstarFailedMessage = "Could not remove star from message. Try again.",
                    restarFailedMessage = "Could not restore star on message. Try again.",
                )
            val dependencies =
                StarredMessageUnstarDependencies(
                    unstarMessage = {
                        unstarCalls.incrementAndGet()
                        unstarGate.await()
                    },
                    restarMessage = { error("Database busy during undo") },
                    messages = messages,
                    showStatus = { msg, isError, undo ->
                        lastMessage = msg
                        lastIsError = isError
                        capturedUndo = undo
                    },
                )

            // Two rapid taps while the first unstar is in flight should only invoke unstar once.
            launchStarredMessageUnstar(item, this, pendingIdsState, dependencies, Dispatchers.Unconfined)
            launchStarredMessageUnstar(item, this, pendingIdsState, dependencies, Dispatchers.Unconfined)
            assertEquals(setOf(item.messageId), pendingIdsState.value)
            kotlinx.coroutines.yield()
            assertEquals(1, unstarCalls.get())

            unstarGate.complete(Unit)
            while (capturedUndo == null) {
                kotlinx.coroutines.yield()
            }
            assertEquals(messages.unstarredMessage, lastMessage)
            assertFalse(lastIsError)

            capturedUndo!!.invoke()
            assertFalse(item.messageId in pendingIdsState.value)
            while (lastMessage != messages.restarFailedMessage) {
                kotlinx.coroutines.yield()
            }
            assertTrue(lastIsError)
            assertEquals(null, capturedUndo)
        }

    @Test
    fun formatStarredMessageTimestamp_usesLocalizedLabelsAndRowRendersResourceStrings() {
        val zoneId = ZoneId.of("UTC")
        val nowMs = ZonedDateTime.of(2026, 12, 23, 14, 30, 45, 0, zoneId).toInstant().toEpochMilli()
        val yesterdayMs = ZonedDateTime.of(2026, 12, 22, 18, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val frenchLabels =
            StarredTimestampLabels(
                now = "Maintenant",
                yesterday = "Hier",
                formatMinutesAgo = { minutes -> "$minutes min" },
            )

        assertEquals(
            "Maintenant",
            formatStarredMessageTimestamp(nowMs - 15_000L, nowMs, zoneId, Locale.FRANCE, frenchLabels),
        )
        assertEquals(
            "12 min",
            formatStarredMessageTimestamp(nowMs - 12 * 60_000L, nowMs, zoneId, Locale.FRANCE, frenchLabels),
        )
        assertEquals(
            "Hier",
            formatStarredMessageTimestamp(yesterdayMs, nowMs, zoneId, Locale.FRANCE, frenchLabels),
        )

        val baseNowMs = ZonedDateTime.of(2026, 12, 23, 14, 30, 45, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        val rowYesterdayMs = ZonedDateTime.of(2026, 12, 22, 12, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        val items =
            listOf(
                InboxStarredMessageItem("sms:701", 11L, "+919876543210", "Aarav Sharma", "Just now note", baseNowMs - 10_000L),
                InboxStarredMessageItem("sms:702", 12L, "+919811112222", "Priya Nair", "Minutes note", baseNowMs - 8 * 60_000L),
                InboxStarredMessageItem("sms:703", 13L, "AX-HDFCBK", "HDFC Bank", "Yesterday note", rowYesterdayMs),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            launchStarredInbox(
                scenario = scenario,
                threads = sampleThreadsForStarredMessageUi(),
                starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L, 13L)),
                starredMessagesProvider = { items },
                nowEpochMsProvider = { baseNowMs },
            )
            composeRule.onNodeWithText(context.getString(R.string.inbox_starred_timestamp_now)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.inbox_starred_timestamp_minutes_ago, 8)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.inbox_starred_timestamp_yesterday)).assertIsDisplayed()
        }
    }

    @Test
    fun loadStarredMessageItemsDirect_boundsLongFtsBodyHandlesLeadingWhitespaceAndFallsBackToPreviewSummary() =
        runBlocking {
            verifyBoundedFtsBodyProjection(context)
        }

    @Test
    fun buildStarredThreadLookup_matchesDirectFilteringWithLastWriteWinsAndGatesMapBuilds() {
        verifyStarredThreadLookupAndGatedMapBuilds()
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "fr-rFR-w390dp-h844dp-xxhdpi")
    fun inboxStarredMessageRow_formatsTimestampUsingLocalLocaleAndRecomposesOnLocaleChange() {
        verifyInboxStarredMessageRowLocalLocaleRecomposition(composeRule)
    }

    @Test
    fun inboxHomeScreen_starredMultiSelectSelectAllCopyForwardAndBlankTextDisable() {
        verifyStarredMultiSelectSelectAllCopyForward(composeRule, context)
    }

    @Test
    fun inboxHomeScreen_starredMultiSelectBackDismissalFilterClearAndMutualExclusion() {
        verifyStarredMultiSelectDismissalAndMutualExclusion(composeRule)
    }

    @Test
    fun inboxHomeScreen_starredBatchUnstarShowsSingleUndoAndRestoresAllInDbAndUi() {
        verifyStarredBatchUnstarUndoInDbAndUi(composeRule, context)
    }

    @Test
    fun launchStarredMessagesBatchUnstar_rollsBackPendingIdsOnFailureAndShowsError() =
        runBlocking {
            verifyLaunchStarredMessagesBatchUnstarRollback(this)
        }

    @Test
    fun loadStarredMessagesBatchText_loadsFullProviderBackedBodyPastSnippetLimitAndExcludesVaultAndTrash() =
        runBlocking {
            verifyLoadStarredMessagesBatchTextIsolation(context)
        }

    @Test
    fun inboxStarredSelectionSlot_togglingSecondStarredRowSkipsRootAndUnselectedRows() {
        verifyStarredSelectionRecompositionIsolation(composeRule)
    }

    @Test
    fun loadStarredMessagesBatchResult_returnsReadErrorUnavailableAndOtpFlagAccurately() =
        runBlocking {
            verifyLoadStarredMessagesBatchResultOutcomes(context)
        }

    @Test
    fun inboxHomeScreen_starredWithResultCallbacksPreserveSelectionOnFailureAndProtectOtpClipboard() {
        verifyStarredWithResultFailurePreservationAndOtpClipboard(composeRule, context)
    }

    private fun assertStarredMessageRowsAndThreadFallbackDisplayed() {
        composeRule.onNodeWithTag(InboxTestTags.STARRED_MESSAGES_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()
        composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertIsDisplayed()
        composeRule.onNodeWithText("2 photos").assertIsDisplayed()
        composeRule.onNodeWithText("Latest casual reply (not the starred text)").assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.starredMessageStarIcon("sms:502"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_CONVERSATIONS_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithText("HDFC Bank").assertIsDisplayed()
        composeRule.onNodeWithText("Statement ready for December.").assertIsDisplayed()
    }

    @Suppress("LongParameterList")
    private fun launchGatedStarredWorkspace(
        scenario: ActivityScenario<ComponentActivity>,
        db: PrivateSmsDatabase,
        activeSectionProvider: () -> PrimarySectionTab,
        onSelectSection: (PrimarySectionTab) -> Unit,
        onStarredActiveReported: (Boolean) -> Unit,
        subscriptionCount: AtomicInteger,
        emissionCount: AtomicInteger,
    ) {
        launchGatedStarredWorkspaceHost(
            composeRule = composeRule,
            scenario = scenario,
            db = db,
            activeSectionProvider = activeSectionProvider,
            onSelectSection = onSelectSection,
            onStarredActiveReported = onStarredActiveReported,
            subscriptionCount = subscriptionCount,
            emissionCount = emissionCount,
        )
    }

    @Suppress("LongParameterList")
    private fun launchStarredInbox(
        scenario: ActivityScenario<ComponentActivity>,
        threads: List<InboxThreadSummary>,
        starredIndex: StarredMessageThreadIndex,
        starredMessagesProvider: () -> List<InboxStarredMessageItem>,
        availableSims: List<ActiveSimSlot> = emptyList(),
        onOpenStarredMessageClick: (InboxStarredMessageItem) -> Unit = {},
        onUnstarMessageClick: (InboxStarredMessageItem) -> Unit = {},
        statusBannerProvider: () -> String? = { null },
        nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
    ) {
        launchStarredInboxHost(
            composeRule = composeRule,
            scenario = scenario,
            threads = threads,
            starredIndex = starredIndex,
            starredMessagesProvider = starredMessagesProvider,
            availableSims = availableSims,
            onOpenStarredMessageClick = onOpenStarredMessageClick,
            onUnstarMessageClick = onUnstarMessageClick,
            statusBannerProvider = statusBannerProvider,
            nowEpochMsProvider = nowEpochMsProvider,
        )
    }
}

@Suppress("LongParameterList")
private fun launchGatedStarredWorkspaceHost(
    composeRule: ComposeTestRule,
    scenario: ActivityScenario<ComponentActivity>,
    db: PrivateSmsDatabase,
    activeSectionProvider: () -> PrimarySectionTab,
    onSelectSection: (PrimarySectionTab) -> Unit,
    onStarredActiveReported: (Boolean) -> Unit,
    subscriptionCount: AtomicInteger,
    emissionCount: AtomicInteger,
) {
    scenario.onActivity { activity ->
        activity.setContentView(
            ComposeView(activity).apply {
                setContent {
                    MySmsTheme(themePreference = ThemePreference.LIGHT) {
                        var isStarredActive by remember { mutableStateOf(false) }
                        val shouldObserve = shouldObserveStarredMessageItems(activeSectionProvider(), null, isStarredActive)
                        val starredMessages by produceState(emptyList<InboxStarredMessageItem>(), shouldObserve) {
                            if (!shouldObserve) return@produceState
                            subscriptionCount.incrementAndGet()
                            observeStarredMessageItems(db, Dispatchers.IO).collect { nextItems ->
                                emissionCount.incrementAndGet()
                                if (nextItems != value) value = nextItems
                            }
                        }
                        MainWorkspaceShell(
                            appName = "PrivateSMS",
                            isSmsRoleHeld = true,
                            sortingState = InboxSortingState.UpToDate(categorizedMessages = 3),
                            activeSection = activeSectionProvider(),
                            onSelectSection = onSelectSection,
                            onOpenSettingsClick = {},
                            threads = sampleThreadsForStarredMessageUi(),
                            starredMessageIndex = StarredMessageThreadIndex(threadIds = setOf(101L, 404L)),
                            starredMessages = starredMessages,
                            defaultInboxTab = InboxFilterTab.ALL_MESSAGES,
                            onStarredTabActiveChange = { active ->
                                isStarredActive = active
                                onStarredActiveReported(active)
                            },
                        )
                    }
                }
            },
        )
    }
    composeRule.waitForIdle()
}

@Suppress("LongParameterList")
private fun launchStarredInboxHost(
    composeRule: ComposeTestRule,
    scenario: ActivityScenario<ComponentActivity>,
    threads: List<InboxThreadSummary>,
    starredIndex: StarredMessageThreadIndex,
    starredMessagesProvider: () -> List<InboxStarredMessageItem>,
    availableSims: List<ActiveSimSlot> = emptyList(),
    onOpenStarredMessageClick: (InboxStarredMessageItem) -> Unit = {},
    onUnstarMessageClick: (InboxStarredMessageItem) -> Unit = {},
    onUnstarMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onCopyStarredMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onForwardStarredMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    statusBannerProvider: () -> String? = { null },
    nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    scenario.onActivity { activity ->
        activity.setContentView(
            ComposeView(activity).apply {
                setContent {
                    MySmsTheme(themePreference = ThemePreference.LIGHT) {
                        InboxHomeScreen(
                            appName = "PrivateSMS",
                            isSmsRoleHeld = true,
                            sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                            onOpenSettingsClick = {},
                            threads = threads,
                            starredMessageIndex = starredIndex,
                            starredMessages = starredMessagesProvider(),
                            defaultInboxTab = InboxFilterTab.STARRED,
                            statusBannerMessage = statusBannerProvider(),
                            availableSims = availableSims,
                            onOpenStarredMessageClick = onOpenStarredMessageClick,
                            onUnstarMessageClick = onUnstarMessageClick,
                            onUnstarMessagesClick = onUnstarMessagesClick,
                            onCopyStarredMessagesClick = onCopyStarredMessagesClick,
                            onForwardStarredMessagesClick = onForwardStarredMessagesClick,
                            nowEpochMsProvider = nowEpochMsProvider,
                        )
                    }
                }
            },
        )
    }
    composeRule.waitForIdle()
}

private suspend fun seedStarredMessagesDatabase(db: PrivateSmsDatabase) {
    seedStarredSmsFixtures(db)
    seedStarredMmsAndVaultFixtures(db)
    db.starredMessageDao().starAll(
        listOf(
            StarredMessageEntity("sms:501", 1_796_400_100_000L),
            StarredMessageEntity("sms:502", 1_796_410_100_000L),
            StarredMessageEntity("sms:701", 1_796_430_100_000L),
            StarredMessageEntity("mms:801", 1_796_405_100_000L),
        ),
    )
}

private suspend fun seedStarredSmsFixtures(db: PrivateSmsDatabase) {
    val metaDao = db.vaultTrashDao()
    val ftsDao = db.boundedMessageQueryDao()
    val olderId =
        metaDao.insertMessageMeta(
            metaEntity(
                101L,
                "+14155550101",
                501L,
                1_796_400_000_000L,
                displayTitle = "Aarav Sharma",
                previewSummary = "Truncated...",
                simSlot = 1,
            ),
        )
    ftsDao.upsertFtsEntry(MessageSearchFtsEntity(olderId, "+14155550101", "Aarav Sharma", "Gate code for Saturday is 4829#"))
    val newerId =
        metaDao.insertMessageMeta(
            metaEntity(
                101L,
                "+14155550101",
                502L,
                1_796_410_000_000L,
                isRead = false,
                displayTitle = "Aarav Sharma",
                previewSummary = "Wi-Fi password: sunset-valley-99",
                simSlot = 2,
            ),
        )
    ftsDao.upsertFtsEntry(MessageSearchFtsEntity(newerId, "+14155550101", "Aarav Sharma", "Wi-Fi password: sunset-valley-99"))
}

private suspend fun seedStarredMmsAndVaultFixtures(db: PrivateSmsDatabase) {
    val metaDao = db.vaultTrashDao()
    metaDao.insertMessageMeta(
        metaEntity(202L, "+14155550202", 601L, 1_796_420_000_000L, displayTitle = "Unstarred", previewSummary = "Hidden"),
    )
    metaDao.insertMessageMeta(
        metaEntity(
            303L,
            "+14155550303",
            701L,
            1_796_430_000_000L,
            storageState = MessageStorageState.VAULT_OWNED,
            displayTitle = "Vault Secret",
            previewSummary = "Secret",
        ),
    )
    metaDao.insertMessageMeta(
        metaEntity(
            404L,
            "+14155550404",
            801L,
            1_796_405_000_000L,
            protocol = MessageProtocol.MMS,
            displayTitle = "Priya Nair",
            previewSummary = "",
            attachmentCount = 2,
            mmsPhotoCount = 2,
            simSlot = 1,
        ),
    )
}

private suspend fun verifyBoundedFtsBodyProjection(context: Context) {
    val db =
        Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    try {
        val longBody = "LongBodyStart-" + "x".repeat(8 * 1024) + "-LongBodyEnd"
        val leadingWhitespaceBody =
            (" ".repeat(150) + "\t\n\r".repeat(60)) + "Visible after leading whitespace " + "y".repeat(500)
        val shortBody = "Short starred message body"

        seedBoundedFtsBodyFixtures(db, longBody, leadingWhitespaceBody, shortBody)

        val itemsById =
            loadStarredMessageItemsDirect(
                database = db,
                starredMessageIds = listOf("sms:901", "sms:902", "sms:903", "sms:904", "sms:905"),
                ioDispatcher = Dispatchers.IO,
            ).associateBy { it.messageId }

        val longItem = itemsById.getValue("sms:901")
        assertTrue(longItem.bodySnippet.length <= STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS)
        assertEquals(longBody.take(STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS), longItem.bodySnippet)

        val rawBodyBytes = longBody.toByteArray(Charsets.UTF_8).size
        val boundedBodyBytes = longItem.bodySnippet.toByteArray(Charsets.UTF_8).size
        assertTrue(
            "Expected bounded projection ($boundedBodyBytes B) to be much smaller than raw ($rawBodyBytes B)",
            boundedBodyBytes <= STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS && boundedBodyBytes * 10 < rawBodyBytes,
        )

        val whitespaceItem = itemsById.getValue("sms:902")
        assertTrue(whitespaceItem.bodySnippet.length <= STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS)
        assertTrue(whitespaceItem.bodySnippet.startsWith("Visible after leading whitespace"))

        assertEquals(shortBody, itemsById.getValue("sms:903").bodySnippet)
        assertEquals("Fallback from null FTS", itemsById.getValue("sms:904").bodySnippet)
        assertEquals("Fallback from blank FTS", itemsById.getValue("sms:905").bodySnippet)
    } finally {
        db.close()
    }
}

private suspend fun seedBoundedFtsBodyFixtures(
    db: PrivateSmsDatabase,
    longBody: String,
    leadingWhitespaceBody: String,
    shortBody: String,
) {
    val metaDao = db.vaultTrashDao()
    val ftsDao = db.boundedMessageQueryDao()
    val specs =
        listOf(
            Triple(901L, "Truncated preview", longBody),
            Triple(902L, "Whitespace fallback", leadingWhitespaceBody),
            Triple(903L, "Short preview", shortBody),
            Triple(904L, "Fallback from null FTS", null),
            Triple(905L, "Fallback from blank FTS", "   \t\n\r   "),
        )
    specs.forEachIndexed { index, (providerId, previewSummary, ftsBody) ->
        val address = "+14155550$providerId"
        val title = "Sender $providerId"
        val metaId =
            metaDao.insertMessageMeta(
                metaEntity(
                    threadId = 501L + index,
                    address = address,
                    providerId = providerId,
                    timestampMillis = 1_796_450_000_000L - index * 1_000L,
                    displayTitle = title,
                    previewSummary = previewSummary,
                ),
            )
        if (ftsBody != null) {
            ftsDao.upsertFtsEntry(MessageSearchFtsEntity(metaId, address, title, ftsBody))
        }
    }
}

private fun verifyStarredThreadLookupAndGatedMapBuilds() {
    assertSame(StarredThreadLookup.EMPTY, buildStarredThreadLookup(emptyList()))

    val baseThreads = sampleThreadsForStarredMessageUi()
    val duplicateIdThread = baseThreads[0].copy(threadKey = "aarav-latest", displayTitle = "Aarav Updated", hasDraft = true)
    val duplicateAddressThread =
        baseThreads[2].copy(
            threadKey = "hdfc-latest",
            threadId = 99L,
            senderAddress = "  ax-hdfcbk  ",
            displayTitle = "HDFC Bank Updated",
            isArchived = true,
        )
    val ignoredThread = baseThreads[1].copy(threadKey = "ignored", threadId = 0L, senderAddress = "   ")
    val threads = baseThreads + listOf(duplicateIdThread, duplicateAddressThread, ignoredThread)

    val lookup = buildStarredThreadLookup(threads)
    assertEquals(duplicateIdThread, lookup.threadsById[11L])
    assertEquals(duplicateAddressThread, lookup.threadsByAddress["ax-hdfcbk"])
    assertFalse(0L in lookup.threadsById)
    assertFalse("" in lookup.threadsByAddress)

    val starredItems =
        sampleStarredMessagesForUi() +
            InboxStarredMessageItem(
                messageId = "sms:509",
                threadId = 0L,
                senderAddress = "AX-HDFCBK",
                senderDisplayName = "HDFC Bank",
                bodySnippet = "Archived via address match",
                timestampEpochMs = 1_796_446_000_000L,
            )
    val criteriaList =
        listOf(
            StarredMessageFilterCriteria(),
            StarredMessageFilterCriteria(selectedSimSubscriptionId = 2, availableSims = sampleDualSims()),
            StarredMessageFilterCriteria(unreadOnly = true),
            StarredMessageFilterCriteria(draftsOnly = true),
            StarredMessageFilterCriteria(pendingUnstarredMessageIds = setOf("sms:502")),
        )
    for (criteria in criteriaList) {
        assertEquals(
            filterVisibleStarredMessages(starredItems, threads, criteria),
            filterVisibleStarredMessages(starredItems, criteria = criteria, threadLookup = lookup),
        )
    }
    verifyGatedMapBuildCounts(threads, starredItems.first(), duplicateIdThread)
}

private fun verifyGatedMapBuildCounts(
    threads: List<InboxThreadSummary>,
    sampleItem: InboxStarredMessageItem,
    expectedParentThread: InboxThreadSummary,
) {
    val threadEmissions = listOf(false to false, false to true, true to false, true to true)
    var legacyMapBuilds = 0
    var gatedLookupBuilds = 0
    var gatedMapBuilds = 0
    for ((isStarredTabActive, hasStarredMessages) in threadEmissions) {
        legacyMapBuilds += 2
        if (isStarredTabActive && hasStarredMessages) {
            legacyMapBuilds += 2
        }
        val gatedLookup =
            if (!isStarredTabActive || !hasStarredMessages) {
                StarredThreadLookup.EMPTY
            } else {
                gatedLookupBuilds += 1
                gatedMapBuilds += 2
                buildStarredThreadLookup(threads)
            }
        if (!isStarredTabActive || !hasStarredMessages) {
            assertSame(StarredThreadLookup.EMPTY, gatedLookup)
        } else {
            val parent =
                findParentThreadForStarredMessage(sampleItem, gatedLookup.threadsById, gatedLookup.threadsByAddress)
            assertEquals(expectedParentThread, parent)
        }
    }
    assertEquals(10, legacyMapBuilds)
    assertEquals(1, gatedLookupBuilds)
    assertEquals(2, gatedMapBuilds)
    assertTrue(gatedMapBuilds < legacyMapBuilds)
}

@Suppress("LongParameterList")
private fun metaEntity(
    threadId: Long,
    address: String,
    providerId: Long,
    timestampMillis: Long,
    protocol: MessageProtocol = MessageProtocol.SMS,
    storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    isRead: Boolean = true,
    displayTitle: String,
    previewSummary: String,
    attachmentCount: Int = 0,
    mmsPhotoCount: Int = 0,
    simSlot: Int? = null,
): MessageMetaEntity =
    MessageMetaEntity(
        threadId = threadId,
        address = address,
        protocol = protocol,
        providerMessageId = providerId,
        storageState = storageState,
        timestampMillis = timestampMillis,
        isRead = isRead,
        displayTitle = displayTitle,
        previewSummary = previewSummary,
        attachmentCount = attachmentCount,
        mmsPhotoCount = mmsPhotoCount,
        subscriptionId = simSlot,
        simSlot = simSlot,
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
    )

@Composable
private fun StarredInboxDbUndoTestHost(
    db: PrivateSmsDatabase,
    messages: StarredMessageUnstarMessages,
) {
    MySmsTheme(themePreference = ThemePreference.LIGHT) {
        val scope = rememberCoroutineScope()
        val pendingIdsState = remember { mutableStateOf(emptySet<String>()) }
        var bannerMessage by remember { mutableStateOf<String?>(null) }
        var bannerIsError by remember { mutableStateOf(false) }
        var undoAction by remember { mutableStateOf<(() -> Unit)?>(null) }
        val starredMessages by produceState(emptyList<InboxStarredMessageItem>()) {
            observeStarredMessageItems(db, Dispatchers.IO).collect { nextItems ->
                if (nextItems != value) value = nextItems
            }
        }
        LaunchedEffect(starredMessages) {
            val currentPending = pendingIdsState.value
            if (currentPending.isNotEmpty()) {
                val activeIds = starredMessages.mapTo(HashSet()) { it.messageId }
                val stillPending = currentPending.filterTo(HashSet()) { it in activeIds }
                if (stillPending.size != currentPending.size) {
                    pendingIdsState.value = stillPending
                }
            }
        }
        InboxHomeScreen(
            appName = "PrivateSMS",
            isSmsRoleHeld = true,
            sortingState = InboxSortingState.UpToDate(categorizedMessages = 3),
            onOpenSettingsClick = {},
            threads = sampleThreadsForStarredMessageUi(),
            starredMessageIndex = StarredMessageThreadIndex(threadIds = setOf(101L, 404L)),
            starredMessages = starredMessages,
            pendingUnstarredMessageIds = pendingIdsState.value,
            defaultInboxTab = InboxFilterTab.STARRED,
            statusBannerMessage = bannerMessage,
            statusBannerIsError = bannerIsError,
            onDismissStatusBanner = {
                bannerMessage = null
                bannerIsError = false
                undoAction = null
            },
            onUndoStatusBanner =
                undoAction?.let { undo ->
                    {
                        bannerMessage = null
                        bannerIsError = false
                        undoAction = null
                        undo()
                    }
                },
            onUnstarMessageClick = { item ->
                launchStarredMessageUnstar(
                    item = item,
                    scope = scope,
                    pendingUnstarredMessageIds = pendingIdsState,
                    dependencies =
                        StarredMessageUnstarDependencies(
                            unstarMessage = { messageId -> db.starredMessageDao().unstar(messageId) },
                            restarMessage = { entity -> db.starredMessageDao().star(entity) },
                            messages = messages,
                            showStatus = { msg, isError, undo ->
                                bannerMessage = msg
                                bannerIsError = isError
                                undoAction = undo
                            },
                        ),
                )
            },
        )
    }
}

@Composable
private fun StarredInboxFailureRollbackTestHost(
    pendingIdsState: MutableState<Set<String>>,
    unstarGate: CompletableDeferred<Unit>,
    messages: StarredMessageUnstarMessages,
) {
    MySmsTheme(themePreference = ThemePreference.LIGHT) {
        val scope = rememberCoroutineScope()
        var bannerMessage by remember { mutableStateOf<String?>(null) }
        var bannerIsError by remember { mutableStateOf(false) }
        var undoAction by remember { mutableStateOf<(() -> Unit)?>(null) }
        InboxHomeScreen(
            appName = "PrivateSMS",
            isSmsRoleHeld = true,
            sortingState = InboxSortingState.UpToDate(categorizedMessages = 3),
            onOpenSettingsClick = {},
            threads = sampleThreadsForStarredMessageUi(),
            starredMessageIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L)),
            starredMessages = sampleStarredMessagesForUi(),
            pendingUnstarredMessageIds = pendingIdsState.value,
            defaultInboxTab = InboxFilterTab.STARRED,
            statusBannerMessage = bannerMessage,
            statusBannerIsError = bannerIsError,
            onUndoStatusBanner = undoAction,
            onUnstarMessageClick = { item ->
                launchStarredMessageUnstar(
                    item = item,
                    scope = scope,
                    pendingUnstarredMessageIds = pendingIdsState,
                    dependencies =
                        StarredMessageUnstarDependencies(
                            unstarMessage = {
                                unstarGate.await()
                                error("Simulated SQLite write failure")
                            },
                            restarMessage = {},
                            messages = messages,
                            showStatus = { msg, isError, undo ->
                                bannerMessage = msg
                                bannerIsError = isError
                                undoAction = undo
                            },
                        ),
                )
            },
        )
    }
}

private fun sampleThreadsForStarredMessageUi(): List<InboxThreadSummary> =
    listOf(
        InboxThreadSummary(
            threadKey = "aarav",
            threadId = 11L,
            senderAddress = "+919876543210",
            displayTitle = "Aarav Sharma",
            avatarInitials = "AS",
            snippet = "Latest casual reply (not the starred text)",
            isMms = false,
            timestampEpochMs = 1_796_450_000_000L,
            formattedTimestamp = "2m",
            unreadCount = 0,
            simBadgeLabel = "SIM 1",
            isStarred = false,
            category = SmsCategory.PERSONAL,
        ),
        InboxThreadSummary(
            threadKey = "priya",
            threadId = 12L,
            senderAddress = "+919811112222",
            displayTitle = "Priya Nair",
            avatarInitials = "PN",
            snippet = "Talk soon!",
            isMms = true,
            timestampEpochMs = 1_796_440_000_000L,
            formattedTimestamp = "15m",
            unreadCount = 0,
            simBadgeLabel = "SIM 1",
            isStarred = false,
            category = SmsCategory.PERSONAL,
        ),
        InboxThreadSummary(
            threadKey = "hdfc",
            threadId = 13L,
            senderAddress = "AX-HDFCBK",
            displayTitle = "HDFC Bank",
            avatarInitials = "HB",
            snippet = "Statement ready for December.",
            isMms = false,
            timestampEpochMs = 1_796_430_000_000L,
            formattedTimestamp = "10:15 AM",
            unreadCount = 1,
            simBadgeLabel = "SIM 2",
            isStarred = true,
            category = SmsCategory.TRANSACTIONS,
        ),
    )

private fun sampleStarredMessagesForUi(): List<InboxStarredMessageItem> =
    listOf(
        InboxStarredMessageItem(
            messageId = "sms:502",
            threadId = 11L,
            senderAddress = "+919876543210",
            senderDisplayName = "Aarav Sharma",
            bodySnippet = "Wi-Fi password: sunset-valley-99",
            timestampEpochMs = 1_796_445_000_000L,
            formattedTimestamp = "10:42 AM",
            isUnread = true,
            subscriptionId = 1,
            simSlot = 1,
            simBadgeLabel = "SIM 1",
        ),
        InboxStarredMessageItem(
            messageId = "mms:801",
            threadId = 12L,
            senderAddress = "+919811112222",
            senderDisplayName = "Priya Nair",
            bodySnippet = "",
            timestampEpochMs = 1_796_435_000_000L,
            formattedTimestamp = "Yesterday",
            isUnread = false,
            isMms = true,
            attachmentCount = 2,
            mmsPhotoCount = 2,
            subscriptionId = 1,
            simSlot = 1,
            simBadgeLabel = "SIM 1",
        ),
        InboxStarredMessageItem(
            messageId = "sms:501",
            threadId = 11L,
            senderAddress = "+919876543210",
            senderDisplayName = "Aarav Sharma",
            bodySnippet = "Gate code for Saturday is 4829#",
            timestampEpochMs = 1_796_425_000_000L,
            formattedTimestamp = "Mon",
            isUnread = false,
            subscriptionId = 2,
            simSlot = 2,
            simBadgeLabel = "SIM 2",
        ),
    )

private fun sampleDualSims(): List<ActiveSimSlot> =
    listOf(
        ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "SIM 1", carrierName = "Jio"),
        ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "SIM 2", carrierName = "Airtel"),
    )

private fun captureViewToPng(
    view: View,
    outputFile: File,
) {
    val width = view.width.coerceAtLeast(1)
    val height = view.height.coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    view.draw(canvas)
    outputFile.parentFile?.mkdirs()
    FileOutputStream(outputFile).use { stream ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
    }
}

private fun verifyInboxStarredMessageRowLocalLocaleRecomposition(composeRule: ComposeTestRule) {
    val zoneId = ZoneId.systemDefault()
    val nowMs = ZonedDateTime.of(2026, 12, 23, 14, 30, 0, 0, zoneId).toInstant().toEpochMilli()
    val mayMs = ZonedDateTime.of(2026, 5, 15, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
    val expectedFr = formatStarredMessageTimestamp(mayMs, nowMs, zoneId, Locale.FRANCE)
    val expectedUs = formatStarredMessageTimestamp(mayMs, nowMs, zoneId, Locale.US)
    assertNotEquals(expectedFr, expectedUs)

    val item =
        InboxStarredMessageItem(
            messageId = "sms:801",
            threadId = 11L,
            senderAddress = "+919876543210",
            senderDisplayName = "Aarav Sharma",
            bodySnippet = "Locale test note",
            timestampEpochMs = mayMs,
            formattedTimestamp = "",
        )
    var overrideLocaleTag by mutableStateOf<String?>(null)

    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        val activeLocaleList =
                            overrideLocaleTag?.let(::ComposeLocaleList) ?: LocalProvidableLocaleList.current
                        CompositionLocalProvider(LocalProvidableLocaleList provides activeLocaleList) {
                            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                                InboxStarredMessageRow(
                                    item = item,
                                    parentThread = null,
                                    paletteIndex = 0,
                                    nowEpochMs = nowMs,
                                    onClick = {},
                                    onUnstarClick = {},
                                )
                            }
                        }
                    }
                },
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(expectedFr).assertIsDisplayed()

        composeRule.runOnIdle { overrideLocaleTag = "en-US" }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(expectedUs).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr).assertDoesNotExist()
    }
}

private fun verifyStarredMultiSelectSelectAllCopyForward(
    composeRule: ComposeTestRule,
    context: Context,
) {
    val items = sampleStarredMessagesForUi()
    var forwardedItems = emptyList<InboxStarredMessageItem>()

    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        launchStarredInboxHost(
            composeRule = composeRule,
            scenario = scenario,
            threads = sampleThreadsForStarredMessageUi(),
            starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L)),
            starredMessagesProvider = { items },
            onForwardStarredMessagesClick = { forwardedItems = it },
        )

        assertStarredMultiSelectToggleAndSelectAll(composeRule, scenario)
        assertStarredMultiSelectCopyAndForward(
            composeRule = composeRule,
            context = context,
            forwardedItemsProvider = { forwardedItems },
        )
    }
}

private fun assertStarredMultiSelectToggleAndSelectAll(
    composeRule: ComposeTestRule,
    scenario: ActivityScenario<ComponentActivity>,
) {
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertIsDisplayed()
    composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertDoesNotExist()
    composeRule.onNodeWithTag(InboxTestTags.starredMessageUnstarButton("sms:502")).assertDoesNotExist()
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).assertIsSelected()

    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).assertIsSelected()
    scenario.onActivity { activity ->
        captureViewToPng(
            view = activity.window.decorView.rootView,
            outputFile = File("/tmp/inbox_starred_multi_select.png"),
        )
    }

    // Select All selects all 3 visible starred messages; second tap clears selection.
    composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("mms:801")).assertIsSelected()
    composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
    composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
}

private fun assertStarredMultiSelectCopyAndForward(
    composeRule: ComposeTestRule,
    context: Context,
    forwardedItemsProvider: () -> List<InboxStarredMessageItem>,
) {
    // Blank-text MMS disables Copy and Forward while keeping Unstar enabled.
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("mms:801")).performTouchInput { longClick() }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).assertIsNotEnabled()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_FORWARD_BUTTON).assertIsNotEnabled()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_UNSTAR_BUTTON).assertIsEnabled()

    // Adding text items enables Copy (default SensitiveClipboardCopier path) and Forward.
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performClick()
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).assertIsEnabled()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    assertEquals(
        "Gate code for Saturday is 4829#\n\nWi-Fi password: sunset-valley-99",
        clipboard.primaryClip
            ?.getItemAt(0)
            ?.text
            ?.toString(),
    )

    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
    composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_FORWARD_BUTTON).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
    val forwardedItems = forwardedItemsProvider()
    assertEquals(setOf("sms:501", "sms:502"), forwardedItems.map { it.messageId }.toSet())
    val forwardRoute = AppRoutes.composeRouteWithAttachments(body = formatStarredMessagesBatchText(forwardedItems))
    assertEquals(
        "Gate code for Saturday is 4829#\n\nWi-Fi password: sunset-valley-99",
        forwardRoute.body,
    )
}

private fun verifyStarredMultiSelectDismissalAndMutualExclusion(composeRule: ComposeTestRule) {
    var starredMessages by mutableStateOf(sampleStarredMessagesForUi())

    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        launchStarredInboxHost(
            composeRule = composeRule,
            scenario = scenario,
            threads = sampleThreadsForStarredMessageUi(),
            starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L)),
            starredMessagesProvider = { starredMessages },
        )

        // Back button dismisses starred selection.
        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertIsDisplayed()
        scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()

        // Filter chip change clears starred selection.
        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Leaving Starred tab clears starred selection.
        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.STARRED)).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Thread selection and starred selection are mutually exclusive.
        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("hdfc")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_CLOSE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Selected items disappearing from visibleStarredMessages prune and exit selection.
        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { starredMessages = starredMessages.filterNot { it.messageId == "sms:502" } }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
    }
}

@Composable
private fun StarredInboxBatchUndoTestHost(
    db: PrivateSmsDatabase,
    messages: StarredMessagesBatchUnstarMessages,
) {
    val scope = rememberCoroutineScope()
    val pendingIdsState = remember { mutableStateOf(emptySet<String>()) }
    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var bannerIsError by remember { mutableStateOf(false) }
    var undoAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val starredMessages by produceState(emptyList<InboxStarredMessageItem>()) {
        observeStarredMessageItems(db, Dispatchers.IO).collect { value = it }
    }
    MySmsTheme(themePreference = ThemePreference.LIGHT) {
        InboxHomeScreen(
            appName = "PrivateSMS",
            isSmsRoleHeld = true,
            sortingState = InboxSortingState.UpToDate(categorizedMessages = 3),
            onOpenSettingsClick = {},
            threads = sampleThreadsForStarredMessageUi(),
            starredMessageIndex = StarredMessageThreadIndex(threadIds = setOf(101L, 404L)),
            starredMessages = starredMessages,
            pendingUnstarredMessageIds = pendingIdsState.value,
            defaultInboxTab = InboxFilterTab.STARRED,
            statusBannerMessage = bannerMessage,
            statusBannerIsError = bannerIsError,
            onDismissStatusBanner = {
                bannerMessage = null
                bannerIsError = false
                undoAction = null
            },
            onUndoStatusBanner =
                undoAction?.let { undo ->
                    {
                        bannerMessage = null
                        bannerIsError = false
                        undoAction = null
                        undo()
                    }
                },
            onUnstarMessagesClick = { items ->
                launchStarredMessagesBatchUnstar(
                    items = items,
                    scope = scope,
                    pendingUnstarredMessageIds = pendingIdsState,
                    dependencies =
                        StarredMessagesBatchUnstarDependencies(
                            unstarMessages = { ids -> db.starredMessageDao().unstarAll(ids) },
                            restarMessages = { entities -> db.starredMessageDao().starAll(entities) },
                            messages = messages,
                            showStatus = { msg, isError, undo ->
                                bannerMessage = msg
                                bannerIsError = isError
                                undoAction = undo
                            },
                        ),
                )
            },
        )
    }
}

private fun verifyStarredBatchUnstarUndoInDbAndUi(
    composeRule: ComposeTestRule,
    context: Context,
) {
    val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
    try {
        runBlocking { seedStarredMessagesDatabase(db) }
        val messages =
            StarredMessagesBatchUnstarMessages(
                unstarredMessage = { count ->
                    context.resources.getQuantityString(R.plurals.inbox_feedback_unstarred_messages, count, count)
                },
                unstarFailedMessage = context.getString(R.string.inbox_feedback_unstar_messages_failed),
                restarFailedMessage = context.getString(R.string.inbox_feedback_restar_messages_failed),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent { StarredInboxBatchUndoTestHost(db = db, messages = messages) }
                    },
                )
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()
                }.isSuccess
            }

            composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
            composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_UNSTAR_BUTTON).performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).assertIsDisplayed()
                }.isSuccess
            }
            composeRule.onNodeWithText(messages.unstarredMessage(2)).assertIsDisplayed()
            composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertDoesNotExist()
            composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertDoesNotExist()
            assertFalse(runBlocking { db.starredMessageDao().isStarred("sms:502") })
            assertFalse(runBlocking { db.starredMessageDao().isStarred("sms:501") })

            composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Wi-Fi password: sunset-valley-99").assertIsDisplayed()
                    composeRule.onNodeWithText("Gate code for Saturday is 4829#").assertIsDisplayed()
                }.isSuccess
            }
            assertTrue(runBlocking { db.starredMessageDao().isStarred("sms:502") })
            assertTrue(runBlocking { db.starredMessageDao().isStarred("sms:501") })
        }
    } finally {
        db.close()
    }
}

private suspend fun verifyLaunchStarredMessagesBatchUnstarRollback(scope: kotlinx.coroutines.CoroutineScope) {
    val items = sampleStarredMessagesForUi().take(2)
    val pendingIdsState = mutableStateOf(emptySet<String>())
    val unstarGate = CompletableDeferred<Unit>()
    val unstarCalls = AtomicInteger(0)
    var lastMessage: String? = null
    var lastIsError = false
    var capturedUndo: (() -> Unit)? = null
    val messages =
        StarredMessagesBatchUnstarMessages(
            unstarredMessage = { count -> "Removed star from $count messages." },
            unstarFailedMessage = "Could not remove star from messages. Try again.",
            restarFailedMessage = "Could not restore stars on messages. Try again.",
        )
    val failingDependencies =
        StarredMessagesBatchUnstarDependencies(
            unstarMessages = {
                unstarCalls.incrementAndGet()
                unstarGate.await()
                error("Simulated batch unstar failure")
            },
            restarMessages = {},
            messages = messages,
            showStatus = { msg, isError, undo ->
                lastMessage = msg
                lastIsError = isError
                capturedUndo = undo
            },
        )

    launchStarredMessagesBatchUnstar(items, scope, pendingIdsState, failingDependencies, Dispatchers.Unconfined)
    launchStarredMessagesBatchUnstar(items, scope, pendingIdsState, failingDependencies, Dispatchers.Unconfined)
    assertEquals(items.map { it.messageId }.toSet(), pendingIdsState.value)
    kotlinx.coroutines.yield()
    assertEquals(1, unstarCalls.get())

    unstarGate.complete(Unit)
    while (lastMessage != messages.unstarFailedMessage) {
        kotlinx.coroutines.yield()
    }
    assertTrue(pendingIdsState.value.isEmpty())
    assertTrue(lastIsError)
    assertEquals(null, capturedUndo)
}

private suspend fun verifyLoadStarredMessagesBatchTextIsolation(context: Context) {
    val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
    try {
        val metaDao = db.vaultTrashDao()
        val ftsDao = db.boundedMessageQueryDao()
        val longBody1 = "FirstLongBody-" + "a".repeat(STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS + 120) + "-End1"
        val longBody2 = "SecondLongBody-" + "b".repeat(STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS + 120) + "-End2"

        val id1 =
            metaDao.insertMessageMeta(
                metaEntity(101L, "+14155550101", 911L, 1_796_400_000_000L, displayTitle = "Aarav", previewSummary = "Short1"),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(id1, "+14155550101", "Aarav", longBody1))

        val id2 =
            metaDao.insertMessageMeta(
                metaEntity(101L, "+14155550101", 912L, 1_796_410_000_000L, displayTitle = "Aarav", previewSummary = "Short2"),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(id2, "+14155550101", "Aarav", longBody2))

        val vaultMetaId =
            metaDao.insertMessageMeta(
                metaEntity(
                    303L,
                    "+14155550303",
                    913L,
                    1_796_405_000_000L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    displayTitle = "Vault Secret",
                    previewSummary = "Secret Vault Preview",
                ),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(vaultMetaId, "+14155550303", "Vault Secret", "Vault secret body"))

        val trashMetaId =
            metaDao.insertMessageMeta(
                metaEntity(
                    304L,
                    "+14155550304",
                    914L,
                    1_796_408_000_000L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    displayTitle = "Trash Secret",
                    previewSummary = "Secret Trash Preview",
                ),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(trashMetaId, "+14155550304", "Trash Secret", "Trash secret body"))

        val selected =
            listOf(
                InboxStarredMessageItem("sms:912", 101L, "+14155550101", "Aarav", "Short2", 1_796_410_000_000L),
                InboxStarredMessageItem("sms:913", 303L, "+14155550303", "Vault Secret", "Secret Vault Preview", 1_796_405_000_000L),
                InboxStarredMessageItem("sms:911", 101L, "+14155550101", "Aarav", "Short1", 1_796_400_000_000L),
                InboxStarredMessageItem("sms:914", 304L, "+14155550304", "Trash Secret", "Secret Trash Preview", 1_796_408_000_000L),
            )

        val combined = loadStarredMessagesBatchText(db, selected, Dispatchers.IO)
        assertEquals("$longBody1\n\n$longBody2", combined)
        assertFalse(combined.contains("Vault"))
        assertFalse(combined.contains("Trash"))
    } finally {
        db.close()
    }
}

private fun verifyStarredSelectionRecompositionIsolation(composeRule: ComposeTestRule) {
    val items = sampleStarredMessagesForUi()
    val rootCompositions = AtomicInteger(0)
    val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()
    onInboxHomeScreenComposedForTest = { rootCompositions.incrementAndGet() }
    onInboxStarredMessageRowComposedForTest = { id ->
        rowCompositions.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
    }
    try {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            launchStarredInboxHost(
                composeRule = composeRule,
                scenario = scenario,
                threads = sampleThreadsForStarredMessageUi(),
                starredIndex = StarredMessageThreadIndex(threadIds = setOf(11L, 12L)),
                starredMessagesProvider = { items },
            )

            composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:502")).performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertIsDisplayed()

            val rootAfterFirst = rootCompositions.get()
            val row1AfterFirst = rowCompositions["sms:502"]?.get() ?: 0
            val row2AfterFirst = rowCompositions["sms:501"]?.get() ?: 0
            val row3AfterFirst = rowCompositions["mms:801"]?.get() ?: 0

            composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:501")).performClick()
            composeRule.waitForIdle()

            assertEquals("InboxHomeScreen root must not recompose on second starred row toggle", rootAfterFirst, rootCompositions.get())
            assertEquals("Already-selected starred row must skip recomposition", row1AfterFirst, rowCompositions["sms:502"]?.get() ?: 0)
            assertEquals("Toggled second starred row must recompose once", row2AfterFirst + 1, rowCompositions["sms:501"]?.get() ?: 0)
            assertEquals("Unselected third starred row must skip recomposition", row3AfterFirst, rowCompositions["mms:801"]?.get() ?: 0)
        }
    } finally {
        onInboxHomeScreenComposedForTest = null
        onInboxStarredMessageRowComposedForTest = null
    }
}

private suspend fun verifyLoadStarredMessagesBatchResultOutcomes(context: Context) {
    val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
    try {
        val metaDao = db.vaultTrashDao()
        val ftsDao = db.boundedMessageQueryDao()

        val plainId =
            metaDao.insertMessageMeta(
                metaEntity(101L, "+14155550101", 951L, 1_796_400_000_000L, displayTitle = "Aarav", previewSummary = "Plain preview"),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(plainId, "+14155550101", "Aarav", "Dinner at 7pm"))

        val otpId =
            metaDao.insertMessageMeta(
                metaEntity(101L, "AD-HDFCBK-S", 952L, 1_796_410_000_000L, displayTitle = "HDFC", previewSummary = "OTP preview"),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(otpId, "AD-HDFCBK-S", "HDFC", "Your OTP is 849201. Do not share."))

        val vaultId =
            metaDao.insertMessageMeta(
                metaEntity(
                    303L,
                    "+14155550303",
                    953L,
                    1_796_420_000_000L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    displayTitle = "Vault",
                    previewSummary = "Secret",
                ),
            )
        ftsDao.upsertFtsEntry(MessageSearchFtsEntity(vaultId, "+14155550303", "Vault", "Vault only"))

        val plainItem = InboxStarredMessageItem("sms:951", 101L, "+14155550101", "Aarav", "Plain preview", 1_796_400_000_000L)
        val otpItem = InboxStarredMessageItem("sms:952", 101L, "AD-HDFCBK-S", "HDFC", "OTP preview", 1_796_410_000_000L)
        val vaultItem = InboxStarredMessageItem("sms:953", 303L, "+14155550303", "Vault", "Secret", 1_796_420_000_000L)

        // Plain-only batch -> Ready(containsOtp = false)
        val plainResult = loadStarredMessagesBatchResult(db, listOf(plainItem), Dispatchers.IO)
        assertTrue(plainResult is StarredMessagesBatchLoadResult.Ready)
        plainResult as StarredMessagesBatchLoadResult.Ready
        assertEquals("Dinner at 7pm", plainResult.text)
        assertFalse(plainResult.containsOtp)
        assertEquals(1, plainResult.copiedCount)

        // Mixed plain + OTP + Vault batch -> Vault excluded, containsOtp = true, copiedCount = 2
        val mixedResult = loadStarredMessagesBatchResult(db, listOf(otpItem, vaultItem, plainItem), Dispatchers.IO)
        assertTrue(mixedResult is StarredMessagesBatchLoadResult.Ready)
        mixedResult as StarredMessagesBatchLoadResult.Ready
        assertEquals("Dinner at 7pm\n\nYour OTP is 849201. Do not share.", mixedResult.text)
        assertTrue(mixedResult.containsOtp)
        assertEquals(2, mixedResult.copiedCount)

        // Vault-only batch -> Unavailable
        val unavailableResult = loadStarredMessagesBatchResult(db, listOf(vaultItem), Dispatchers.IO)
        assertEquals(StarredMessagesBatchLoadResult.Unavailable, unavailableResult)
    } finally {
        db.close()
    }

    // Simulated SQLCipher/SQLite read error -> ReadError
    val failingDb = io.mockk.mockk<PrivateSmsDatabase>()
    io.mockk.every { failingDb.openHelper } throws android.database.sqlite.SQLiteException("Simulated SQLCipher read error")
    val readErrorResult =
        loadStarredMessagesBatchResult(
            failingDb,
            listOf(InboxStarredMessageItem("sms:951", 101L, "+14155550101", "Aarav", "Plain preview", 1_796_400_000_000L)),
            Dispatchers.IO,
        )
    assertEquals(StarredMessagesBatchLoadResult.ReadError, readErrorResult)
}

private fun verifyStarredWithResultFailurePreservationAndOtpClipboard(
    composeRule: ComposeTestRule,
    context: Context,
) {
    val otpStarred =
        InboxStarredMessageItem(
            messageId = "sms:701",
            threadId = 11L,
            senderAddress = "AD-HDFCBK-S",
            senderDisplayName = "HDFC Bank",
            bodySnippet = "Your OTP is 492817 for login",
            timestampEpochMs = 1_796_430_000_000L,
            formattedTimestamp = "Now",
        )
    val plainStarred =
        InboxStarredMessageItem(
            messageId = "sms:702",
            threadId = 11L,
            senderAddress = "+919876543210",
            senderDisplayName = "Aarav",
            bodySnippet = "See you at 5pm",
            timestampEpochMs = 1_796_420_000_000L,
            formattedTimestamp = "10m",
        )
    val items = listOf(otpStarred, plainStarred)
    verifyStarredWithResultSelectionPreservation(composeRule, items)
    verifyStarredDefaultCopyOtpClipboardProtection(composeRule, context, items)
}

private fun verifyStarredWithResultSelectionPreservation(
    composeRule: ComposeTestRule,
    items: List<InboxStarredMessageItem>,
) {
    var shouldSucceedCopy = false
    var shouldSucceedForward = false
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        MySmsTheme(themePreference = ThemePreference.LIGHT) {
                            InboxHomeScreen(
                                appName = "PrivateSMS",
                                isSmsRoleHeld = true,
                                sortingState = InboxSortingState.UpToDate(categorizedMessages = 2),
                                onOpenSettingsClick = {},
                                threads = sampleThreadsForStarredMessageUi(),
                                starredMessageIndex = StarredMessageThreadIndex(threadIds = setOf(11L)),
                                starredMessages = items,
                                defaultInboxTab = InboxFilterTab.STARRED,
                                onCopyStarredMessagesWithResult = { _, onSuccess ->
                                    if (shouldSucceedCopy) onSuccess()
                                },
                                onForwardStarredMessagesWithResult = { _, onSuccess ->
                                    if (shouldSucceedForward) onSuccess()
                                },
                            )
                        }
                    }
                },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:701")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_FORWARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertIsDisplayed()

        shouldSucceedCopy = true
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:701")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        shouldSucceedForward = true
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_FORWARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_TOP_BAR).assertDoesNotExist()
    }
}

private fun verifyStarredDefaultCopyOtpClipboardProtection(
    composeRule: ComposeTestRule,
    context: Context,
    items: List<InboxStarredMessageItem>,
) {
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        MySmsTheme(themePreference = ThemePreference.LIGHT) {
                            InboxHomeScreen(
                                appName = "PrivateSMS",
                                isSmsRoleHeld = true,
                                sortingState = InboxSortingState.UpToDate(categorizedMessages = 2),
                                onOpenSettingsClick = {},
                                threads = sampleThreadsForStarredMessageUi(),
                                starredMessageIndex = StarredMessageThreadIndex(threadIds = setOf(11L)),
                                starredMessages = items,
                                defaultInboxTab = InboxFilterTab.STARRED,
                                otpClipboardAutoClearSeconds = 60,
                            )
                        }
                    }
                },
            )
        }
        composeRule.waitForIdle()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:701")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:702")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).performClick()
        composeRule.waitForIdle()
        val otpExtras = clipboard.primaryClip?.description?.extras
        assertTrue(
            "Expected ClipDescription.EXTRA_IS_SENSITIVE == true for starred batch containing OTP",
            otpExtras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )

        composeRule.onNodeWithTag(InboxTestTags.starredMessageRow("sms:702")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON).performClick()
        composeRule.waitForIdle()
        val plainExtras = clipboard.primaryClip?.description?.extras
        assertFalse(
            "Expected ClipDescription.EXTRA_IS_SENSITIVE == false for plain-only starred batch",
            plainExtras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
    }
}
