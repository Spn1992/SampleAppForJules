package com.mysmsapp.privatesms

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxUnreadWidgetTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        InboxUnreadWidgetProvider.testStateLoader = null
        UpcomingBillsWidgetProvider.testStateLoader = null
        db.close()
    }

    @Test
    fun manifestDeclaresExportedInboxUnreadWidgetProviderWithMetadata() {
        val pm = context.packageManager
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName)
        val receivers = pm.queryBroadcastReceivers(intent, PackageManager.GET_META_DATA)
        val match = receivers.firstOrNull { it.activityInfo.name == InboxUnreadWidgetProvider::class.java.name }
        assertNotNull("InboxUnreadWidgetProvider must be registered for APPWIDGET_UPDATE", match)
        assertTrue("InboxUnreadWidgetProvider must be exported", match!!.activityInfo.exported)
        val metaRes = match.activityInfo.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER, 0) ?: 0
        assertEquals(R.xml.inbox_unread_widget_info, metaRes)
    }

    @Test
    fun loadStateFiltersOutVaultedTrashedMutedBlockedAndCapsAtFiveUnreadRows() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            seedFilterTestData(db, now)

            val filter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                )
            val contacts =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address == "+15550000007") {
                            ContactSummary(displayName = "Alice", phoneNumber = address)
                        } else {
                            null
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = filter,
                            contactsResolver = contacts,
                            previewPreferencesStore = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao()),
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )

            assertTrue("Expected Content state, got $state", state is InboxUnreadWidgetState.Content)
            val content = state as InboxUnreadWidgetState.Content
            assertEquals(7, content.totalUnreadThreads)
            assertEquals(MAX_WIDGET_UNREAD_ROWS, content.rows.size)
            assertEquals(listOf(7L, 6L, 5L, 4L, 3L), content.rows.map { it.threadId })
            assertEquals("Alice", content.rows.first().displayTitle)
            assertFalse(content.rows.any { it.threadId in setOf(20L, 30L, 40L, 50L, 60L) })
        }

    @Test
    fun wholeAppLockRedactsAllSenderNamesAndSnippetsInRemoteViews() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = true)
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    sampleSummary(
                        threadId = 1L,
                        sender = "SecretBank",
                        snippet = "Your OTP is 987654",
                        timestampMs = 1_760_000_000_000L,
                        unreadCount = 2,
                    ),
                ),
            )
            val filter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao())

            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = filter,
                        ),
                )
            assertEquals(InboxUnreadWidgetState.Locked, state)
            assertEquals(
                InboxUnreadWidgetState.Locked,
                loadInboxUnreadWidgetState(
                    isUserUnlocked = false,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = newUnlockedAuthSession(appLockEnabled = false),
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = filter,
                        ),
                ),
            )

            val remoteViews = InboxUnreadWidgetRenderer.buildRemoteViews(context, state)
            assertRedactedWidgetView(
                context = context,
                inflated = remoteViews.apply(context, FrameLayout(context)),
                expectedTitleRes = R.string.widget_locked_title,
                expectedSubtitleRes = R.string.widget_locked_subtitle,
                expectComposeVisible = false,
            )
        }

    @Test
    fun emptyStateRendersAllCaughtUpAndKeepsComposeVisible() {
        val remoteViews = InboxUnreadWidgetRenderer.buildRemoteViews(context, InboxUnreadWidgetState.Empty)
        val inflated = remoteViews.apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_empty_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_rows_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_locked_container).visibility)
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_compose_button).visibility)
    }

    @Test
    fun widgetIntentsMatchMainActivityConversationAndComposeContracts() {
        val composeIntent = InboxUnreadWidgetRenderer.buildComposeIntent(context)
        assertEquals(ComponentName(context, MainActivity::class.java), composeIntent.component)
        assertTrue(composeIntent.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false))
        val composeSnapshot = snapshotComposeIntentForValidation(composeIntent)
        assertNotNull(composeSnapshot)
        assertNotNull(validateComposeIntentSnapshot(composeSnapshot!!))

        val row =
            InboxWidgetRow(
                threadKey = "thread:42",
                threadId = 42L,
                senderAddress = "+15551234567",
                displayTitle = "Bob",
                snippet = "Hello there",
                timestampEpochMs = 1_760_000_000_000L,
                unreadCount = 3,
            )
        val conversationIntent = InboxUnreadWidgetRenderer.buildConversationIntent(context, row)
        assertEquals(ComponentName(context, MainActivity::class.java), conversationIntent.component)
        assertTrue(conversationIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals(42L, conversationIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
        assertEquals("+15551234567", conversationIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
    }

    @Test
    @Suppress("LongMethod")
    fun loadStateUsesBoundedConstantSqlQueriesAndNeverCallsGetAllAt2000ReadAnd100UnreadThreads() =
        runBlocking {
            val sqlCount = AtomicInteger(0)
            val dmlPrefixes = listOf("SELECT", "INSERT", "UPDATE", "DELETE")
            val countingDb =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .setQueryCallback(
                        { sql, _ ->
                            val normalized = sql.trim().uppercase()
                            if (dmlPrefixes.any { normalized.startsWith(it) }) {
                                sqlCount.incrementAndGet()
                            }
                        },
                        Runnable::run,
                    ).build()
            try {
                val now = 1_760_000_000_000L
                val auth = newUnlockedAuthSession(appLockEnabled = false)
                val readSummaries =
                    (1..2_000).map { i ->
                        sampleSummary(
                            threadId = 10_000L + i,
                            sender = "+1555100${i.toString().padStart(4, '0')}",
                            snippet = "Read message #$i",
                            timestampMs = now - i * 1_000L,
                            unreadCount = 0,
                        )
                    }
                countingDb.inboxThreadSummaryDao().upsertInChunks(readSummaries)

                val initialTenUnread =
                    (1..10).map { i ->
                        sampleSummary(
                            threadId = i.toLong(),
                            sender = "+1555200${i.toString().padStart(4, '0')}",
                            snippet = "Unread message #$i",
                            timestampMs = now + i * 1_000L,
                            unreadCount = 1,
                        )
                    }
                countingDb.inboxThreadSummaryDao().upsertInChunks(initialTenUnread)

                val realSummaryDao = countingDb.inboxThreadSummaryDao()
                val noGetAllSummaryDao =
                    object : InboxThreadSummaryDao by realSummaryDao {
                        override suspend fun getAll(): List<InboxThreadSummaryEntity> =
                            throw AssertionError("loadInboxUnreadWidgetState must not call inboxThreadSummaryDao.getAll()")

                        override suspend fun getUnreadSummaries() = realSummaryDao.getUnreadSummaries()
                    }
                val filter =
                    MessageNotificationPrivacyFilter(
                        dao = countingDb.vaultTrashDao(),
                        threadTriageStateDao = countingDb.threadTriageStateDao(),
                        blockRuleMatcher = BlockRuleMatcher(countingDb.blockRuleDao(), countingDb.trustedSenderDao()),
                        conversationNotificationPreferenceDao = countingDb.conversationNotificationPreferenceDao(),
                        appMetadataDao = countingDb.appMetadataDao(),
                        clockMillis = { now },
                    )

                sqlCount.set(0)
                val state10 =
                    loadInboxUnreadWidgetState(
                        isUserUnlocked = true,
                        dependencies =
                            InboxUnreadWidgetDependencies(
                                authSessionManager = auth,
                                inboxThreadSummaryDao = noGetAllSummaryDao,
                                privacyFilter = filter,
                            ),
                    )
                val queriesAt10Unread = sqlCount.get()
                assertTrue(state10 is InboxUnreadWidgetState.Content)
                assertEquals(10, (state10 as InboxUnreadWidgetState.Content).totalUnreadThreads)
                assertTrue("Expected <= 12 SQL queries at 10 unread, got $queriesAt10Unread", queriesAt10Unread <= 12)

                // Seed 90 more unread threads (total: 2,000 read + 100 unread, including SMS + MMS + restricted)
                val extraNinetyUnread =
                    (11..100).map { i ->
                        sampleSummary(
                            threadId = i.toLong(),
                            sender = "+1555200${i.toString().padStart(4, '0')}",
                            snippet = "Unread message #$i",
                            timestampMs = now + i * 1_000L,
                            unreadCount = 2,
                        ).copy(latestMessageIsMms = i % 10 == 0)
                    }
                countingDb.inboxThreadSummaryDao().upsertInChunks(extraNinetyUnread)
                countingDb.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(100L, "+15552000100", now))
                countingDb.threadTriageStateDao().upsert(ThreadTriageStateEntity("thread:99", isMuted = true, updatedAtMillis = now))
                countingDb.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "block-98",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+15552000098",
                        normalizedPattern = "+15552000098",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )

                sqlCount.set(0)
                val startNs = System.nanoTime()
                val state100 =
                    loadInboxUnreadWidgetState(
                        isUserUnlocked = true,
                        dependencies =
                            InboxUnreadWidgetDependencies(
                                authSessionManager = auth,
                                inboxThreadSummaryDao = noGetAllSummaryDao,
                                privacyFilter = filter,
                            ),
                    )
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                val queriesAt100Unread = sqlCount.get()

                assertTrue(state100 is InboxUnreadWidgetState.Content)
                val content100 = state100 as InboxUnreadWidgetState.Content
                assertEquals(97, content100.totalUnreadThreads)
                assertEquals(listOf(97L, 96L, 95L, 94L, 93L), content100.rows.map { it.threadId })
                assertTrue(
                    "Expected <= 12 SQL queries at 100 unread (got $queriesAt100Unread, 10-unread was $queriesAt10Unread, ${elapsedMs}ms)",
                    queriesAt100Unread <= 12,
                )
            } finally {
                countingDb.close()
            }
        }

    @Test
    fun keysetPagingHandlesOver128UnreadThreadsWithHeavyFilteringExact99And99PlusOverflow() =
        runBlocking {
            verifyKeysetPagingOver128UnreadThreads(context)
        }

    @Test
    fun widgetTimestampFormatsWithin24HoursFor12And24HourClocksAndRespectsZeroGuard() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val originalTime1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        val utc = ZoneId.of("UTC")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            Locale.setDefault(Locale.US)
            val millisPerDay = 24L * 60L * 60L * 1000L
            val messageMs = ZonedDateTime.of(2026, 5, 15, 14, 5, 0, 0, utc).toInstant().toEpochMilli()
            val state =
                InboxUnreadWidgetState.Content(
                    totalUnreadThreads = 3,
                    rows =
                        listOf(
                            widgetTimestampRow(1L, 0L),
                            widgetTimestampRow(2L, messageMs),
                            widgetTimestampRow(3L, -5L),
                        ),
                )

            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            val inflated24 =
                InboxUnreadWidgetRenderer
                    .buildRemoteViews(context = context, state = state, nowEpochMs = messageMs + millisPerDay - 1L)
                    .apply(context, FrameLayout(context))
            assertEquals("", inflated24.findViewById<TextView>(R.id.widget_row_0_time).text.toString())
            assertEquals("14:05", inflated24.findViewById<TextView>(R.id.widget_row_1_time).text.toString())
            assertEquals("", inflated24.findViewById<TextView>(R.id.widget_row_2_time).text.toString())

            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
            val inflated12 =
                InboxUnreadWidgetRenderer
                    .buildRemoteViews(context = context, state = state, nowEpochMs = messageMs + millisPerDay - 1L)
                    .apply(context, FrameLayout(context))
            assertEquals("", inflated12.findViewById<TextView>(R.id.widget_row_0_time).text.toString())
            assertEquals("2:05 PM", inflated12.findViewById<TextView>(R.id.widget_row_1_time).text.toString())
            assertEquals("", inflated12.findViewById<TextView>(R.id.widget_row_2_time).text.toString())
        } finally {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTime1224)
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun widgetTimestampSwitchesToLocalizedDateAt24HourBoundary() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val utc = ZoneId.of("UTC")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val millisPerDay = 24L * 60L * 60L * 1000L
            val messageMs = ZonedDateTime.of(2026, 5, 15, 14, 5, 0, 0, utc).toInstant().toEpochMilli()
            val state = InboxUnreadWidgetState.Content(totalUnreadThreads = 1, rows = listOf(widgetTimestampRow(1L, messageMs)))

            listOf(Locale.US, Locale.FRANCE).forEach { locale ->
                Locale.setDefault(locale)
                val inflated =
                    InboxUnreadWidgetRenderer
                        .buildRemoteViews(context = context, state = state, nowEpochMs = messageMs + millisPerDay)
                        .apply(context, FrameLayout(context))
                val expectedDate =
                    Instant
                        .ofEpochMilli(messageMs)
                        .atZone(utc)
                        .format(DateTimeFormatter.ofPattern("MMM d", locale))
                assertEquals(expectedDate, inflated.findViewById<TextView>(R.id.widget_row_0_time).text.toString())
            }
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun fiveBackToBackAppWidgetUpdateBroadcastsCoalesceAndFinishEveryPendingResult() =
        runBlocking {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
            InboxUnreadWidgetProvider.testStateLoader = { InboxUnreadWidgetState.Empty }
            val widgetId =
                shadowWidgetManager.createWidget(
                    InboxUnreadWidgetProvider::class.java,
                    R.layout.widget_inbox_unread,
                )
            withTimeout(5_000L) {
                InboxUnreadWidgetProvider.activeUpdateJobForTesting?.join()
            }

            val firstStarted = CompletableDeferred<Unit>()
            val releaseLast = CompletableDeferred<Unit>()
            val startedCount = AtomicInteger(0)
            val completedCount = AtomicInteger(0)

            InboxUnreadWidgetProvider.testStateLoader = { _ ->
                val callIndex = startedCount.incrementAndGet()
                if (callIndex == 1) {
                    firstStarted.complete(Unit)
                }
                releaseLast.await()
                completedCount.incrementAndGet()
                InboxUnreadWidgetState.Empty
            }

            val pendingResults = mutableListOf<BroadcastReceiver.PendingResult>()
            val widgetIds = intArrayOf(widgetId)
            val updateIntent =
                Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds)
                }

            repeat(5) { index ->
                val provider = InboxUnreadWidgetProvider()
                val pendingResult = createPendingResult(Activity.RESULT_OK)
                attachPendingResult(provider, pendingResult)
                pendingResults += pendingResult
                provider.onReceive(context, updateIntent)
                if (index == 0) {
                    withTimeout(2_000L) { firstStarted.await() }
                }
            }

            releaseLast.complete(Unit)
            withTimeout(5_000L) {
                InboxUnreadWidgetProvider.activeUpdateJobForTesting?.join()
            }

            val deadline = System.currentTimeMillis() + 3_000L
            while (pendingResults.any { !isPendingResultFinished(it) } && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            pendingResults.forEachIndexed { idx, result ->
                assertTrue("PendingResult #$idx must be finished even when superseded", isPendingResultFinished(result))
            }
            assertEquals("Only the latest coalesced broadcast should complete widget rendering", 1, completedCount.get())
        }

    @Test
    fun hideOtpCodesMasksOtpSnippetsWhilePreservingNonOtpText() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    sampleSummary(1L, "AD-HDFCBK-S", "Use OTP 739104 to verify your login.", now + 2_000L, 1),
                    sampleSummary(2L, "+15550000002", "Dinner at 7pm near Gate 4", now + 1_000L, 1),
                ),
            )
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                            previewPreferencesStore = store,
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )

            assertTrue(state is InboxUnreadWidgetState.Content)
            val content = state as InboxUnreadWidgetState.Content
            assertEquals("Use OTP •••••• to verify your login.", content.rows[0].snippet)
            assertEquals("Dinner at 7pm near Gate 4", content.rows[1].snippet)

            val inflated = InboxUnreadWidgetRenderer.buildRemoteViews(context, content).apply(context, FrameLayout(context))
            val renderedSnippet = inflated.findViewById<TextView>(R.id.widget_row_0_snippet).text.toString()
            assertFalse("OTP must not leak into widget RemoteViews", renderedSnippet.contains("739104"))
            assertTrue(renderedSnippet.contains("••••••"))
        }

    @Test
    fun showFullPreviewsLeavesOtpSnippetsUnmasked() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(sampleSummary(1L, "AD-HDFCBK-S", "Use OTP 739104 to verify your login.", now, 1)),
            )
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = now,
            )

            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                            previewPreferencesStore = store,
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )

            val content = state as InboxUnreadWidgetState.Content
            assertEquals("Use OTP 739104 to verify your login.", content.rows.single().snippet)
        }

    @Test
    fun showSenderOnlyKeepsSenderNamesAndReplacesSnippetsWithRedactedPlaceholder() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    sampleSummary(1L, "AD-HDFCBK-S", "Use OTP 739104 to verify your login.", now + 2_000L, 2),
                    sampleSummary(2L, "+15550000002", "Dinner at 7pm near Gate 4", now + 1_000L, 1),
                ),
            )
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY.name,
                nowMillis = now,
            )

            val expectedPlaceholder = context.getString(R.string.widget_redacted_snippet_placeholder)
            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                            previewPreferencesStore = store,
                            threadTriageStateDao = db.threadTriageStateDao(),
                            redactedSnippetPlaceholder = expectedPlaceholder,
                        ),
                )

            assertTrue(state is InboxUnreadWidgetState.Content)
            val content = state as InboxUnreadWidgetState.Content
            assertEquals(2, content.totalUnreadThreads)
            assertEquals(2, content.rows.size)
            assertEquals("AD-HDFCBK-S", content.rows[0].displayTitle)
            assertEquals(expectedPlaceholder, content.rows[0].snippet)
            assertEquals("+15550000002", content.rows[1].displayTitle)
            assertEquals(expectedPlaceholder, content.rows[1].snippet)

            val inflated = InboxUnreadWidgetRenderer.buildRemoteViews(context, content).apply(context, FrameLayout(context))
            val renderedSender0 = inflated.findViewById<TextView>(R.id.widget_row_0_sender).text.toString()
            val renderedSnippet0 = inflated.findViewById<TextView>(R.id.widget_row_0_snippet).text.toString()
            val renderedSender1 = inflated.findViewById<TextView>(R.id.widget_row_1_sender).text.toString()
            val renderedSnippet1 = inflated.findViewById<TextView>(R.id.widget_row_1_snippet).text.toString()

            assertEquals("AD-HDFCBK-S", renderedSender0)
            assertEquals(expectedPlaceholder, renderedSnippet0)
            assertFalse("OTP must not leak in SHOW_SENDER_ONLY widget", renderedSnippet0.contains("739104"))
            assertFalse("Raw text must not leak in SHOW_SENDER_ONLY widget", renderedSnippet0.contains("verify"))
            assertEquals("+15550000002", renderedSender1)
            assertEquals(expectedPlaceholder, renderedSnippet1)
            assertFalse("Raw text must not leak in SHOW_SENDER_ONLY widget", renderedSnippet1.contains("Dinner"))
        }

    @Test
    fun hideSenderAndContentRedactsWidgetToPreviewsHiddenWithComposeVisible() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(sampleSummary(1L, "SecretBank", "Your OTP is 987654", now, 2)),
            )
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                nowMillis = now,
            )

            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                            previewPreferencesStore = store,
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )

            assertEquals(InboxUnreadWidgetState.PreviewsHidden, state)
            assertRedactedWidgetView(
                context = context,
                inflated = InboxUnreadWidgetRenderer.buildRemoteViews(context, state).apply(context, FrameLayout(context)),
                expectedTitleRes = R.string.widget_previews_hidden_title,
                expectedSubtitleRes = R.string.widget_previews_hidden_subtitle,
                expectComposeVisible = true,
            )
        }

    @Test
    fun previewPreferencesStoreErrorFailsClosedToLoadErrorAndRethrowsCancellation() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(sampleSummary(1L, "SecretBank", "Your OTP is 987654", now, 1)),
            )
            val failingStore = throwingPreviewPreferencesStore(IllegalStateException("db unreadable"))
            val state =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                            previewPreferencesStore = failingStore,
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )
            assertEquals(InboxUnreadWidgetState.LoadError, state)
            assertRedactedWidgetView(
                context = context,
                inflated = InboxUnreadWidgetRenderer.buildRemoteViews(context, state).apply(context, FrameLayout(context)),
                expectedTitleRes = R.string.widget_load_error_title,
                expectedSubtitleRes = R.string.widget_load_error_subtitle,
                expectComposeVisible = false,
            )

            val cancelledStore = throwingPreviewPreferencesStore(CancellationException("cancelled"))
            try {
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                            previewPreferencesStore = cancelledStore,
                            threadTriageStateDao = db.threadTriageStateDao(),
                        ),
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected cancellation propagation.
            }
        }

    @Test
    fun providerResolveWidgetStateReturnsLoadErrorOnFailureAndRethrowsCancellation() =
        runBlocking {
            val provider = InboxUnreadWidgetProvider()
            val errorState =
                provider.resolveWidgetState(context, isUserUnlocked = true) { _, _ ->
                    throw IllegalStateException("transient db failure")
                }
            assertEquals(InboxUnreadWidgetState.LoadError, errorState)

            try {
                provider.resolveWidgetState(context, isUserUnlocked = true) { _, _ ->
                    throw CancellationException("cancelled")
                }
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected cancellation propagation.
            }
        }

    @Test
    fun archivedUnreadThreadsAreExcludedFromWidgetRowsAndCount() =
        runBlocking {
            val auth = newUnlockedAuthSession(appLockEnabled = false)
            val now = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    sampleSummary(1L, "+15550000001", "Visible unread", now + 1_000L, 1),
                    sampleSummary(2L, "+15550000002", "Archived unread", now + 2_000L, 3),
                ),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:2", isArchived = true, updatedAtMillis = now),
            )

            val deps =
                InboxUnreadWidgetDependencies(
                    authSessionManager = auth,
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                    previewPreferencesStore = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao()),
                    threadTriageStateDao = db.threadTriageStateDao(),
                )
            val content = loadInboxUnreadWidgetState(isUserUnlocked = true, dependencies = deps) as InboxUnreadWidgetState.Content
            assertEquals(1, content.totalUnreadThreads)
            assertEquals(listOf(1L), content.rows.map { it.threadId })

            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:1", isArchived = true, updatedAtMillis = now + 1_000L),
            )
            assertEquals(InboxUnreadWidgetState.Empty, loadInboxUnreadWidgetState(isUserUnlocked = true, dependencies = deps))
        }

    @Test
    fun interactiveWidgetTargetsEnforce48dpMinHeightAndNativeComposeButtonRole() {
        assertInteractiveWidgetTouchTargetsAndComposeRole(context)
    }

    @Test
    fun badgesSetSingularPluralAndOverflowContentDescriptionsAndClearStaleLabels() {
        assertBadgeContentDescriptionsAndClearing(context)
    }

    @Test
    fun directBootLockedRedactsSynchronouslyAndProviderHooksStayIsolatedFromBillsWidget() =
        runBlocking {
            val userManager = context.getSystemService(UserManager::class.java)
            val shadowUserManager = Shadows.shadowOf(userManager)
            shadowUserManager.setUserUnlocked(false)
            try {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
                val widgetId =
                    shadowWidgetManager.createWidget(
                        InboxUnreadWidgetProvider::class.java,
                        R.layout.widget_inbox_unread,
                    )
                val view = shadowWidgetManager.getViewFor(widgetId)
                assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_locked_container).visibility)
                assertNull("Direct Boot locked update must not launch async job", InboxUnreadWidgetProvider.activeUpdateJobForTesting)
            } finally {
                shadowUserManager.setUserUnlocked(true)
            }

            val inboxGate = CompletableDeferred<Unit>()
            InboxUnreadWidgetProvider.testStateLoader = {
                inboxGate.await()
                InboxUnreadWidgetState.Empty
            }
            assertNull("Setting InboxUnread testStateLoader must not leak to UpcomingBills", UpcomingBillsWidgetProvider.testStateLoader)

            val appWidgetManager = AppWidgetManager.getInstance(context)
            val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
            val inboxId =
                shadowWidgetManager.createWidget(
                    InboxUnreadWidgetProvider::class.java,
                    R.layout.widget_inbox_unread,
                )
            val inboxJob = InboxUnreadWidgetProvider.activeUpdateJobForTesting
            assertNotNull("InboxUnread job should be active while suspended", inboxJob)
            assertNull(
                "UpcomingBills job must remain null when only InboxUnread updates",
                UpcomingBillsWidgetProvider.activeUpdateJobForTesting,
            )

            UpcomingBillsWidgetProvider.clearWidgetsForErasure(context)
            assertTrue("UpcomingBills erasure must not cancel InboxUnread job", inboxJob!!.isActive)

            inboxGate.complete(Unit)
            withTimeout(5_000L) {
                inboxJob.join()
            }
            assertNotNull(shadowWidgetManager.getViewFor(inboxId))
        }
}

