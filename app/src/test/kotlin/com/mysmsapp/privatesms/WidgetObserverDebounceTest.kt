package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ActiveBillReminderSummary
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.blocking.BlockRuleItem
import com.mysmsapp.privatesms.feature.blocking.BlockingRuleKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WidgetObserverDebounceTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConversationShortcutManager.clearAllShortcuts(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        ConversationShortcutManager.clearAllShortcuts(context)
        db.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tenRapidThreadEmissionsWithin100MsTriggerSingleWidgetRefreshAfter300MsDebounce() =
        runTest {
            val threadsFlow = MutableStateFlow<List<InboxThreadSummary>>(emptyList())
            val refreshCount = AtomicInteger(0)
            val collectorJob =
                launch {
                    collectInboxUnreadWidgetRefreshes(
                        threadsFlow = threadsFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()

            val baseTs = 1_760_000_000_000L
            for (i in 1..10) {
                threadsFlow.value =
                    listOf(
                        sampleThread(
                            threadId = 1L,
                            snippet = "Burst message #$i",
                            timestampMs = baseTs + i * 1_000L,
                            unreadCount = i,
                        ),
                    )
                advanceTimeBy(10L)
                runCurrent()
            }

            assertEquals("No refresh should fire before the 300ms debounce window elapses", 0, refreshCount.get())

            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS - 11L)
            runCurrent()
            assertEquals("Still inside debounce window", 0, refreshCount.get())

            advanceTimeBy(20L)
            runCurrent()
            assertEquals("10 rapid emissions must coalesce into 1 widget refresh", 1, refreshCount.get())

            collectorJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun readOnlyAndDraftOnlyThreadUpdatesTriggerZeroWidgetRefreshes() =
        runTest {
            val baseTs = 1_760_000_000_000L
            val initialUnread = sampleThread(threadId = 1L, snippet = "Unread hello", timestampMs = baseTs, unreadCount = 2)
            val initialRead = sampleThread(threadId = 2L, snippet = "Read hello", timestampMs = baseTs - 1_000L, unreadCount = 0)
            val threadsFlow = MutableStateFlow(listOf(initialUnread, initialRead))
            val refreshCount = AtomicInteger(0)
            val collectorJob =
                launch {
                    collectInboxUnreadWidgetRefreshes(
                        threadsFlow = threadsFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()

            threadsFlow.value =
                listOf(
                    initialUnread.copy(draftPreview = "Typing reply..."),
                    initialRead.copy(snippet = "Updated read thread", timestampEpochMs = baseTs + 5_000L, draftPreview = "Draft"),
                )
            advanceTimeBy(1_000L)
            runCurrent()

            threadsFlow.value =
                listOf(
                    initialUnread.copy(draftPreview = "Typing reply updated", displayTitle = "Renamed Group"),
                    initialRead.copy(snippet = "Another read-only change", isPinned = true),
                )
            advanceTimeBy(1_000L)
            runCurrent()

            assertEquals("Read-only and draft-only updates must trigger 0 widget refreshes", 0, refreshCount.get())
            collectorJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun enablingWholeAppLockImmediatelyClearsShortcutsAndUpdatesWidgetToLockedWithoutDebounce() =
        runTest {
            val auth =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    ioDispatcher = Dispatchers.Unconfined,
                ).apply { setAppLockEnabled(false) }
            seedUnreadSummaryAndShortcut()
            assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)

            val refreshCount = AtomicInteger(0)
            val lockObserverJob =
                launch {
                    collectAppLockWidgetRefreshes(
                        isAppLockEnabledFlow = auth.isAppLockEnabled,
                        onClearShortcuts = { ConversationShortcutManager.clearAllShortcuts(context) },
                        onRefreshWidget = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()

            auth.setAppLockEnabled(true)
            runCurrent()

            assertEquals("App-lock widget refresh must fire immediately without debounce", 1, refreshCount.get())
            assertTrue(
                "Dynamic shortcuts must be cleared immediately when Whole-App Lock is enabled",
                ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty(),
            )
            val lockedState =
                loadInboxUnreadWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        InboxUnreadWidgetDependencies(
                            authSessionManager = auth,
                            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                            privacyFilter = MessageNotificationPrivacyFilter(dao = db.vaultTrashDao()),
                        ),
                )
            assertEquals(InboxUnreadWidgetState.Locked, lockedState)
            lockObserverJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun changingNotificationPreviewPrivacyModeImmediatelyTriggersWidgetRefresh() =
        runTest {
            val modeFlow = MutableStateFlow(NotificationPreviewPrivacyMode.HIDE_OTP_CODES)
            val refreshCount = AtomicInteger(0)
            val observerJob =
                launch {
                    collectPreviewPrivacyWidgetRefreshes(
                        previewPrivacyModeFlow = modeFlow,
                        onRefreshWidget = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals("Initial mode emission must not trigger a widget refresh", 0, refreshCount.get())

            modeFlow.value = NotificationPreviewPrivacyMode.HIDE_OTP_CODES
            runCurrent()
            assertEquals("Duplicate mode emission must not trigger a widget refresh", 0, refreshCount.get())

            modeFlow.value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
            runCurrent()
            assertEquals("Switching to HIDE_SENDER_AND_CONTENT must immediately refresh widget", 1, refreshCount.get())

            modeFlow.value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS
            runCurrent()
            assertEquals("Switching to SHOW_FULL_PREVIEWS must immediately refresh widget", 2, refreshCount.get())

            observerJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingRuleAndTrustedSenderChangesTriggerDebouncedWidgetRefresh() =
        runTest {
            val rulesFlow = MutableStateFlow<List<BlockRuleItem>>(emptyList())
            val trustedFlow = MutableStateFlow<List<String>>(emptyList())
            val refreshCount = AtomicInteger(0)
            val observerJob =
                launch {
                    collectBlockingRulesWidgetRefreshes(
                        rulesFlow = rulesFlow,
                        trustedSendersFlow = trustedFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("Initial blocking snapshot must not trigger a widget refresh", 0, refreshCount.get())

            val rule =
                BlockRuleItem(
                    ruleId = "rule-1",
                    type = BlockRuleType.SENDER,
                    pattern = "+919820144110",
                    createdAtEpochMillis = 1_000L,
                    kind = BlockingRuleKind.SENDER,
                    isEnabled = true,
                )
            rulesFlow.value = listOf(rule)
            runCurrent()
            assertEquals("Refresh must be debounced", 0, refreshCount.get())

            // Duplicate emission with identical signature should not cause a second refresh
            rulesFlow.value = listOf(rule.copy(createdAtEpochMillis = 2_000L))
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("Adding a block rule must trigger a debounced widget refresh", 1, refreshCount.get())

            trustedFlow.value = listOf("+919820144110")
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("Changing Trusted Senders must trigger a debounced widget refresh", 2, refreshCount.get())

            observerJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun rapidBillReminderUpdatesCoalesceAfterDebounceAndIdenticalSnapshotsTriggerZeroRefreshes() =
        runTest {
            val baseTs = 1_760_000_000_000L
            val initialBill = sampleActiveBillSummary("bill-1", "Electricity", baseTs, 100_000L)
            val remindersFlow = MutableStateFlow(listOf(initialBill))
            val refreshCount = AtomicInteger(0)
            val observerJob =
                launch {
                    collectUpcomingBillsWidgetRefreshes(
                        remindersFlow = remindersFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()

            // Duplicate emission with identical signature triggers zero refreshes
            remindersFlow.value = listOf(initialBill.copy())
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals("Identical bill snapshots must not refresh upcoming bills widget", 0, refreshCount.get())

            for (i in 1..5) {
                remindersFlow.value = listOf(initialBill.copy(amountPaise = 100_000L + i * 1_000L))
                advanceTimeBy(20L)
                runCurrent()
            }
            assertEquals("No refresh should fire before debounce elapses", 0, refreshCount.get())
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("Rapid bill emissions must coalesce into 1 widget refresh", 1, refreshCount.get())

            observerJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun preRegisteredVaultContactChangesAndCorruptionTriggerUpcomingBillsWidgetRefresh() =
        runTest {
            val baseTs = 1_760_000_000_000L
            val syncDb = buildDirectExecutorDatabase()
            try {
                val preRegStore = VaultPreRegisteredContactsStore(syncDb.appMetadataDao())
                val resolver = VaultMembershipResolver(syncDb.vaultTrashDao(), preRegStore)
                val remindersFlow =
                    MutableStateFlow(
                        listOf(
                            sampleActiveBillSummary("bill-vault", "Vaulted Bill", baseTs, 100_000L)
                                .copy(conversationSender = "+15550107788"),
                            sampleActiveBillSummary("bill-public", "Public Bill", baseTs + 1_000L, 200_000L)
                                .copy(conversationSender = "+15550199999"),
                        ),
                    )
                val refreshCount = AtomicInteger(0)
                val observerJob =
                    launch {
                        collectUpcomingBillsWidgetRefreshes(
                            remindersFlow = remindersFlow,
                            vaultSnapshotFlow = resolver.observeSnapshot(),
                            debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                            onRefresh = { refreshCount.incrementAndGet() },
                        )
                    }
                runCurrent()
                advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
                runCurrent()
                assertEquals("Initial combined snapshot must not trigger a widget refresh", 0, refreshCount.get())

                preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = baseTs)
                runCurrent()
                advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
                runCurrent()
                assertEquals("Pre-registering a Vault contact must refresh upcoming bills widget", 1, refreshCount.get())

                preRegStore.removeContact(addressOrNormalized = "+15550107788")
                runCurrent()
                advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
                runCurrent()
                assertEquals("Removing a pre-registered Vault contact must refresh upcoming bills widget", 2, refreshCount.get())

                syncDb.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                        metadataValue = "broken-json",
                        createdAtEpochMillis = baseTs + 2L,
                        updatedAtEpochMillis = baseTs + 2L,
                    ),
                )
                runCurrent()
                advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
                runCurrent()
                assertEquals("Corrupting pre-registered contacts JSON must refresh upcoming bills widget", 3, refreshCount.get())

                observerJob.cancel()
            } finally {
                syncDb.close()
            }
        }

    private fun buildDirectExecutorDatabase(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private fun sampleActiveBillSummary(
        id: String,
        title: String,
        eventEpochMs: Long,
        amountPaise: Long?,
    ): ActiveBillReminderSummary =
        ActiveBillReminderSummary(
            reminderId = id,
            title = title,
            eventEpochMillis = eventEpochMs,
            amountPaise = amountPaise,
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun zeroPinnedWidgetsLaunchesZeroObserversAndInitializesZeroLazyCollectorsWhileAppLockStillClearsShortcuts() =
        runTest {
            val initCounts = mutableMapOf<String, AtomicInteger>()
            val collectors = trackingCollectors(initCounts)

            val coordinator =
                WidgetObserverCoordinator(
                    context = context,
                    scope = backgroundScope,
                    collectors = collectors,
                    activeWidgetIdsProvider = { _, _ -> IntArray(0) },
                )
            coordinator.syncObserversForActiveWidgets()
            runCurrent()

            assertEquals("Zero observers must run when no widgets are pinned", 0, coordinator.activeObserverCountForTesting())
            assertTrue("Zero lazy widget collectors must initialize", initCounts.values.all { it.get() == 0 })

            // Also verify missing/restricted AppWidgetManager throwing never crashes startup
            val throwingCoordinator =
                WidgetObserverCoordinator(
                    context = context,
                    scope = backgroundScope,
                    collectors = collectors,
                    activeWidgetIdsProvider = { _, _ -> throw SecurityException("launcher service restricted") },
                )
            throwingCoordinator.syncObserversForActiveWidgets()
            runCurrent()
            assertEquals(0, throwingCoordinator.activeObserverCountForTesting())

            // App-lock shortcut clearing stays independent of widget presence
            val auth =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    ioDispatcher = Dispatchers.Unconfined,
                ).apply { setAppLockEnabled(false) }
            seedUnreadSummaryAndShortcut()
            assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)

            val appLockJob =
                launch {
                    collectAppLockWidgetRefreshes(
                        isAppLockEnabledFlow = auth.isAppLockEnabled,
                        onClearShortcuts = { ConversationShortcutManager.clearAllShortcuts(context) },
                        onRefreshWidget = {},
                    )
                }
            runCurrent()
            auth.setAppLockEnabled(true)
            runCurrent()
            assertTrue(
                "Shortcuts must still be cleared on app lock even when zero widgets are pinned",
                ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty(),
            )
            appLockJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onWidgetEnabledAndDisabledDynamicallyStartAndCancelMatchingObservers() =
        runTest {
            val initCounts = mutableMapOf<String, AtomicInteger>()
            val coordinator =
                WidgetObserverCoordinator(
                    context = context,
                    scope = backgroundScope,
                    collectors = trackingCollectors(initCounts),
                    activeWidgetIdsProvider = { _, _ -> IntArray(0) },
                )
            coordinator.syncObserversForActiveWidgets()
            runCurrent()
            assertEquals(0, coordinator.activeObserverCountForTesting())

            // Enable Inbox Unread -> starts inboxThreads, blockingRules, previewPrivacy only
            coordinator.onWidgetEnabled(InboxUnreadWidgetProvider::class.java)
            runCurrent()
            assertTrue(coordinator.isObserverActiveForTesting("inboxThreads"))
            assertTrue(coordinator.isObserverActiveForTesting("blockingRules"))
            assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))
            assertFalse(coordinator.isObserverActiveForTesting("upcomingBills"))
            assertFalse(coordinator.isObserverActiveForTesting("financeLock"))
            assertFalse(coordinator.isObserverActiveForTesting("hideBalances"))
            assertEquals(3, coordinator.activeObserverCountForTesting())

            // Enable Upcoming Bills -> adds upcomingBills, financeLock, hideBalances; keeps shared previewPrivacy
            coordinator.onWidgetEnabled(UpcomingBillsWidgetProvider::class.java)
            runCurrent()
            assertTrue(coordinator.isObserverActiveForTesting("upcomingBills"))
            assertTrue(coordinator.isObserverActiveForTesting("financeLock"))
            assertTrue(coordinator.isObserverActiveForTesting("hideBalances"))
            assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))
            assertEquals(6, coordinator.activeObserverCountForTesting())

            // Disable Inbox Unread -> cancels inboxThreads & blockingRules, keeps previewPrivacy for Upcoming Bills
            coordinator.onWidgetDisabled(InboxUnreadWidgetProvider::class.java)
            runCurrent()
            assertFalse(coordinator.isObserverActiveForTesting("inboxThreads"))
            assertFalse(coordinator.isObserverActiveForTesting("blockingRules"))
            assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))
            assertTrue(coordinator.isObserverActiveForTesting("upcomingBills"))
            assertEquals(4, coordinator.activeObserverCountForTesting())

            // Disable Upcoming Bills -> cancels all remaining observers including previewPrivacy
            coordinator.onWidgetDisabled(UpcomingBillsWidgetProvider::class.java)
            runCurrent()
            assertEquals(0, coordinator.activeObserverCountForTesting())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun passbookQuickAddWidgetActivatesAndSharesPreviewPrivacyObserver() =
        runTest {
            val initCounts = mutableMapOf<String, AtomicInteger>()
            val coordinator =
                WidgetObserverCoordinator(
                    context = context,
                    scope = backgroundScope,
                    collectors = trackingCollectors(initCounts),
                    activeWidgetIdsProvider = { _, _ -> IntArray(0) },
                )
            coordinator.syncObserversForActiveWidgets()
            runCurrent()
            assertEquals(0, coordinator.activeObserverCountForTesting())

            // Enable Passbook Quick Add -> starts previewPrivacy, financeLock, hideBalances, passbookManualCash, passbookSmsTransactions, passbookBudgets
            coordinator.onWidgetEnabled(PassbookQuickAddWidgetProvider::class.java)
            runCurrent()
            assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))
            assertTrue(coordinator.isObserverActiveForTesting("financeLock"))
            assertTrue(coordinator.isObserverActiveForTesting("hideBalances"))
            assertTrue(coordinator.isObserverActiveForTesting("passbookManualCash"))
            assertTrue(coordinator.isObserverActiveForTesting("passbookSmsTransactions"))
            assertTrue(coordinator.isObserverActiveForTesting("passbookBudgets"))
            assertFalse(coordinator.isObserverActiveForTesting("inboxThreads"))
            assertFalse(coordinator.isObserverActiveForTesting("upcomingBills"))
            assertEquals(6, coordinator.activeObserverCountForTesting())

            // Disable Passbook Quick Add -> cancels all observers including previewPrivacy, SMS transactions, and budgets
            coordinator.onWidgetDisabled(PassbookQuickAddWidgetProvider::class.java)
            runCurrent()
            assertFalse(coordinator.isObserverActiveForTesting("previewPrivacy"))
            assertFalse(coordinator.isObserverActiveForTesting("passbookSmsTransactions"))
            assertFalse(coordinator.isObserverActiveForTesting("passbookBudgets"))
            assertEquals(0, coordinator.activeObserverCountForTesting())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun previewPrivacyModeChangeRefreshesBothInboxUnreadAndUpcomingBillsWidgets() =
        runTest {
            val modeFlow = MutableStateFlow(NotificationPreviewPrivacyMode.HIDE_OTP_CODES)
            val inboxRefreshes = AtomicInteger(0)
            val billsRefreshes = AtomicInteger(0)
            val job =
                launch {
                    collectPreviewPrivacyWidgetRefreshes(
                        previewPrivacyModeFlow = modeFlow,
                        onRefreshWidget = {
                            inboxRefreshes.incrementAndGet()
                            billsRefreshes.incrementAndGet()
                        },
                    )
                }
            runCurrent()
            assertEquals(0, inboxRefreshes.get())
            assertEquals(0, billsRefreshes.get())

            modeFlow.value = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY
            runCurrent()
            assertEquals(1, inboxRefreshes.get())
            assertEquals(1, billsRefreshes.get())

            modeFlow.value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
            runCurrent()
            assertEquals(2, inboxRefreshes.get())
            assertEquals(2, billsRefreshes.get())

            job.cancel()
        }

    private fun trackingCollectors(initCounts: MutableMap<String, AtomicInteger>): WidgetObserverCollectors {
        fun counter(key: String): AtomicInteger = initCounts.getOrPut(key) { AtomicInteger(0) }
        return object : WidgetObserverCollectors {
            override suspend fun collectInboxThreads() {
                counter("inboxThreads").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectBlockingRules() {
                counter("blockingRules").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPreviewPrivacy() {
                counter("previewPrivacy").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectUpcomingBills() {
                counter("upcomingBills").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectFinanceLock() {
                counter("financeLock").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectHideBalances() {
                counter("hideBalances").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPassbookManualCash() {
                counter("passbookManualCash").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPassbookSmsTransactions() {
                counter("passbookSmsTransactions").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPassbookBudgets() {
                counter("passbookBudgets").incrementAndGet()
                awaitCancellation()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun financeLockAndHideBalancesChangesImmediatelyTriggerUpcomingBillsWidgetRefresh() =
        runTest {
            val financeAuth =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    ioDispatcher = Dispatchers.Unconfined,
                ).apply { setFinanceLockEnabled(false) }
            val hideBalancesFlow = MutableStateFlow(false)
            val financeRefreshCount = AtomicInteger(0)
            val hideBalancesRefreshCount = AtomicInteger(0)

            val financeJob =
                launch {
                    collectFinanceLockWidgetRefreshes(
                        isFinanceLockEnabledFlow = financeAuth.isFinanceLockEnabled,
                        onRefreshWidget = { financeRefreshCount.incrementAndGet() },
                    )
                }
            val hideJob =
                launch {
                    collectHideBalancesWidgetRefreshes(
                        hideBalancesFlow = hideBalancesFlow,
                        onRefreshWidget = { hideBalancesRefreshCount.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals(0, financeRefreshCount.get())
            assertEquals(0, hideBalancesRefreshCount.get())

            financeAuth.setFinanceLockEnabled(true)
            runCurrent()
            assertEquals("Finance Lock change must immediately refresh widget", 1, financeRefreshCount.get())

            hideBalancesFlow.value = true
            runCurrent()
            assertEquals("Hide-balances change must immediately refresh widget", 1, hideBalancesRefreshCount.get())

            financeJob.cancel()
            hideJob.cancel()
        }

    private suspend fun seedUnreadSummaryAndShortcut() {
        val ts = 1_760_000_000_000L
        db.inboxThreadSummaryDao().upsertAll(
            listOf(
                InboxThreadSummaryEntity(
                    threadKey = "thread:1",
                    threadId = 1L,
                    latestMessageRowId = 101L,
                    latestMessageIsMms = false,
                    senderAddress = "SecretBank",
                    snippet = "Sensitive message",
                    timestampEpochMs = ts,
                    latestMessageIsRead = false,
                    subId = 1,
                    mmsDownloadState = "NOT_APPLICABLE",
                    unreadCount = 1,
                    isOtp = false,
                    hasAutoPayNotice = false,
                    category = SmsCategory.PERSONAL.name,
                    updatedAtEpochMs = ts,
                ),
            ),
        )
        val candidates =
            ConversationShortcutManager.selectCandidates(
                threads = listOf(sampleThread(threadId = 1L, snippet = "Sensitive message", timestampMs = ts, unreadCount = 1)),
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )
        ConversationShortcutManager.syncDynamicShortcuts(
            context = context,
            candidates = candidates,
            isAppLockEnabled = false,
            isAuthStateHydrated = true,
        )
    }

    private fun sampleThread(
        threadId: Long,
        snippet: String,
        timestampMs: Long,
        unreadCount: Int,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = "+1555000000$threadId",
            displayTitle = "Sender $threadId",
            avatarInitials = "S$threadId",
            snippet = snippet,
            isMms = false,
            timestampEpochMs = timestampMs,
            formattedTimestamp = "10:00 AM",
            unreadCount = unreadCount,
            category = SmsCategory.PERSONAL,
        )
}
