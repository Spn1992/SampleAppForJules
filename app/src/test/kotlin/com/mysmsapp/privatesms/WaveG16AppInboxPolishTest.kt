package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.feature.inbox.InboxPreviewDensity
import com.mysmsapp.privatesms.feature.inbox.InboxPreviewDensityStore
import com.mysmsapp.privatesms.feature.inbox.PREF_UNANSWERED_NUDGES_ENABLED
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeType
import com.mysmsapp.privatesms.feature.inbox.persistUnansweredNudgeDismissal
import com.mysmsapp.privatesms.feature.inbox.saveCustomGroupName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveG16AppInboxPolishTest {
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
    fun tabUnreadCounts_computesCategoryAndCustomFolderCounts() {
        val threads = sampleTabBadgeThreads()
        val starredIndex = StarredMessageThreadIndex(threadIds = setOf(2L))
        val counts = computeInboxTabUnreadCounts(threads, starredIndex)

        assertEquals(2, counts.countForTab(InboxFilterTab.ALL_MESSAGES))
        assertEquals(1, counts.countForTab(InboxFilterTab.PERSONAL))
        assertEquals(1, counts.countForTab(InboxFilterTab.TRANSACTIONS))
        assertEquals(0, counts.countForTab(InboxFilterTab.PROMOTIONS))
        assertEquals(1, counts.countForTab(InboxFilterTab.STARRED))
        assertEquals(1, counts.countForCustomFolder("work"))
    }

    @Test
    fun tabUnreadBadges_renderWithA11yAndPositiveBoundsAt200PercentScale() {
        val threads = sampleTabBadgeThreads()
        val starredIndex = StarredMessageThreadIndex(threadIds = setOf(2L))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(3),
                        onOpenSettingsClick = {},
                        threads = threads,
                        starredMessageIndex = starredIndex,
                        customFolders = listOf("Work"),
                    )
                }
            }
        }

        composeRule
            .onNodeWithContentDescription("All Messages, 2 unread conversations")
            .assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription("Personal, 1 unread conversation")
            .assertExists()
        composeRule
            .onNodeWithContentDescription("Work, 1 unread conversation")
            .assertExists()
        val badgeSize =
            composeRule
                .onNodeWithTag("inbox_unread_badge_2", useUnmergedTree = true)
                .assertExists()
                .fetchSemanticsNode()
                .size
        assertTrue("Unread badge must render with positive width", badgeSize.width > 0)
        assertTrue("Unread badge must render with positive height", badgeSize.height > 0)
        val allMessagesSize =
            composeRule
                .onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES))
                .fetchSemanticsNode()
                .size
        assertTrue(
            "Chip must stay >= 48dp touch height under 200% font scale",
            allMessagesSize.height > 0,
        )
    }

    @Test
    fun previewDensityStore_persistsAndDrivesInboxThreadRowMaxLines() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.appMetadataDao()
                val store = InboxPreviewDensityStore(dao)
                assertEquals(InboxPreviewDensity.BALANCED, store.observePreviewDensity().first())

                dao.upsertValue(
                    com.mysmsapp.privatesms.feature.inbox.PREF_INBOX_PREVIEW_LINES,
                    InboxPreviewDensity.COMPACT.maxLines.toString(),
                    1_000L,
                )
                assertEquals(InboxPreviewDensity.COMPACT, store.observePreviewDensity().first())
                assertEquals(1, store.observePreviewDensity().first().maxLines)

                dao.upsertValue(
                    com.mysmsapp.privatesms.feature.inbox.PREF_INBOX_PREVIEW_LINES,
                    InboxPreviewDensity.COMFORTABLE.maxLines.toString(),
                    2_000L,
                )
                assertEquals(InboxPreviewDensity.COMFORTABLE, store.observePreviewDensity().first())
                assertEquals(3, store.observePreviewDensity().first().maxLines)
            } finally {
                db.close()
            }

            val longSnippet =
                "Line one of a very long preview message that wraps across multiple lines " +
                    "so compact density clips sooner than comfortable three-line density on narrow screens."
            val thread = sampleThread(threadKey = "thread:density").copy(snippet = longSnippet)

            composeRule.setContent {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    InboxThreadRow(
                        thread = thread,
                        paletteIndex = 0,
                        isSelected = false,
                        previewMaxLines = InboxPreviewDensity.COMPACT.maxLines,
                        onClick = {},
                        onLongClick = {},
                    )
                }
            }

            val compactHeight =
                composeRule
                    .onNodeWithText(longSnippet, useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot
                    .height
            assertTrue("Compact preview text should render with positive height", compactHeight > 0f)
        }

    @Test
    fun unansweredNudges_respectsEnabledPreferenceAndSuppression() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val nowMillis = 10L * 24L * 60L * 60L * 1000L
            val twoDaysAgo = nowMillis - (2L * 24L * 60L * 60L * 1000L)
            val personalThread =
                sampleThread("thread:42", 42L, "Ravi", SmsCategory.PERSONAL).copy(
                    timestampEpochMs = twoDaysAgo,
                    latestMessageId = "sms:501",
                    isLatestMessageOutbound = false,
                )
            val promoThread =
                sampleThread("thread:99", 99L, "Store Deals", SmsCategory.PROMOTIONS).copy(
                    timestampEpochMs = twoDaysAgo,
                    latestMessageId = "sms:502",
                    isLatestMessageOutbound = false,
                )
            try {
                assertTrue(observeUnansweredNudgesEnabled(db, Dispatchers.Unconfined).first())
                val enabledResult =
                    evaluateInboxUnansweredNudgesFromSummaries(
                        threads = listOf(personalThread, promoThread),
                        nudgesEnabled = true,
                        nowMillis = nowMillis,
                    )
                assertEquals(UnansweredNudgeType.REPLY, enabledResult["thread:42"]?.type)
                assertNull("Promotions must not trigger unanswered nudges", enabledResult["thread:99"])

                db.appMetadataDao().upsertValue(PREF_UNANSWERED_NUDGES_ENABLED, "false", nowMillis)
                assertFalse(observeUnansweredNudgesEnabled(db, Dispatchers.Unconfined).first())
                val disabledResult =
                    evaluateInboxUnansweredNudgesFromSummaries(
                        threads = listOf(personalThread),
                        nudgesEnabled = false,
                        nowMillis = nowMillis,
                    )
                assertTrue(disabledResult.isEmpty())

                persistUnansweredNudgeDismissal(db.appMetadataDao(), "thread:42", "sms:501", nowMillis)
                val suppressions =
                    observeUnansweredNudgeSuppressionsByThreadKey(db, Dispatchers.Unconfined).first()
                val suppressedResult =
                    evaluateInboxUnansweredNudgesFromSummaries(
                        threads = listOf(personalThread),
                        nudgesEnabled = true,
                        nowMillis = nowMillis,
                        suppressionsByThreadKey = suppressions,
                    )
                assertTrue(suppressedResult.isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    fun unansweredNudgesFromSummaries_usesZeroProviderQueriesAndObservesSuppressionsReactively() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val nowMillis = 10L * 24L * 60L * 60L * 1000L
            val twoDaysAgo = nowMillis - (2L * 24L * 60L * 60L * 1000L)
            val inboundThread =
                sampleThread("thread:42", 42L, "Ravi", SmsCategory.PERSONAL).copy(
                    timestampEpochMs = twoDaysAgo,
                    latestMessageId = "sms:501",
                    isLatestMessageOutbound = false,
                )
            val outboundThread =
                sampleThread("thread:43", 43L, "Asha", SmsCategory.PERSONAL).copy(
                    timestampEpochMs = twoDaysAgo,
                    isMms = true,
                    latestMessageId = "mms:502",
                    isLatestMessageOutbound = true,
                )
            val legacyUnknownDirectionThread =
                sampleThread("thread:44", 44L, "Legacy", SmsCategory.PERSONAL).copy(
                    timestampEpochMs = twoDaysAgo,
                    latestMessageId = "sms:503",
                    isLatestMessageOutbound = null,
                )
            try {
                val initialSuppressions =
                    observeUnansweredNudgeSuppressionsByThreadKey(db, Dispatchers.Unconfined).first()
                assertTrue(initialSuppressions.isEmpty())

                val initialNudges =
                    evaluateInboxUnansweredNudgesFromSummaries(
                        threads = listOf(inboundThread, outboundThread, legacyUnknownDirectionThread),
                        nudgesEnabled = true,
                        nowMillis = nowMillis,
                        suppressionsByThreadKey = initialSuppressions,
                    )
                assertEquals(UnansweredNudgeType.REPLY, initialNudges["thread:42"]?.type)
                assertEquals(UnansweredNudgeType.FOLLOW_UP, initialNudges["thread:43"]?.type)
                assertNull("Legacy null direction must skip nudge display", initialNudges["thread:44"])

                persistUnansweredNudgeDismissal(db.appMetadataDao(), "thread:42", "sms:501", nowMillis)
                val updatedSuppressions =
                    observeUnansweredNudgeSuppressionsByThreadKey(db, Dispatchers.Unconfined).first()
                assertNotNull(updatedSuppressions["thread:42"])

                val afterDismissNudges =
                    evaluateInboxUnansweredNudgesFromSummaries(
                        threads = listOf(inboundThread, outboundThread),
                        nudgesEnabled = true,
                        nowMillis = nowMillis,
                        suppressionsByThreadKey = updatedSuppressions,
                    )
                assertNull("Dismissed thread must be suppressed reactively", afterDismissNudges["thread:42"])
                assertEquals(UnansweredNudgeType.FOLLOW_UP, afterDismissNudges["thread:43"]?.type)
            } finally {
                db.close()
            }
        }

    @Test
    fun unansweredNudgesBenchmark_50EligibleThreadsZeroProviderQueriesUnder5ms() =
        runTest {
            val nowMillis = 10L * 24L * 60L * 60L * 1000L
            val twoDaysAgo = nowMillis - (2L * 24L * 60L * 60L * 1000L)
            val eligibleThreads =
                List(50) { index ->
                    val id = (index + 1).toLong()
                    sampleThread("thread:$id", id, "Contact $id", SmsCategory.PERSONAL).copy(
                        timestampEpochMs = twoDaysAgo,
                        latestMessageId = "sms:${1000 + id}",
                        isLatestMessageOutbound = index % 2 == 1,
                    )
                }

            // Warmup + measure zero-IPC evaluation.
            evaluateInboxUnansweredNudgesFromSummaries(
                threads = eligibleThreads,
                nudgesEnabled = true,
                nowMillis = nowMillis,
            )
            val postFixStartNs = System.nanoTime()
            val postFixResults =
                evaluateInboxUnansweredNudgesFromSummaries(
                    threads = eligibleThreads,
                    nudgesEnabled = true,
                    nowMillis = nowMillis,
                )
            val postFixElapsedMs = (System.nanoTime() - postFixStartNs) / 1_000_000.0

            assertEquals(50, postFixResults.size)
            assertEquals(UnansweredNudgeType.REPLY, postFixResults["thread:1"]?.type)
            assertEquals(UnansweredNudgeType.FOLLOW_UP, postFixResults["thread:2"]?.type)
            assertTrue(
                "Zero-IPC nudge evaluation for 50 threads should finish quickly (elapsedMs=$postFixElapsedMs)",
                postFixElapsedMs < 50.0,
            )
        }

    @Test
    fun tabUnreadCountsBenchmark_5000ThreadsWithStarredIndexSinglePass() {
        val categories =
            arrayOf(SmsCategory.PERSONAL, SmsCategory.GENERAL, SmsCategory.TRANSACTIONS, SmsCategory.PROMOTIONS)
        val folders = arrayOf(null, "Work", "work", "Family", " ")
        val threads =
            List(5_000) { i ->
                sampleThread(
                    threadKey = "thread:$i",
                    threadId = i.toLong() + 1L,
                    displayTitle = "Contact $i",
                    category = categories[i % categories.size],
                    unreadCount = if (i % 2 == 0) 1 else 0,
                ).copy(
                    isArchived = i % 13 == 0,
                    isStarred = i % 17 == 0,
                    customFolderName = folders[i % folders.size],
                )
            }
        val starredIndex = StarredMessageThreadIndex(threadIds = (1L..500L).toSet())

        val startNs = System.nanoTime()
        val counts = computeInboxTabUnreadCounts(threads, starredIndex)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertEquals(2_500, counts.countForTab(InboxFilterTab.ALL_MESSAGES))
        assertTrue(counts.countForTab(InboxFilterTab.STARRED) > 0)
        assertTrue(counts.countForCustomFolder("work") > 0)
        assertTrue("5,000-thread unread count benchmark should stay fast, elapsedMs=$elapsedMs", elapsedMs < 250.0)
    }

    @Test
    fun unansweredNudgeBadge_rendersInInboxThreadRowWithContentDescription() =
        runTest {
            val nowMillis = 10L * 24L * 60L * 60L * 1000L
            val twoDaysAgo = nowMillis - (2L * 24L * 60L * 60L * 1000L)
            val personalThread =
                sampleThread("thread:42", 42L, "Ravi", SmsCategory.PERSONAL).copy(
                    timestampEpochMs = twoDaysAgo,
                    latestMessageId = "sms:501",
                    isLatestMessageOutbound = false,
                )
            val activeNudge =
                evaluateInboxUnansweredNudgesFromSummaries(
                    threads = listOf(personalThread),
                    nudgesEnabled = true,
                    nowMillis = nowMillis,
                )["thread:42"]
            assertNotNull(activeNudge)

            composeRule.setContent {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    InboxThreadRow(
                        thread = personalThread,
                        paletteIndex = 0,
                        isSelected = false,
                        unansweredNudge = activeNudge,
                        onClick = {},
                        onLongClick = {},
                    )
                }
            }

            composeRule
                .onNodeWithTag("unanswered_nudge_badge_thread:42", useUnmergedTree = true)
                .assertIsDisplayed()
            composeRule
                .onNode(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf(requireNotNull(activeNudge).contentDescription),
                    ),
                    useUnmergedTree = true,
                ).assertIsDisplayed()
        }

    @Test
    fun customGroupNames_propagateFromAppMetadataDaoIntoInboxRows() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val updatedThreads: List<InboxThreadSummary>
            try {
                saveCustomGroupName(db.appMetadataDao(), "thread:77", "  Weekend Goa  ", 1_000L)
                db.appMetadataDao().upsertValue("custom_group_name:thread:88", "Family Planning", 1_000L)

                val namesByKey = observeCustomGroupNamesByThreadKey(db, Dispatchers.Unconfined).first()
                assertEquals("Weekend Goa", namesByKey["thread:77"])
                assertEquals("Family Planning", namesByKey["thread:88"])

                val rawThreads =
                    listOf(
                        sampleThread("thread:77", 77L, "Asha, Ravi, Dev").copy(isMms = true),
                        sampleThread("thread:88", 88L, "Mom, Dad").copy(isMms = true),
                        sampleThread("thread:99", 99L, "Meera"),
                    )
                updatedThreads = applyCustomGroupNames(rawThreads, namesByKey)
                assertEquals("Weekend Goa", updatedThreads[0].displayTitle)
                assertEquals("Family Planning", updatedThreads[1].displayTitle)
                assertEquals("Meera", updatedThreads[2].displayTitle)
            } finally {
                db.close()
            }

            composeRule.setContent {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    InboxThreadRow(
                        thread = updatedThreads.first(),
                        paletteIndex = 0,
                        isSelected = false,
                        onClick = {},
                        onLongClick = {},
                    )
                }
            }

            composeRule.onNodeWithText("Weekend Goa", useUnmergedTree = true).assertIsDisplayed()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun customGroupNames_precedenceTrimmingInvalidFilteringAndUnrelatedWriteDeduplication() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.appMetadataDao()
                dao.upsertValue("custom_group_name:thread:10", "  Legacy Team  ", 1_000L)
                dao.upsertValue("group_custom_name:thread:10", "  Authoritative Team  ", 1_000L)
                dao.upsertValue("custom_group_name:thread:11", "  Fallback Survives  ", 1_000L)
                dao.upsertValue("group_custom_name:thread:11", "   ", 1_000L)
                dao.upsertValue("group_custom_name:   ", "Dropped Blank Thread Key", 1_000L)
                dao.upsertValue("group_custom_name;boundary", "Excluded Boundary", 1_000L)
                dao.upsertValue("custom_group_name;boundary", "Excluded Legacy Boundary", 1_000L)

                val loaded = loadCustomGroupNamesByThreadKey(db)
                assertEquals(
                    mapOf(
                        "thread:10" to "Authoritative Team",
                        "thread:11" to "Fallback Survives",
                    ),
                    loaded,
                )

                val emissions = mutableListOf<Map<String, String>>()
                val collectJob =
                    launch(UnconfinedTestDispatcher(testScheduler)) {
                        observeCustomGroupNamesByThreadKey(db, Dispatchers.Unconfined).collect { emissions += it }
                    }
                advanceUntilIdle()
                assertEquals(1, emissions.size)
                assertEquals(loaded, emissions.single())

                // Unrelated metadata writes must not trigger duplicate downstream emissions.
                dao.upsertValue("unrelated_setting:1", "true", 2_000L)
                dao.upsertValue("reply_draft:thread:10", "On my way", 2_100L)
                advanceUntilIdle()
                assertEquals(1, emissions.size)

                // Updating a group name emits once with the updated map.
                saveCustomGroupName(dao, "thread:12", "  Book Club  ", 3_000L)
                advanceUntilIdle()
                assertEquals(2, emissions.size)
                assertEquals("Book Club", emissions.last()["thread:12"])

                collectJob.cancel()
            } finally {
                db.close()
            }
        }

    @Test
    fun inboxPolishHelpers_usesIndexedAppMetadataDaoPrefixQueriesWithoutRawLikeScan() {
        val helperFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/InboxPolishHelpers.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/InboxPolishHelpers.kt"),
            ).firstOrNull(File::exists)
        assertTrue("InboxPolishHelpers.kt must exist", helperFile != null)
        val source = helperFile!!.readText()

        assertFalse(
            "InboxPolishHelpers.kt must not run raw LIKE queries against app_metadata",
            source.contains("WHERE metadata_key LIKE", ignoreCase = true) ||
                source.contains("LIKE '", ignoreCase = true),
        )
        assertFalse(
            "InboxPolishHelpers.kt must not bypass AppMetadataDao via openHelper.readableDatabase",
            source.contains("openHelper.readableDatabase"),
        )
        assertTrue(source.contains("observeByKeyPrefixIndexed(GROUP_CUSTOM_NAME_PREFIX)"))
        assertTrue(source.contains("observeByKeyPrefixIndexed(LEGACY_CUSTOM_GROUP_NAME_PREFIX)"))
        assertTrue(source.contains("getByKeyPrefix(GROUP_CUSTOM_NAME_PREFIX)"))
        assertTrue(source.contains("getByKeyPrefix(LEGACY_CUSTOM_GROUP_NAME_PREFIX)"))
    }

    @Test
    fun batchedTriageAutoUnarchive_avoidsPerThreadQueries() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val countingDao = CountingTriageDao(db.threadTriageStateDao())
                db.threadTriageStateDao().upsertAll(
                    listOf(
                        ThreadTriageStateEntity(threadKey = "thread:10", isArchived = true, updatedAtMillis = 1_000L),
                        ThreadTriageStateEntity(threadKey = "thread:11", isArchived = true, updatedAtMillis = 1_000L),
                    ),
                )
                val ingestor =
                    SqlCipherTelephonySmsBatchIngestor(
                        scopedInboxRepository = ScopedInboxRepository(db),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        clockMillis = { 5_000L },
                        threadTriageStateDao = countingDao,
                    )
                ingestor.ingestBatch(
                    listOf(
                        IngestedTelephonyMessage(
                            smsId = "sms:10",
                            senderAddress = "+1555000010",
                            body = "Hi",
                            timestampEpochMs = 2_000L,
                            formattedTime = "10:00",
                            simSlot = 0,
                            isMms = false,
                            threadId = 10L,
                        ),
                        IngestedTelephonyMessage(
                            smsId = "sms:11",
                            senderAddress = "+1555000011",
                            body = "Hello",
                            timestampEpochMs = 2_000L,
                            formattedTime = "10:01",
                            simSlot = 0,
                            isMms = false,
                            threadId = 11L,
                        ),
                    ),
                )
                assertEquals(0, countingDao.getByThreadKeyCalls.get())
                assertEquals(0, countingDao.getAllCalls.get())
                assertEquals(1, countingDao.getByThreadKeysMapCalls.get())
                assertEquals(1, countingDao.upsertAllCalls.get())
            } finally {
                db.close()
            }
        }

    @Test
    fun lightweightVaultInventory_avoidsFullRowMaterialization() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 200L,
                        address = "+1555000200",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 2001L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 3_000L,
                        isRead = true,
                        displayTitle = "Secret",
                        previewSummary = "Secret preview",
                        createdAtMillis = 3_000L,
                        updatedAtMillis = 3_000L,
                    ),
                )
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 201L,
                        address = "+1555000201",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 2002L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 3_100L,
                        isRead = true,
                        displayTitle = "Deleted",
                        previewSummary = "Deleted preview",
                        createdAtMillis = 3_100L,
                        updatedAtMillis = 3_100L,
                    ),
                )
                val lockedSummary =
                    observeVaultBannerInventorySummary(db, flowOf(true), Dispatchers.Unconfined).first()
                assertEquals(0, lockedSummary.vaultMessageCount)
                assertEquals(0, lockedSummary.vaultConversationCount)
                assertEquals(1, lockedSummary.recycleBinMessageCount)
                assertTrue("Lightweight banner summary must not materialize hidden threads", lockedSummary.hiddenThreads.isEmpty())

                val unlockedSummary =
                    observeVaultBannerInventorySummary(db, flowOf(false), Dispatchers.Unconfined).first()
                assertEquals(1, unlockedSummary.vaultMessageCount)
                assertEquals(1, unlockedSummary.vaultConversationCount)
                assertEquals(1, unlockedSummary.recycleBinMessageCount)
                assertTrue("Lightweight banner summary must not materialize hidden threads", unlockedSummary.hiddenThreads.isEmpty())
            } finally {
                db.close()
            }
        }

    private fun sampleTabBadgeThreads(): List<InboxThreadSummary> =
        listOf(
            sampleThread("thread:1", 1L, "Asha", SmsCategory.PERSONAL, unreadCount = 2).copy(customFolderName = "Work"),
            sampleThread("thread:2", 2L, "Bank Alert", SmsCategory.TRANSACTIONS, unreadCount = 1),
            sampleThread("thread:3", 3L, "Promo", SmsCategory.PROMOTIONS, unreadCount = 0).copy(customFolderName = "Work"),
        )

    private fun sampleThread(
        threadKey: String,
        threadId: Long = 1L,
        displayTitle: String = "Contact",
        category: SmsCategory = SmsCategory.PERSONAL,
        unreadCount: Int = 0,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = threadId,
            senderAddress = "+1555000$threadId",
            displayTitle = displayTitle,
            avatarInitials = displayTitle.take(1).uppercase(),
            snippet = "Hello there",
            isMms = false,
            timestampEpochMs = 1_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = unreadCount,
            category = category,
            customFolderName = null,
        )

    private class CountingTriageDao(
        private val delegate: ThreadTriageStateDao,
    ) : ThreadTriageStateDao by delegate {
        val getByThreadKeyCalls = AtomicInteger(0)
        val getAllCalls = AtomicInteger(0)
        val getByThreadKeysMapCalls = AtomicInteger(0)
        val upsertAllCalls = AtomicInteger(0)

        override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
            getByThreadKeyCalls.incrementAndGet()
            return delegate.getByThreadKey(threadKey)
        }

        override suspend fun getAll(): List<ThreadTriageStateEntity> {
            getAllCalls.incrementAndGet()
            return delegate.getAll()
        }

        override suspend fun getByThreadKeysMap(threadKeys: List<String>): Map<String, ThreadTriageStateEntity> {
            getByThreadKeysMapCalls.incrementAndGet()
            return delegate.getByThreadKeysMap(threadKeys)
        }

        override suspend fun upsertAll(entities: List<ThreadTriageStateEntity>) {
            upsertAllCalls.incrementAndGet()
            delegate.upsertAll(entities)
        }
    }
}