private fun assertInteractiveWidgetTouchTargetsAndComposeRole(context: Context) {
    val minTouchTargetPx = (48 * context.resources.displayMetrics.density).toInt()
    val state =
        InboxUnreadWidgetState.Content(
            totalUnreadThreads = 1,
            rows = listOf(widgetTimestampRow(1L, 1_760_000_000_000L)),
        )
    val inflated = InboxUnreadWidgetRenderer.buildRemoteViews(context, state).apply(context, FrameLayout(context))

    val composeView = inflated.findViewById<View>(R.id.widget_compose_button)
    assertTrue("widget_compose_button must inflate as android.widget.Button", composeView is Button)
    val composeButton = composeView as Button
    assertTrue(
        "widget_compose_button minHeight (${composeButton.minHeight}px) must be >= ${minTouchTargetPx}px",
        composeButton.minHeight >= minTouchTargetPx,
    )
    assertTrue(
        "widget_compose_button minimumHeight (${composeButton.minimumHeight}px) must be >= ${minTouchTargetPx}px",
        composeButton.minimumHeight >= minTouchTargetPx,
    )
    assertFalse("widget_compose_button must disable all-caps styling", composeButton.isAllCaps)

    val titleView = inflated.findViewById<TextView>(R.id.widget_title)
    assertTrue(
        "widget_title minimumHeight (${titleView.minimumHeight}px) must be >= ${minTouchTargetPx}px",
        titleView.minimumHeight >= minTouchTargetPx,
    )

    listOf(
        R.id.widget_row_0,
        R.id.widget_row_1,
        R.id.widget_row_2,
        R.id.widget_row_3,
        R.id.widget_row_4,
    ).forEach { rowId ->
        val rowView = inflated.findViewById<View>(rowId)
        assertTrue(
            "Row $rowId minimumHeight (${rowView.minimumHeight}px) must be >= ${minTouchTargetPx}px",
            rowView.minimumHeight >= minTouchTargetPx,
        )
    }
}

