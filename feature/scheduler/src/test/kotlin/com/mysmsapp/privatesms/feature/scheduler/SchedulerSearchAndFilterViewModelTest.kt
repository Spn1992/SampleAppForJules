package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod", "LongParameterList", "LargeClass")
class SchedulerSearchAndFilterViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var radioDispatcher: ScheduledSmsRadioDispatcher
    private lateinit var exactAlarmCapability: ExactAlarmCapability

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        appContext = ApplicationProvider.getApplicationContext()
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        dbFile = File(appContext.cacheDir, "scheduler_search_filter_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()

        exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
            }

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )

        radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = appContext,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createNoOpTransport(),
                providerStore = TelephonySmsProviderStore(appContext, createNoOpInboxSorter()),
                smsRoleController = createGrantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
                vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = appContext,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler = createNoOpFallbackScheduler(),
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = testDispatcher,
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        Dispatchers.resetMain()
    }

    @Test
    fun searchQuery_matchesCaseInsensitivelyByRecipientTitleRawAddressBodyAndMmsSubject() =
        runTest {
            val now = System.currentTimeMillis()
            insertRow(
                scheduleUuid = "uuid-failed",
                recipientAddress = "+15550001111",
                recipientDisplayName = "",
                bodyText = "Urgent flight gate changed to B12",
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now,
            )
            insertRow(
                scheduleUuid = "uuid-upcoming-mms",
                recipientAddress = "+15550002222",
                recipientDisplayName = "Rohan Sharma",
                bodyText = "Photos from the weekend hike",
                state = ScheduledMessageState.SCHEDULED,
                isMms = true,
                mmsSubject = "Mountain Trip Album",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550002222", "+15550009999")),
                now = now + 1_000L,
            )
            insertRow(
                scheduleUuid = "uuid-sent",
                recipientAddress = "+15550003333",
                recipientDisplayName = "Priya Patel",
                bodyText = "Rent transfer completed",
                state = ScheduledMessageState.SENT,
                now = now + 2_000L,
            )

            val contacts =
                mapOf(
                    "+15550001111" to "Aarav Mehta",
                    "+15550002222" to "Rohan Sharma",
                )
            val viewModel = buildViewModel(contacts = contacts)
            val collector = launch { viewModel.uiState.collect {} }

            val initial = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            assertEquals(3, initial.totalQueueCount)
            assertEquals(3, initial.filterCounts.all)

            // Match by resolved contact display name (case-insensitive)
            viewModel.onSearchQueryChange("aarav")
            val byName = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "aarav" } }
            assertEquals(listOf("uuid-failed"), byName.needsAttentionItems.map { it.scheduleUuid })
            assertTrue(byName.scheduledItems.isEmpty())
            assertTrue(byName.sentItems.isEmpty())
            assertEquals(1, byName.filterCounts.all)
            assertEquals(1, byName.filterCounts.needsAttention)

            // Match by raw recipient phone number (including group MMS participant)
            viewModel.onSearchQueryChange("5550009999")
            val byGroupNumber = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "5550009999" } }
            assertEquals(listOf("uuid-upcoming-mms"), byGroupNumber.scheduledItems.map { it.scheduleUuid })
            assertEquals(1, byGroupNumber.filterCounts.upcoming)

            // Match by MMS subject (case-insensitive with surrounding spaces)
            viewModel.onSearchQueryChange("  mountain TRIP  ")
            val bySubject = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "  mountain TRIP  " } }
            assertEquals(listOf("uuid-upcoming-mms"), bySubject.scheduledItems.map { it.scheduleUuid })

            // Match by message body text across sentItems
            viewModel.onSearchQueryChange("RENT TRANSFER")
            val byBody = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "RENT TRANSFER" } }
            assertEquals(listOf("uuid-sent"), byBody.sentItems.map { it.scheduleUuid })
            assertEquals(1, byBody.filterCounts.sent)
            assertEquals(0, byBody.filterCounts.upcoming)

            // Match by message body text on needsAttentionItems
            viewModel.onSearchQueryChange("gate changed")
            val byFailedBody = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "gate changed" } }
            assertEquals(listOf("uuid-failed"), byFailedBody.needsAttentionItems.map { it.scheduleUuid })

            collector.cancel()
        }

    @Test
    fun statusFilters_isolateEachBucketAndKeepLiveCountsAccurate() =
        runTest {
            val now = System.currentTimeMillis()
            insertRow(
                scheduleUuid = "uuid-attention",
                recipientAddress = "+15551110001",
                recipientDisplayName = "Maa",
                bodyText = "Call me when home",
                state = ScheduledMessageState.FAILED,
                now = now,
            )
            insertRow(
                scheduleUuid = "uuid-upcoming-oneoff",
                recipientAddress = "+15551110002",
                recipientDisplayName = "Rohan",
                bodyText = "One-off reminder",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 1_000L,
            )
            insertRow(
                scheduleUuid = "uuid-upcoming-recurring",
                recipientAddress = "+15551110003",
                recipientDisplayName = "Team",
                bodyText = "Weekly standup",
                state = ScheduledMessageState.SCHEDULED,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                now = now + 2_000L,
            )
            insertRow(
                scheduleUuid = "uuid-paused-recurring",
                recipientAddress = "+15551110004",
                recipientDisplayName = "Gym",
                bodyText = "Daily workout",
                state = ScheduledMessageState.PAUSED,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                now = now + 3_000L,
            )
            insertRow(
                scheduleUuid = "uuid-sent",
                recipientAddress = "+15551110005",
                recipientDisplayName = "Priya",
                bodyText = "Happy birthday!",
                state = ScheduledMessageState.SENT,
                now = now + 4_000L,
            )

            val viewModel = buildViewModel()
            val collector = launch { viewModel.uiState.collect {} }

            val allState = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            assertEquals(5, allState.totalQueueCount)
            assertEquals(
                SchedulerFilterCounts(
                    all = 5,
                    needsAttention = 1,
                    upcoming = 2,
                    paused = 1,
                    recurring = 2,
                    sent = 1,
                ),
                allState.filterCounts,
            )
            assertFalse(allState.isFilteredEmpty)

            viewModel.onSelectStatusFilter(SchedulerStatusFilter.NEEDS_ATTENTION)
            val attentionState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.NEEDS_ATTENTION }
                }
            assertEquals(listOf("uuid-attention"), attentionState.needsAttentionItems.map { it.scheduleUuid })
            assertTrue(attentionState.scheduledItems.isEmpty())
            assertTrue(attentionState.sentItems.isEmpty())
            assertEquals(allState.filterCounts, attentionState.filterCounts)

            viewModel.onSelectStatusFilter(SchedulerStatusFilter.UPCOMING)
            val upcomingState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.UPCOMING }
                }
            assertTrue(upcomingState.needsAttentionItems.isEmpty())
            assertEquals(
                setOf("uuid-upcoming-oneoff", "uuid-upcoming-recurring"),
                upcomingState.scheduledItems.map { it.scheduleUuid }.toSet(),
            )
            assertTrue(upcomingState.sentItems.isEmpty())

            viewModel.onSelectStatusFilter(SchedulerStatusFilter.PAUSED)
            val pausedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.PAUSED }
                }
            assertEquals(listOf("uuid-paused-recurring"), pausedState.scheduledItems.map { it.scheduleUuid })
            assertTrue(pausedState.needsAttentionItems.isEmpty())
            assertTrue(pausedState.sentItems.isEmpty())

            viewModel.onSelectStatusFilter(SchedulerStatusFilter.RECURRING)
            val recurringState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.RECURRING }
                }
            assertEquals(
                setOf("uuid-upcoming-recurring", "uuid-paused-recurring"),
                recurringState.scheduledItems.map { it.scheduleUuid }.toSet(),
            )
            assertTrue(recurringState.sentItems.isEmpty())

            viewModel.onSelectStatusFilter(SchedulerStatusFilter.SENT)
            val sentState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.SENT }
                }
            assertEquals(listOf("uuid-sent"), sentState.sentItems.map { it.scheduleUuid })
            assertTrue(sentState.needsAttentionItems.isEmpty())
            assertTrue(sentState.scheduledItems.isEmpty())

            collector.cancel()
        }

    @Test
    fun filteredEmptyState_isDistinguishedFromTrueEmptyAndClearedByReset() =
        runTest {
            val viewModelEmpty = buildViewModel()
            val emptyCollector = launch { viewModelEmpty.uiState.collect {} }
            val trueEmpty = withTimeout(5_000L) { viewModelEmpty.uiState.first { !it.isLoading } }
            assertEquals(0, trueEmpty.totalQueueCount)
            assertFalse(trueEmpty.isFilteredEmpty)
            assertFalse(trueEmpty.hasAnyQueueItems)
            emptyCollector.cancel()

            val now = System.currentTimeMillis()
            insertRow(
                scheduleUuid = "uuid-1",
                recipientAddress = "+15551112222",
                recipientDisplayName = "Rohan",
                bodyText = "See you at 8",
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )

            val viewModel = buildViewModel()
            val collector = launch { viewModel.uiState.collect {} }
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 1 } }

            // Non-matching query -> filtered empty
            viewModel.onSearchQueryChange("nonexistent")
            val filteredEmptyByQuery =
                withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "nonexistent" } }
            assertTrue(filteredEmptyByQuery.isFilteredEmpty)
            assertTrue(filteredEmptyByQuery.hasAnyQueueItems)
            assertEquals(1, filteredEmptyByQuery.totalQueueCount)
            assertEquals(0, filteredEmptyByQuery.filterCounts.all)

            // Combine with non-matching filter then clear query only -> still filtered empty by status
            viewModel.onSelectStatusFilter(SchedulerStatusFilter.SENT)
            viewModel.onClearSearchQuery()
            val filteredEmptyByStatus =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.searchQuery.isEmpty() && it.selectedStatusFilter == SchedulerStatusFilter.SENT
                    }
                }
            assertTrue(filteredEmptyByStatus.isFilteredEmpty)
            assertEquals(1, filteredEmptyByStatus.filterCounts.all)
            assertEquals(0, filteredEmptyByStatus.filterCounts.sent)

            // Reset restores everything
            viewModel.onResetSearchAndFilters()
            val resetState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.searchQuery.isEmpty() && it.selectedStatusFilter == SchedulerStatusFilter.ALL
                    }
                }
            assertFalse(resetState.isFilteredEmpty)
            assertEquals(listOf("uuid-1"), resetState.scheduledItems.map { it.scheduleUuid })

            collector.cancel()
        }

    @Test
    fun lockedVault_excludesVaultedItemsFromSearchResultsChipCountsAndActionSheetTargets() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )
            insertRow(
                scheduleUuid = "vaulted-secret",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                recipientDisplayName = "Secret Contact",
                bodyText = "Top secret passphrase alpha",
                mmsSubject = "Confidential Vault Subject",
                isMms = true,
                state = ScheduledMessageState.SCHEDULED,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                now = now,
            )
            insertRow(
                scheduleUuid = "public-visible",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                recipientDisplayName = "Public Contact",
                bodyText = "Regular lunch reminder",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 1_000L,
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            vaultAuth.unlockVaultWithBiometricSuccess()
            vaultAuth.configureVaultPin("1234".toCharArray())
            vaultAuth.lockSession()
            val viewModel = buildViewModel(vaultAuthSessionManager = vaultAuth)
            val collector = launch { viewModel.uiState.collect {} }

            val lockedInitial = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            assertEquals(1, lockedInitial.totalQueueCount)
            assertEquals(1, lockedInitial.filterCounts.all)
            assertEquals(0, lockedInitial.filterCounts.recurring)
            assertFalse(lockedInitial.editableDetailsByUuid.containsKey("vaulted-secret"))

            // Searching for vaulted recipient, body, phone, or subject returns 0 matches and 0 chip counts
            for (secretQuery in listOf("Secret Contact", "5550100123", "passphrase alpha", "Confidential Vault")) {
                viewModel.onSearchQueryChange(secretQuery)
                val searched = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == secretQuery } }
                assertTrue("Locked Vault must hide '$secretQuery' from scheduledItems", searched.scheduledItems.isEmpty())
                assertEquals(0, searched.filterCounts.all)
                assertEquals(0, searched.filterCounts.upcoming)
                assertEquals(0, searched.filterCounts.recurring)
                assertTrue(searched.isFilteredEmpty)
                assertFalse(searched.editableDetailsByUuid.containsKey("vaulted-secret"))
            }

            // Unvaulting the thread reactively surfaces the message under the active search query
            database.vaultTrashDao().deleteVaultedThreadsByIds(listOf(42L))
            val unvaulted =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.scheduledItems.any { item -> item.scheduleUuid == "vaulted-secret" } }
                }
            assertEquals(1, unvaulted.filterCounts.all)
            assertEquals(1, unvaulted.filterCounts.recurring)
            assertTrue(unvaulted.editableDetailsByUuid.containsKey("vaulted-secret"))

            collector.cancel()
        }

    @Test
    fun inlineCardAction_preservesActiveSearchQueryAndStatusFilter() =
        runTest {
            val now = System.currentTimeMillis()
            val recurringUuid = "11111111-2222-4333-8444-555555555555"
            insertRow(
                scheduleUuid = recurringUuid,
                recipientAddress = "+15550123456",
                recipientDisplayName = "Alex",
                bodyText = "Standup reminder",
                state = ScheduledMessageState.SCHEDULED,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                now = now,
            )

            val viewModel = buildViewModel()
            val collector = launch { viewModel.uiState.collect {} }
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 1 } }

            viewModel.onSearchQueryChange("standup")
            viewModel.onSelectStatusFilter(SchedulerStatusFilter.RECURRING)
            withTimeout(5_000L) {
                viewModel.uiState.first {
                    it.searchQuery == "standup" && it.selectedStatusFilter == SchedulerStatusFilter.RECURRING
                }
            }

            viewModel.onTogglePauseScheduledMessage(recurringUuid, pause = true)
            val afterPause =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.scheduledItems.any { it.scheduleUuid == recurringUuid && it.isPaused }
                    }
                }
            assertEquals("standup", afterPause.searchQuery)
            assertEquals(SchedulerStatusFilter.RECURRING, afterPause.selectedStatusFilter)
            assertEquals(1, afterPause.filterCounts.paused)
            assertEquals(1, afterPause.filterCounts.recurring)

            collector.cancel()
        }

    @Test
    fun searchQuery_debouncesRapidTypingAndKeepsSearchQueryStateImmediate() =
        runTest(testDispatcher) {
            val now = System.currentTimeMillis()
            insertRow(
                scheduleUuid = "uuid-aarav",
                recipientAddress = "+15550001111",
                recipientDisplayName = "Aarav Mehta",
                bodyText = "Flight gate update",
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            insertRow(
                scheduleUuid = "uuid-priya",
                recipientAddress = "+15550002222",
                recipientDisplayName = "Priya Patel",
                bodyText = "Dinner at 8",
                state = ScheduledMessageState.SENT,
                now = now + 1_000L,
            )

            val evaluatedQueries = mutableListOf<String>()
            val viewModel =
                buildViewModel(
                    searchDebounceMillis = SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS,
                    onFilterEvaluated = { query, _, _, _ ->
                        evaluatedQueries.add(query)
                    },
                )
            val collector = launch { viewModel.uiState.collect {} }

            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 2 } }
            evaluatedQueries.clear()

            val burst = listOf("a", "aa", "aar", "aara", "aarav")
            for (prefix in burst) {
                viewModel.onSearchQueryChange(prefix)
                assertEquals(prefix, viewModel.searchQuery.value)
                advanceTimeBy(25L)
                runCurrent()
            }

            // Still inside the 150ms debounce window after the final keystroke (25ms elapsed).
            advanceTimeBy(124L)
            runCurrent()
            assertEquals("", viewModel.uiState.value.searchQuery)
            assertTrue(
                "Rapid typing burst must not run intermediate filter passes; saw $evaluatedQueries",
                evaluatedQueries.isEmpty(),
            )

            // Reaching 150ms after the final keystroke executes a single coalesced pass.
            advanceTimeBy(1L)
            runCurrent()
            assertEquals("aarav", viewModel.uiState.value.searchQuery)
            assertEquals(
                listOf("uuid-aarav"),
                viewModel.uiState.value.scheduledItems
                    .map { it.scheduleUuid },
            )
            assertTrue(
                viewModel.uiState.value.sentItems
                    .isEmpty(),
            )
            assertEquals(listOf("aarav"), evaluatedQueries)

            collector.cancel()
        }

    @Test
    fun clearSearchAndReset_bypassDebounceAndApplyImmediately() =
        runTest(testDispatcher) {
            val now = System.currentTimeMillis()
            insertRow(
                scheduleUuid = "uuid-aarav",
                recipientAddress = "+15550001111",
                recipientDisplayName = "Aarav Mehta",
                bodyText = "Flight gate update",
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            insertRow(
                scheduleUuid = "uuid-priya",
                recipientAddress = "+15550002222",
                recipientDisplayName = "Priya Patel",
                bodyText = "Dinner at 8",
                state = ScheduledMessageState.SENT,
                now = now + 1_000L,
            )

            val viewModel =
                buildViewModel(searchDebounceMillis = SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS)
            val collector = launch { viewModel.uiState.collect {} }

            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 2 } }

            viewModel.onSearchQueryChange("aarav")
            advanceTimeBy(SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS)
            runCurrent()
            assertEquals("aarav", viewModel.uiState.value.searchQuery)
            assertEquals(1, viewModel.uiState.value.filterCounts.all)

            // Clearing search query must bypass the 150ms debounce and restore full list immediately (0ms).
            viewModel.onClearSearchQuery()
            runCurrent()
            assertEquals("", viewModel.searchQuery.value)
            assertEquals("", viewModel.uiState.value.searchQuery)
            assertEquals(2, viewModel.uiState.value.filterCounts.all)

            // Resetting search and filters must also bypass debounce immediately (0ms).
            viewModel.onSearchQueryChange("aarav")
            viewModel.onSelectStatusFilter(SchedulerStatusFilter.SENT)
            advanceTimeBy(SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS)
            runCurrent()
            assertTrue(viewModel.uiState.value.isFilteredEmpty)

            viewModel.onResetSearchAndFilters()
            runCurrent()
            assertEquals("", viewModel.searchQuery.value)
            assertEquals("", viewModel.uiState.value.searchQuery)
            assertEquals(SchedulerStatusFilter.ALL, viewModel.uiState.value.selectedStatusFilter)
            assertEquals(2, viewModel.uiState.value.filterCounts.all)
            assertFalse(viewModel.uiState.value.isFilteredEmpty)

            collector.cancel()
        }

    @Test
    fun statusFilterChipTap_appliesImmediatelyDuringPendingSearchDebounce() =
        runTest(testDispatcher) {
            val now = System.currentTimeMillis()
            insertRow(
                scheduleUuid = "uuid-aarav",
                recipientAddress = "+15550001111",
                recipientDisplayName = "Aarav Mehta",
                bodyText = "Flight gate update",
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            insertRow(
                scheduleUuid = "uuid-priya",
                recipientAddress = "+15550002222",
                recipientDisplayName = "Priya Patel",
                bodyText = "Dinner at 8",
                state = ScheduledMessageState.SENT,
                now = now + 1_000L,
            )

            val viewModel =
                buildViewModel(searchDebounceMillis = SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS)
            val collector = launch { viewModel.uiState.collect {} }

            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 2 } }

            // Start a debounced query, then tap a chip immediately without advancing virtual time.
            viewModel.onSearchQueryChange("priya")
            viewModel.onSelectStatusFilter(SchedulerStatusFilter.SENT)
            runCurrent()

            assertEquals("priya", viewModel.searchQuery.value)
            assertEquals("", viewModel.uiState.value.searchQuery)
            assertEquals(SchedulerStatusFilter.SENT, viewModel.uiState.value.selectedStatusFilter)
            assertEquals(
                listOf("uuid-priya"),
                viewModel.uiState.value.sentItems
                    .map { it.scheduleUuid },
            )
            assertTrue(
                viewModel.uiState.value.scheduledItems
                    .isEmpty(),
            )

            // Once debounce completes, both query and status filter are applied together.
            advanceTimeBy(SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS)
            runCurrent()
            assertEquals("priya", viewModel.uiState.value.searchQuery)
            assertEquals(SchedulerStatusFilter.SENT, viewModel.uiState.value.selectedStatusFilter)
            assertEquals(
                listOf("uuid-priya"),
                viewModel.uiState.value.sentItems
                    .map { it.scheduleUuid },
            )

            collector.cancel()
        }

    private suspend fun insertRow(
        scheduleUuid: String,
        conversationId: Long = 10L,
        recipientAddress: String,
        recipientDisplayName: String,
        bodyText: String,
        state: ScheduledMessageState,
        now: Long,
        recurrenceRule: String? = null,
        isMms: Boolean = false,
        mmsSubject: String? = null,
        groupRecipientsJson: String? = null,
    ) {
        val dao = database.scheduledMessageLedgerDao()
        dao.insertScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = conversationId,
                    recipientAddress = recipientAddress,
                    recipientDisplayName = recipientDisplayName,
                    bodyText = bodyText,
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = now + 3_600_000L,
                    state = state.name,
                    exactAlarmGranted = true,
                    attemptCount = 0,
                    recurrenceRule = recurrenceRule,
                    isMms = isMms,
                    mmsSubject = mmsSubject,
                    groupRecipientsJson = groupRecipientsJson,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = bodyText.length,
                        state =
                            when (state) {
                                ScheduledMessageState.SENT -> ScheduledMessagePartState.SENT.name
                                ScheduledMessageState.FAILED,
                                ScheduledMessageState.NEEDS_ATTENTION,
                                -> ScheduledMessagePartState.FAILED.name
                                else -> ScheduledMessagePartState.QUEUED.name
                            },
                        requestCode = scheduleUuid.hashCode(),
                        attemptCount = 1,
                        failureReason = if (state == ScheduledMessageState.FAILED) "No service" else null,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
    }

    private fun buildViewModel(
        contacts: Map<String, String> = emptyMap(),
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        searchDebounceMillis: Long = 0L,
        onFilterEvaluated: (
            (
                query: String,
                statusFilter: SchedulerStatusFilter,
                threadName: String,
                durationNanos: Long,
            ) -> Unit
        )? = null,
    ): SchedulerViewModel =
        SchedulerViewModel(
            ledgerDao = database.scheduledMessageLedgerDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            appContext = appContext,
            contactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = contacts.isNotEmpty()

                    override fun lookupByPhoneNumber(address: String): ContactSummary? {
                        val name = contacts[address] ?: return null
                        return ContactSummary(displayName = name, phoneNumber = address)
                    }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                },
            dispatcherProvider =
                object : DispatcherProvider {
                    override val io: CoroutineDispatcher = testDispatcher
                    override val default: CoroutineDispatcher = testDispatcher
                    override val main: CoroutineDispatcher = testDispatcher
                },
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultTrashDao = database.vaultTrashDao(),
            searchDebounceMillis = searchDebounceMillis,
            onFilterEvaluated = onFilterEvaluated,
        )

    private fun createNoOpTransport(): SmsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) = Unit

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) = Unit
        }

    private fun createNoOpFallbackScheduler(): FallbackWorkScheduler =
        object : FallbackWorkScheduler {
            override fun scheduleInexactFallbackWork(
                uniqueKey: String,
                delayMillis: Long,
            ) = Unit

            override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
        }

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createGrantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = appContext.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
}