private fun assertBadgeContentDescriptionsAndClearing(context: Context) {
    val now = 1_760_000_000_000L
    val singularState =
        InboxUnreadWidgetState.Content(
            totalUnreadThreads = 1,
            rows = listOf(widgetTimestampRow(1L, now).copy(unreadCount = 1)),
        )
    val inflated = InboxUnreadWidgetRenderer.buildRemoteViews(context, singularState, now).apply(context, FrameLayout(context))
    val headerBadge = inflated.findViewById<TextView>(R.id.widget_unread_count_badge)
    val rowBadges =
        listOf(
            inflated.findViewById<TextView>(R.id.widget_row_0_badge),
            inflated.findViewById<TextView>(R.id.widget_row_1_badge),
            inflated.findViewById<TextView>(R.id.widget_row_2_badge),
        )

    assertEquals("1", headerBadge.text.toString())
    assertEquals("1 unread conversation", headerBadge.contentDescription?.toString())
    assertEquals("1", rowBadges[0].text.toString())
    assertEquals("1 unread message", rowBadges[0].contentDescription?.toString())
    assertNull(rowBadges[1].contentDescription)

    val pluralAndOverflowState =
        InboxUnreadWidgetState.Content(
            totalUnreadThreads = 120,
            rows =
                listOf(
                    widgetTimestampRow(1L, now).copy(unreadCount = 3),
                    widgetTimestampRow(2L, now).copy(unreadCount = 105),
                    widgetTimestampRow(3L, now).copy(unreadCount = 1),
                ),
        )
    InboxUnreadWidgetRenderer.buildRemoteViews(context, pluralAndOverflowState, now).reapply(context, inflated)
    assertEquals("99+", headerBadge.text.toString())
    assertEquals("More than 99 unread conversations", headerBadge.contentDescription?.toString())
    assertEquals("3", rowBadges[0].text.toString())
    assertEquals("3 unread messages", rowBadges[0].contentDescription?.toString())
    assertEquals("99+", rowBadges[1].text.toString())
    assertEquals("More than 99 unread messages", rowBadges[1].contentDescription?.toString())
    assertEquals("1", rowBadges[2].text.toString())
    assertEquals("1 unread message", rowBadges[2].contentDescription?.toString())

    assertStaleBadgeDescriptionsCleared(context, inflated, pluralAndOverflowState, now)
}

private fun assertStaleBadgeDescriptionsCleared(
    context: Context,
    inflated: View,
    populatedState: InboxUnreadWidgetState.Content,
    now: Long,
) {
    val headerBadge = inflated.findViewById<TextView>(R.id.widget_unread_count_badge)
    val rowBadges =
        listOf(
            inflated.findViewById<TextView>(R.id.widget_row_0_badge),
            inflated.findViewById<TextView>(R.id.widget_row_1_badge),
            inflated.findViewById<TextView>(R.id.widget_row_2_badge),
        )
    val pluralHeaderState =
        InboxUnreadWidgetState.Content(
            totalUnreadThreads = 4,
            rows = listOf(widgetTimestampRow(1L, now).copy(unreadCount = 2)),
        )
    InboxUnreadWidgetRenderer.buildRemoteViews(context, pluralHeaderState, now).reapply(context, inflated)
    assertEquals("4", headerBadge.text.toString())
    assertEquals("4 unread conversations", headerBadge.contentDescription?.toString())
    assertEquals("2 unread messages", rowBadges[0].contentDescription?.toString())
    assertNull("Unused row 1 badge must clear stale contentDescription", rowBadges[1].contentDescription)
    assertNull("Unused row 2 badge must clear stale contentDescription", rowBadges[2].contentDescription)

    listOf(
        InboxUnreadWidgetState.Empty,
        InboxUnreadWidgetState.Locked,
        InboxUnreadWidgetState.PreviewsHidden,
        InboxUnreadWidgetState.LoadError,
    ).forEach { nonContentState ->
        InboxUnreadWidgetRenderer.buildRemoteViews(context, populatedState, now).reapply(context, inflated)
        InboxUnreadWidgetRenderer.buildRemoteViews(context, nonContentState, now).reapply(context, inflated)
        assertNull("Header badge contentDescription must be cleared in $nonContentState", headerBadge.contentDescription)
        rowBadges.forEachIndexed { idx, badge ->
            assertNull("Row $idx badge contentDescription must be cleared in $nonContentState", badge.contentDescription)
        }
    }
}

private fun assertRedactedWidgetView(
    context: Context,
    inflated: View,
    expectedTitleRes: Int,
    expectedSubtitleRes: Int,
    expectComposeVisible: Boolean,
) {
    assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_locked_container).visibility)
    assertEquals(
        context.getString(expectedTitleRes),
        inflated.findViewById<TextView>(R.id.widget_locked_title).text.toString(),
    )
    assertEquals(
        context.getString(expectedSubtitleRes),
        inflated.findViewById<TextView>(R.id.widget_locked_subtitle).text.toString(),
    )
    assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_rows_container).visibility)
    assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_unread_count_badge).visibility)
    val composeButton = inflated.findViewById<View>(R.id.widget_compose_button)
    if (expectComposeVisible) {
        assertEquals(View.VISIBLE, composeButton.visibility)
        assertTrue(composeButton.hasOnClickListeners())
    } else {
        assertEquals(View.GONE, composeButton.visibility)
    }
    assertEquals("", inflated.findViewById<TextView>(R.id.widget_row_0_sender).text.toString())
    assertEquals("", inflated.findViewById<TextView>(R.id.widget_row_0_snippet).text.toString())
}

private suspend fun seedFilterTestData(
    db: PrivateSmsDatabase,
    now: Long,
) {
    val summaries =
        buildList {
            for (i in 1..7) {
                add(sampleSummary(i.toLong(), "+1555000000$i", "Visible unread #$i", now + i * 1_000L, i))
            }
            add(sampleSummary(20L, "+15550000020", "Already read", now + 99_000L, 0))
            add(sampleSummary(30L, "+15550000030", "Secret vault text", now + 98_000L, 3))
            add(sampleSummary(40L, "+15550000040", "Trashed message", now + 97_000L, 2))
            add(sampleSummary(50L, "+15550000050", "Muted sender", now + 96_000L, 1))
            add(sampleSummary(60L, "SPAM-BLOCKED", "Blocked promo", now + 95_000L, 4))
        }
    db.inboxThreadSummaryDao().upsertAll(summaries)
    db.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(threadId = 30L, normalizedAddressKey = "+15550000030", lockedAtMillis = now),
    )
    db.vaultTrashDao().insertMessageMeta(
        MessageMetaEntity(
            protocol = MessageProtocol.SMS,
            providerMessageId = 140L,
            threadId = 40L,
            address = "+15550000040",
            displayTitle = "+15550000040",
            previewSummary = "Trashed message",
            isRead = false,
            timestampMillis = now + 97_000L,
            storageState = MessageStorageState.TRASH_OWNED,
            createdAtMillis = now,
            updatedAtMillis = now,
        ),
    )
    db.threadTriageStateDao().upsert(
        ThreadTriageStateEntity(threadKey = "thread:50", isMuted = true, updatedAtMillis = now),
    )
    db.blockRuleDao().upsertRule(
        BlockRuleEntity(
            ruleId = "block-rule-1",
            ruleType = BlockRuleType.SENDER.name,
            pattern = "SPAM-BLOCKED",
            normalizedPattern = "spam-blocked",
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        ),
    )
}

private fun throwingPreviewPreferencesStore(error: Throwable): NotificationPreviewPreferencesStore =
    object : NotificationPreviewPreferencesStore {
        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = emptyFlow()

        override suspend fun getMode(): NotificationPreviewPrivacyMode = throw error
    }

private fun createPendingResult(resultCode: Int): BroadcastReceiver.PendingResult =
    ReflectionHelpers.callConstructor(
        BroadcastReceiver.PendingResult::class.java,
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, resultCode),
        ReflectionHelpers.ClassParameter.from(String::class.java, null),
        ReflectionHelpers.ClassParameter.from(Bundle::class.java, null),
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
        ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        ReflectionHelpers.ClassParameter.from(IBinder::class.java, null),
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
    )

private fun attachPendingResult(
    receiver: BroadcastReceiver,
    pendingResult: BroadcastReceiver.PendingResult,
) {
    ReflectionHelpers.setField(receiver, "mPendingResult", pendingResult)
}

private fun isPendingResultFinished(pendingResult: BroadcastReceiver.PendingResult): Boolean =
    Shadow.extract<ShadowBroadcastPendingResult>(pendingResult).future.isDone

private fun widgetTimestampRow(
    threadId: Long,
    timestampEpochMs: Long,
): InboxWidgetRow =
    InboxWidgetRow(
        threadKey = "thread:$threadId",
        threadId = threadId,
        senderAddress = "+1555000000$threadId",
        displayTitle = "Sender $threadId",
        snippet = "Message $threadId",
        timestampEpochMs = timestampEpochMs,
        unreadCount = 1,
    )

private fun newUnlockedAuthSession(appLockEnabled: Boolean): VaultAuthSessionManager =
    VaultAuthSessionManager(
        pinStore = InMemoryVaultPinStore(),
        ioDispatcher = Dispatchers.Unconfined,
    ).apply {
        setAppLockEnabled(appLockEnabled)
    }

private fun sampleSummary(
    threadId: Long,
    sender: String,
    snippet: String,
    timestampMs: Long,
    unreadCount: Int,
): InboxThreadSummaryEntity =
    InboxThreadSummaryEntity(
        threadKey = "thread:$threadId",
        threadId = threadId,
        latestMessageRowId = 100L + threadId,
        latestMessageIsMms = false,
        senderAddress = sender,
        snippet = snippet,
        timestampEpochMs = timestampMs,
        latestMessageIsRead = unreadCount == 0,
        subId = 1,
        mmsDownloadState = "NOT_APPLICABLE",
        unreadCount = unreadCount,
        isOtp = false,
        hasAutoPayNotice = false,
        category = SmsCategory.PERSONAL.name,
        updatedAtEpochMs = timestampMs,
    )

private suspend fun verifyKeysetPagingOver128UnreadThreads(context: Context) {
    val auth = newUnlockedAuthSession(appLockEnabled = false)
    val now = 1_770_000_000_000L
    val sqlCount = AtomicInteger(0)
    val countingDb = buildCountingWidgetDb(context, sqlCount)
    try {
        seedPagedUnreadWidgetDataset(countingDb, now)
        val firstPageCalls = AtomicInteger(0)
        val nextPageCalls = AtomicInteger(0)
        val realSummaryDao = countingDb.inboxThreadSummaryDao()
        val dependencies =
            InboxUnreadWidgetDependencies(
                authSessionManager = auth,
                inboxThreadSummaryDao = wrapPagedOnlySummaryDao(realSummaryDao, firstPageCalls, nextPageCalls),
                privacyFilter = buildWidgetPrivacyFilter(countingDb, now),
                threadTriageStateDao = countingDb.threadTriageStateDao(),
            )

        sqlCount.set(0)
        val content99 = loadInboxUnreadWidgetState(true, dependencies) as InboxUnreadWidgetState.Content
        val queriesFor99 = sqlCount.get()
        assertEquals(99, content99.totalUnreadThreads)
        assertEquals(listOf(99L, 98L, 97L, 96L, 95L), content99.rows.map { it.threadId })
        assertEquals(1, firstPageCalls.get())
        assertEquals(1, nextPageCalls.get())
        assertTrue("Expected bounded SQL queries for 2 pages, got $queriesFor99", queriesFor99 <= 24)
        assertEquals("99", renderWidgetBadgeText(context, content99, now))

        // Add 120 newer visible unread threads so page 1 alone hits 99+ overflow without page 2.
        realSummaryDao.upsertInChunks(buildExtraVisibleSummaries(now))
        firstPageCalls.set(0)
        nextPageCalls.set(0)
        sqlCount.set(0)
        val contentOverflow = loadInboxUnreadWidgetState(true, dependencies) as InboxUnreadWidgetState.Content
        val queriesForOverflow = sqlCount.get()
        assertEquals(100, contentOverflow.totalUnreadThreads)
        assertEquals(listOf(340L, 339L, 338L, 337L, 336L), contentOverflow.rows.map { it.threadId })
        assertEquals(1, firstPageCalls.get())
        assertEquals(0, nextPageCalls.get())
        assertTrue("Expected <= 14 SQL queries for 99+ overflow, got $queriesForOverflow", queriesForOverflow <= 14)
        assertEquals("99+", renderWidgetBadgeText(context, contentOverflow, now))
    } finally {
        countingDb.close()
    }
}

private fun buildCountingWidgetDb(
    context: Context,
    sqlCount: AtomicInteger,
): PrivateSmsDatabase {
    val dmlPrefixes = listOf("SELECT", "INSERT", "UPDATE", "DELETE")
    return Room
        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .setQueryCallback(
            { sql, _ ->
                val normalized = sql.trim().uppercase()
                if (dmlPrefixes.any { normalized.startsWith(it) }) {
                    sqlCount.incrementAndGet()
                }
            },
            Runnable::run,
        ).build()
}

private suspend fun seedPagedUnreadWidgetDataset(
    db: PrivateSmsDatabase,
    now: Long,
) {
    val summaries =
        (1..220).map { i ->
            val ts = if (i in 101..105) now + 101_000L else now + i * 1_000L
            sampleSummary(
                threadId = i.toLong(),
                sender = "+1555300${i.toString().padStart(4, '0')}",
                snippet = "Unread paged #$i",
                timestampMs = ts,
                unreadCount = 1,
            )
        }
    db.inboxThreadSummaryDao().upsertInChunks(summaries)

    val triageDao = db.threadTriageStateDao()
    val vaultDao = db.vaultTrashDao()
    val blockDao = db.blockRuleDao()
    for (i in 100..139) {
        triageDao.upsert(ThreadTriageStateEntity("thread:$i", isArchived = true, updatedAtMillis = now))
    }
    for (i in 140..179) {
        triageDao.upsert(ThreadTriageStateEntity("thread:$i", isMuted = true, updatedAtMillis = now))
    }
    for (i in 180..209) {
        vaultDao.upsertVaultedThread(
            VaultedThreadEntity(i.toLong(), "+1555300${i.toString().padStart(4, '0')}", now),
        )
    }
    for (i in 210..220) {
        val sender = "+1555300${i.toString().padStart(4, '0')}"
        blockDao.upsertRule(
            BlockRuleEntity(
                ruleId = "block-paged-$i",
                ruleType = BlockRuleType.SENDER.name,
                pattern = sender,
                normalizedPattern = sender,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }
}

private fun wrapPagedOnlySummaryDao(
    realSummaryDao: InboxThreadSummaryDao,
    firstPageCalls: AtomicInteger,
    nextPageCalls: AtomicInteger,
): InboxThreadSummaryDao =
    object : InboxThreadSummaryDao by realSummaryDao {
        override suspend fun getAll(): List<InboxThreadSummaryEntity> =
            throw AssertionError("loadInboxUnreadWidgetState must not call getAll()")

        override suspend fun getUnreadSummaries() = throw AssertionError("loadInboxUnreadWidgetState must use bounded keyset paging")

        override suspend fun getUnreadSummaries(limit: Int) =
            realSummaryDao.getUnreadSummaries(limit).also { firstPageCalls.incrementAndGet() }

        override suspend fun getUnreadSummariesBefore(
            beforeTimestampEpochMs: Long,
            beforeThreadKey: String,
            limit: Int,
        ) = realSummaryDao
            .getUnreadSummariesBefore(beforeTimestampEpochMs, beforeThreadKey, limit)
            .also { nextPageCalls.incrementAndGet() }
    }

private fun buildWidgetPrivacyFilter(
    db: PrivateSmsDatabase,
    now: Long,
): MessageNotificationPrivacyFilter =
    MessageNotificationPrivacyFilter(
        dao = db.vaultTrashDao(),
        threadTriageStateDao = db.threadTriageStateDao(),
        blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
        conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
        appMetadataDao = db.appMetadataDao(),
        clockMillis = { now },
    )

private fun buildExtraVisibleSummaries(now: Long): List<InboxThreadSummaryEntity> =
    (221..340).map { i ->
        sampleSummary(
            threadId = i.toLong(),
            sender = "+1555400${i.toString().padStart(4, '0')}",
            snippet = "Newest unread #$i",
            timestampMs = now + i * 1_000L,
            unreadCount = 1,
        )
    }

private fun renderWidgetBadgeText(
    context: Context,
    content: InboxUnreadWidgetState.Content,
    now: Long,
): String =
    InboxUnreadWidgetRenderer
        .buildRemoteViews(context, content, nowEpochMs = now)
        .apply(context, FrameLayout(context))
        .findViewById<TextView>(R.id.widget_unread_count_badge)
        .text
        .toString()
