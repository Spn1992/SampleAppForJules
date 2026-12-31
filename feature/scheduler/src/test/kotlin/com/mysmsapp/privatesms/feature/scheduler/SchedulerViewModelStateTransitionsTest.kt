package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SchedulerViewModelStateTransitionsTest {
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
        dbFile = File(appContext.cacheDir, "scheduler_vm_state_transitions.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        initDependencies()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
        dbFile.delete()
    }

    @Test
    fun streamLoadFailure_preservesRecoveryAcrossDismissAndTransitionsThroughLoadingOnRetry() =
        runTest(testDispatcher) {
            val attempts = AtomicInteger(0)
            val retryGate = CompletableDeferred<Unit>()
            val sampleBundle = buildScheduledBundle("11111111-2222-4333-8444-555555555555", "Maa")
            val failingDao =
                DelegatingLedgerDao(database.scheduledMessageLedgerDao()) {
                    flow {
                        if (attempts.incrementAndGet() == 1) {
                            throw IllegalStateException("Simulated ledger read failure")
                        }
                        retryGate.await()
                        emit(listOf(sampleBundle))
                    }
                }
            val viewModel = createViewModel(failingDao)
            val collector = launch { viewModel.uiState.collect {} }

            val failedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.hasLoadError }
                }
            assertTrue(failedState.hasLoadError)
            assertFalse(failedState.isLoading)
            assertTrue(failedState.canRetryError)
            assertEquals(R.string.scheduler_error_load, failedState.errorMessageRes)
            assertTrue(failedState.scheduledItems.isEmpty())

            // Dismissing error banner must not hide stream load failure recovery
            viewModel.onDismissError()
            val afterDismiss = viewModel.uiState.value
            assertTrue(afterDismiss.hasLoadError)
            assertTrue(afterDismiss.canRetryError)

            // Retrying must clear hasLoadError and re-enter loading state before emitting items
            viewModel.onRetryLastError()
            val loadingRetryState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.isLoading && !it.hasLoadError }
                }
            assertTrue(loadingRetryState.isLoading)
            assertFalse(loadingRetryState.hasLoadError)

            retryGate.complete(Unit)
            val recoveredState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.scheduledItems.size == 1 }
                }
            assertFalse(recoveredState.hasLoadError)
            assertNull(recoveredState.errorMessage)
            assertEquals(1, recoveredState.scheduledItems.size)
            collector.cancel()
        }

    @Test
    fun sentMmsRow_emitsSentMmsTimingDisplayWhileSentSmsEmitsSent() =
        runTest(testDispatcher) {
            val sentMmsBundle =
                buildSentBundle(
                    uuid = "aaaa1111-2222-4333-8444-555555555555",
                    recipientName = "Maya",
                    isMms = true,
                )
            val sentSmsBundle =
                buildSentBundle(
                    uuid = "bbbb1111-2222-4333-8444-555555555555",
                    recipientName = "Aarav",
                    isMms = false,
                )
            val dao =
                DelegatingLedgerDao(database.scheduledMessageLedgerDao()) {
                    flow { emit(listOf(sentMmsBundle, sentSmsBundle)) }
                }
            val viewModel = createViewModel(dao)
            val collector = launch { viewModel.uiState.collect {} }

            val loadedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.sentItems.size == 2 }
                }
            val mmsItem = loadedState.sentItems.first { it.scheduleUuid == sentMmsBundle.message.scheduleUuid }
            val smsItem = loadedState.sentItems.first { it.scheduleUuid == sentSmsBundle.message.scheduleUuid }

            assertTrue(mmsItem.timingDisplay is ScheduledTimingDisplay.SentMms)
            assertTrue(mmsItem.timingSubtitle.contains("Sent (MMS)"))
            assertTrue(smsItem.timingDisplay is ScheduledTimingDisplay.Sent)
            assertEquals(1, (smsItem.timingDisplay as ScheduledTimingDisplay.Sent).totalParts)
            collector.cancel()
        }

    @Test
    fun streamLoadFailureAfterLoaded_preservesLoadedItemsAlongsideErrorBanner() =
        runTest(testDispatcher) {
            val sampleBundle = buildScheduledBundle("22222222-3333-4444-8555-666666666666", "Rohan")
            val dropGate = CompletableDeferred<Unit>()
            val flakyDao =
                DelegatingLedgerDao(database.scheduledMessageLedgerDao()) {
                    flow {
                        emit(listOf(sampleBundle))
                        dropGate.await()
                        throw IllegalStateException("Simulated stream drop after initial load")
                    }
                }
            val viewModel = createViewModel(flakyDao)
            val collector = launch { viewModel.uiState.collect {} }

            val loadedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.scheduledItems.size == 1 }
                }
            assertFalse(loadedState.hasLoadError)

            dropGate.complete(Unit)
            val errorOverLoaded =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.hasLoadError }
                }
            assertFalse(errorOverLoaded.isLoading)
            assertTrue(errorOverLoaded.hasLoadError)
            assertTrue(errorOverLoaded.canRetryError)
            assertEquals(R.string.scheduler_error_load, errorOverLoaded.errorMessageRes)
            assertEquals(1, errorOverLoaded.scheduledItems.size)
            assertEquals("Rohan", errorOverLoaded.scheduledItems.single().recipientTitle)
            collector.cancel()
        }

    @Test
    fun onRetryFailedParts_tracksRetryingState_guardsDuplicateTaps_andEmitsConfirmationOnSuccess() =
        runTest(testDispatcher) {
            val uuid = "33333333-4444-4555-8666-777777777777"
            val retryGate = CompletableDeferred<Unit>()
            val getWithPartsCalls = AtomicInteger(0)
            val gatedDao =
                DelegatingLedgerDao(
                    delegate = database.scheduledMessageLedgerDao(),
                    streamFactory = { database.scheduledMessageLedgerDao().observeAllWithParts() },
                    getWithPartsOverride = { requestedUuid ->
                        getWithPartsCalls.incrementAndGet()
                        retryGate.await()
                        database.scheduledMessageLedgerDao().getWithParts(requestedUuid)
                    },
                )
            val customDispatcher = createRadioDispatcher(gatedDao)
            val viewModel = createViewModel(gatedDao, customDispatcher)
            val collector = launch { viewModel.uiState.collect {} }

            withTimeout(5_000L) {
                viewModel.uiState.first { !it.isLoading }
            }

            // First tap enters retrying state; duplicate tap while in-flight is ignored
            viewModel.onRetryFailedParts(uuid)
            viewModel.onRetryFailedParts(uuid)

            val retryingState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { uuid in it.retryingScheduleUuids }
                }
            assertTrue(uuid in retryingState.retryingScheduleUuids)
            assertEquals(1, getWithPartsCalls.get())

            retryGate.complete(Unit)

            val completedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        uuid !in it.retryingScheduleUuids &&
                            it.statusMessageDisplay == SchedulerStatusMessage.RetryingFailedParts
                    }
                }
            assertFalse(uuid in completedState.retryingScheduleUuids)
            assertEquals(SchedulerStatusMessage.RetryingFailedParts, completedState.statusMessageDisplay)
            assertEquals(
                appContext.getString(R.string.scheduler_status_retrying_failed_parts),
                completedState.statusMessage,
            )
            assertNull(completedState.errorMessage)
            collector.cancel()
        }

    @Test
    fun onRetryFailedParts_clearsRetryingStateOnFailure() =
        runTest(testDispatcher) {
            val uuid = "44444444-5555-4666-8777-888888888888"
            val failingDao =
                DelegatingLedgerDao(
                    delegate = database.scheduledMessageLedgerDao(),
                    streamFactory = { database.scheduledMessageLedgerDao().observeAllWithParts() },
                    getWithPartsOverride = {
                        throw IllegalStateException("Simulated retry dispatch failure")
                    },
                )
            val customDispatcher = createRadioDispatcher(failingDao)
            val viewModel = createViewModel(failingDao, customDispatcher)
            val collector = launch { viewModel.uiState.collect {} }

            withTimeout(5_000L) {
                viewModel.uiState.first { !it.isLoading }
            }

            viewModel.onRetryFailedParts(uuid)

            val failedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.errorMessageRes == R.string.scheduler_error_retry_parts }
                }
            assertFalse(uuid in failedState.retryingScheduleUuids)
            assertNull(failedState.statusMessageDisplay)
            assertEquals(R.string.scheduler_error_retry_parts, failedState.errorMessageRes)
            collector.cancel()
        }

    @Test
    fun onRetryFailedParts_clearsRetryingStateOnCancellation() =
        runTest(testDispatcher) {
            val uuid = "55555555-6666-4777-8888-999999999999"
            val cancellingDao =
                DelegatingLedgerDao(
                    delegate = database.scheduledMessageLedgerDao(),
                    streamFactory = { database.scheduledMessageLedgerDao().observeAllWithParts() },
                    getWithPartsOverride = {
                        throw CancellationException("Simulated retry cancellation")
                    },
                )
            val customDispatcher = createRadioDispatcher(cancellingDao)
            val viewModel = createViewModel(cancellingDao, customDispatcher)
            val collector = launch { viewModel.uiState.collect {} }

            withTimeout(5_000L) {
                viewModel.uiState.first { !it.isLoading }
            }

            viewModel.onRetryFailedParts(uuid)

            val settledState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { uuid !in it.retryingScheduleUuids }
                }
            assertFalse(uuid in settledState.retryingScheduleUuids)
            assertNull(settledState.statusMessageDisplay)
            assertNull(settledState.errorMessage)
            collector.cancel()
        }

    @Test
    fun snapshotMapping_populatesEditableDetailsAcrossStatesIncludingSentHistory() =
        runTest(testDispatcher) {
            val bundles = buildAllStateSnapshotBundles()
            val viewModel = createSnapshotViewModel(bundles.all)
            val collector = launch { viewModel.uiState.collect {} }

            val loaded =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 6 }
                }
            assertSnapshotEditableDetails(loaded.editableDetailsByUuid, bundles)
            collector.cancel()
        }

    @Test
    fun snapshotMapping_appliesSearchAndStatusFilterMetadataFlagsAcrossAllStates() =
        runTest(testDispatcher) {
            val bundles = buildAllStateSnapshotBundles()
            val viewModel = createSnapshotViewModel(bundles.all)
            val collector = launch { viewModel.uiState.collect {} }

            val loaded =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.totalQueueCount == 6 }
                }
            assertAllStateFilterCounts(loaded.filterCounts)
            assertStatusFiltersAcrossStates(viewModel, bundles)
            assertSearchQueriesAcrossStates(viewModel, bundles)
            collector.cancel()
        }

    private fun createSnapshotViewModel(bundles: List<ScheduledMessageWithParts>): SchedulerViewModel =
        createViewModel(
            ledgerDao =
                DelegatingLedgerDao(database.scheduledMessageLedgerDao()) {
                    flow { emit(bundles) }
                },
            searchDebounceMillis = 0L,
        )

    private fun createViewModel(
        ledgerDao: ScheduledMessageLedgerDao,
        dispatcher: ScheduledSmsRadioDispatcher = radioDispatcher,
        searchDebounceMillis: Long = SchedulerViewModel.DEFAULT_SEARCH_DEBOUNCE_MILLIS,
    ): SchedulerViewModel =
        SchedulerViewModel(
            ledgerDao = ledgerDao,
            coordinator = coordinator,
            radioDispatcher = dispatcher,
            exactAlarmCapability = exactAlarmCapability,
            appContext = appContext,
            dispatcherProvider =
                object : DispatcherProvider {
                    override val main: CoroutineDispatcher = testDispatcher
                    override val io: CoroutineDispatcher = testDispatcher
                    override val default: CoroutineDispatcher = testDispatcher
                },
            searchDebounceMillis = searchDebounceMillis,
        )

    private fun createRadioDispatcher(ledgerDao: ScheduledMessageLedgerDao): ScheduledSmsRadioDispatcher {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = appContext.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val smsRadioTransport =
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
        return ScheduledSmsRadioDispatcher(
            context = appContext,
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { ledgerDao },
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(appContext),
            exactAlarmCapability = exactAlarmCapability,
            smsRadioTransport = smsRadioTransport,
            providerStore = TelephonySmsProviderStore(appContext, inboxSorter),
            smsRoleController = smsRoleController,
            coordinatorProvider = Provider { coordinator },
            ioDispatcher = testDispatcher,
        )
    }

    private fun initDependencies() {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = appContext.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val smsRadioTransport =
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
        radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = appContext,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(appContext, inboxSorter),
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = appContext,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = testDispatcher,
            )
    }

    private fun buildScheduledBundle(
        uuid: String,
        recipientName: String,
    ): ScheduledMessageWithParts {
        val now = 1_765_800_000_000L
        return ScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = uuid,
                    conversationId = 1L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = recipientName,
                    bodyText = "See you soon",
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = uuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = 12,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = 1001,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
    }

    private fun buildSentBundle(
        uuid: String,
        recipientName: String,
        isMms: Boolean,
    ): ScheduledMessageWithParts {
        val now = 1_765_800_000_000L
        val bodyText = if (isMms) "" else "Hello"
        return ScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = uuid,
                    conversationId = 2L,
                    recipientAddress = "+919820144121",
                    recipientDisplayName = recipientName,
                    bodyText = bodyText,
                    scheduledForEpochMillis = now - 60_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SENT.name,
                    attemptCount = 1,
                    createdAtEpochMillis = now - 120_000L,
                    updatedAtEpochMillis = now - 30_000L,
                    isMms = isMms,
                    mmsSubject = if (isMms) "Receipts" else null,
                    attachmentCount = if (isMms) 1 else 0,
                ),
            parts =
                if (isMms) {
                    emptyList()
                } else {
                    listOf(
                        ScheduledMessagePartEntity(
                            scheduleUuid = uuid,
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = bodyText.length,
                            state = ScheduledMessagePartState.SENT.name,
                            requestCode = 2002,
                            attemptCount = 1,
                            createdAtEpochMillis = now - 120_000L,
                            updatedAtEpochMillis = now - 30_000L,
                        ),
                    )
                },
        )
    }

    private class DelegatingLedgerDao(
        private val delegate: ScheduledMessageLedgerDao,
        private val getWithPartsOverride: (suspend (String) -> ScheduledMessageWithParts?)? = null,
        private val streamFactory: () -> Flow<List<ScheduledMessageWithParts>> = { delegate.observeAllWithParts() },
    ) : ScheduledMessageLedgerDao by delegate {
        override fun observeAllWithParts(): Flow<List<ScheduledMessageWithParts>> = streamFactory()

        override suspend fun getWithParts(scheduleUuid: String): ScheduledMessageWithParts? =
            getWithPartsOverride?.invoke(scheduleUuid) ?: delegate.getWithParts(scheduleUuid)
    }
}

private data class AllStateSnapshotBundles(
    val needsAttentionUuid: String,
    val failedUuid: String,
    val scheduledUuid: String,
    val pausedUuid: String,
    val sendingUuid: String,
    val sentUuid: String,
    val needsAttentionScheduledFor: Long,
    val recurrenceEndEpochMillis: Long,
    val all: List<ScheduledMessageWithParts>,
)

private fun assertSnapshotEditableDetails(
    editableDetailsByUuid: Map<String, ScheduledMessageActionSheetTarget>,
    bundles: AllStateSnapshotBundles,
) {
    val needsAttentionTarget = editableDetailsByUuid[bundles.needsAttentionUuid]!!
    assertEquals(bundles.needsAttentionUuid, needsAttentionTarget.scheduleUuid)
    assertEquals(
        TelephonyTimeFormatters.formatDateTime(bundles.needsAttentionScheduledFor),
        needsAttentionTarget.scheduleSubtitle,
    )
    assertEquals("Needs attention body", needsAttentionTarget.bodyText)
    assertEquals(bundles.needsAttentionScheduledFor, needsAttentionTarget.scheduledForEpochMillis)
    assertEquals(1, needsAttentionTarget.sentPartCount)
    assertEquals(2, needsAttentionTarget.subId)
    assertEquals("SIM 2", needsAttentionTarget.simLabel)
    assertEquals(ReminderRecurrenceCalculator.RULE_DAILY, needsAttentionTarget.recurrenceRule)
    assertTrue(needsAttentionTarget.isMms)
    assertEquals("AlertSubject", needsAttentionTarget.mmsSubject)
    assertEquals(2, needsAttentionTarget.attachmentCount)
    assertEquals(2, needsAttentionTarget.groupRecipientCount)
    assertEquals(bundles.recurrenceEndEpochMillis, needsAttentionTarget.recurrenceEndEpochMillis)
    assertEquals(5, needsAttentionTarget.recurrenceMaxOccurrences)
    assertEquals(0, needsAttentionTarget.recurrenceCompletedCount)
    assertFalse(needsAttentionTarget.isPaused)
    assertFalse(needsAttentionTarget.isPending)

    val failedTarget = editableDetailsByUuid[bundles.failedUuid]!!
    assertEquals(3, failedTarget.recurrenceCompletedCount)
    assertFalse(failedTarget.isPaused)
    assertFalse(failedTarget.isPending)

    val scheduledTarget = editableDetailsByUuid[bundles.scheduledUuid]!!
    assertEquals(2, scheduledTarget.recurrenceCompletedCount)
    assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, scheduledTarget.recurrenceRule)
    assertFalse(scheduledTarget.isPaused)
    assertTrue(scheduledTarget.isPending)

    val pausedTarget = editableDetailsByUuid[bundles.pausedUuid]!!
    assertEquals(0, pausedTarget.recurrenceCompletedCount)
    assertEquals(ReminderRecurrenceCalculator.RULE_MONTHLY, pausedTarget.recurrenceRule)
    assertTrue(pausedTarget.isPaused)
    assertTrue(pausedTarget.isPending)

    val sendingTarget = editableDetailsByUuid[bundles.sendingUuid]!!
    assertEquals(0, sendingTarget.recurrenceCompletedCount)
    assertFalse(sendingTarget.isPaused)
    assertFalse(sendingTarget.isPending)

    val sentTarget = editableDetailsByUuid[bundles.sentUuid]!!
    assertTrue(sentTarget.isSentHistory)
    assertFalse(sentTarget.isPaused)
    assertFalse(sentTarget.isPending)
}

private fun assertAllStateFilterCounts(counts: SchedulerFilterCounts) {
    assertEquals(6, counts.all)
    assertEquals(2, counts.needsAttention)
    assertEquals(2, counts.upcoming)
    assertEquals(1, counts.paused)
    assertEquals(3, counts.recurring)
    assertEquals(1, counts.sent)
}

private suspend fun assertStatusFiltersAcrossStates(
    viewModel: SchedulerViewModel,
    bundles: AllStateSnapshotBundles,
) {
    viewModel.onSelectStatusFilter(SchedulerStatusFilter.PAUSED)
    val pausedOnly =
        withTimeout(5_000L) {
            viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.PAUSED }
        }
    assertEquals(listOf(bundles.pausedUuid), pausedOnly.scheduledItems.map { it.scheduleUuid })
    assertTrue(pausedOnly.needsAttentionItems.isEmpty())
    assertTrue(pausedOnly.sentItems.isEmpty())

    viewModel.onSelectStatusFilter(SchedulerStatusFilter.UPCOMING)
    val upcomingOnly =
        withTimeout(5_000L) {
            viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.UPCOMING }
        }
    assertEquals(
        setOf(bundles.scheduledUuid, bundles.sendingUuid),
        upcomingOnly.scheduledItems.map { it.scheduleUuid }.toSet(),
    )

    viewModel.onSelectStatusFilter(SchedulerStatusFilter.RECURRING)
    val recurringOnly =
        withTimeout(5_000L) {
            viewModel.uiState.first { it.selectedStatusFilter == SchedulerStatusFilter.RECURRING }
        }
    assertEquals(listOf(bundles.needsAttentionUuid), recurringOnly.needsAttentionItems.map { it.scheduleUuid })
    assertEquals(
        setOf(bundles.scheduledUuid, bundles.pausedUuid),
        recurringOnly.scheduledItems.map { it.scheduleUuid }.toSet(),
    )
    assertTrue(recurringOnly.sentItems.isEmpty())
}

private suspend fun assertSearchQueriesAcrossStates(
    viewModel: SchedulerViewModel,
    bundles: AllStateSnapshotBundles,
) {
    viewModel.onSelectStatusFilter(SchedulerStatusFilter.ALL)
    viewModel.onSearchQueryChange("AlertSubject")
    val subjectMatch =
        withTimeout(5_000L) {
            viewModel.uiState.first { it.searchQuery == "AlertSubject" }
        }
    assertEquals(listOf(bundles.needsAttentionUuid), subjectMatch.needsAttentionItems.map { it.scheduleUuid })
    assertTrue(subjectMatch.scheduledItems.isEmpty())
    assertTrue(subjectMatch.sentItems.isEmpty())

    viewModel.onSearchQueryChange("+919820144111")
    val groupAddressMatch =
        withTimeout(5_000L) {
            viewModel.uiState.first { it.searchQuery == "+919820144111" }
        }
    assertEquals(
        listOf(bundles.needsAttentionUuid),
        groupAddressMatch.needsAttentionItems.map { it.scheduleUuid },
    )

    viewModel.onSearchQueryChange("Sent archived body")
    val sentBodyMatch =
        withTimeout(5_000L) {
            viewModel.uiState.first { it.searchQuery == "Sent archived body" }
        }
    assertEquals(listOf(bundles.sentUuid), sentBodyMatch.sentItems.map { it.scheduleUuid })
    assertEquals(0, sentBodyMatch.filterCounts.recurring)
    assertEquals(0, sentBodyMatch.filterCounts.paused)
}

private fun buildAllStateSnapshotBundles(): AllStateSnapshotBundles {
    val now = 1_765_800_000_000L
    val recurrenceEnd = now + 86_400_000L
    val needsAttentionUuid = "10000000-0000-4000-8000-000000000001"
    val failedUuid = "10000000-0000-4000-8000-000000000002"
    val scheduledUuid = "10000000-0000-4000-8000-000000000003"
    val pausedUuid = "10000000-0000-4000-8000-000000000004"
    val sendingUuid = "10000000-0000-4000-8000-000000000005"
    val sentUuid = "10000000-0000-4000-8000-000000000006"

    return AllStateSnapshotBundles(
        needsAttentionUuid = needsAttentionUuid,
        failedUuid = failedUuid,
        scheduledUuid = scheduledUuid,
        pausedUuid = pausedUuid,
        sendingUuid = sendingUuid,
        sentUuid = sentUuid,
        needsAttentionScheduledFor = now + 1_200_000L,
        recurrenceEndEpochMillis = recurrenceEnd,
        all =
            listOf(
                buildNeedsAttentionSnapshotBundle(needsAttentionUuid, now, recurrenceEnd),
                buildSimpleStateBundle(
                    uuid = failedUuid,
                    state = ScheduledMessageState.FAILED,
                    now = now,
                    recurrenceRule = null,
                    recurrenceCompletedCount = 3,
                ),
                buildSimpleStateBundle(
                    uuid = scheduledUuid,
                    state = ScheduledMessageState.SCHEDULED,
                    now = now,
                    recurrenceRule = "FREQ=WEEKLY",
                    recurrenceCompletedCount = 2,
                ),
                buildSimpleStateBundle(
                    uuid = pausedUuid,
                    state = ScheduledMessageState.PAUSED,
                    now = now,
                    recurrenceRule = "FREQ=MONTHLY",
                    recurrenceCompletedCount = null,
                ),
                buildSimpleStateBundle(
                    uuid = sendingUuid,
                    state = ScheduledMessageState.SENDING,
                    now = now,
                    recurrenceRule = null,
                    recurrenceCompletedCount = null,
                ),
                buildSimpleStateBundle(
                    uuid = sentUuid,
                    state = ScheduledMessageState.SENT,
                    now = now,
                    recurrenceRule = "FREQ=DAILY",
                    recurrenceCompletedCount = null,
                ),
            ),
    )
}

private fun buildNeedsAttentionSnapshotBundle(
    uuid: String,
    now: Long,
    recurrenceEnd: Long,
): ScheduledMessageWithParts =
    ScheduledMessageWithParts(
        message =
            ScheduledMessageEntity(
                scheduleUuid = uuid,
                conversationId = 10L,
                recipientAddress = "+919820144110",
                recipientDisplayName = "Ananya",
                bodyText = "Needs attention body",
                subId = 2,
                simLabel = "SIM 2",
                scheduledForEpochMillis = now + 1_200_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.NEEDS_ATTENTION.name,
                attemptCount = 1,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                recurrenceRule = "FREQ=DAILY",
                recurrenceEndEpochMillis = recurrenceEnd,
                recurrenceMaxOccurrences = 5,
                recurrenceCompletedCount = null,
                isMms = true,
                mmsSubject = "AlertSubject",
                groupRecipientsJson = """["+919820144110","+919820144111"]""",
                attachmentCount = 2,
            ),
        parts =
            listOf(
                ScheduledMessagePartEntity(
                    scheduleUuid = uuid,
                    partIndex = 0,
                    totalParts = 2,
                    charStartOffset = 0,
                    charEndOffset = 10,
                    state = ScheduledMessagePartState.SENT.name,
                    requestCode = 3001,
                    attemptCount = 1,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                ScheduledMessagePartEntity(
                    scheduleUuid = uuid,
                    partIndex = 1,
                    totalParts = 2,
                    charStartOffset = 10,
                    charEndOffset = 20,
                    state = ScheduledMessagePartState.FAILED.name,
                    requestCode = 3002,
                    attemptCount = 1,
                    failureReason = "Radio error",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
    )

private fun buildSimpleStateBundle(
    uuid: String,
    state: ScheduledMessageState,
    now: Long,
    recurrenceRule: String?,
    recurrenceCompletedCount: Int?,
): ScheduledMessageWithParts {
    val isSent = state == ScheduledMessageState.SENT
    return ScheduledMessageWithParts(
        message =
            ScheduledMessageEntity(
                scheduleUuid = uuid,
                conversationId = 11L + state.ordinal,
                recipientAddress = "+91982014411${state.ordinal}",
                recipientDisplayName = "Recipient ${state.name}",
                bodyText = if (isSent) "Sent archived body" else "${state.name} body",
                scheduledForEpochMillis = if (isSent) now - 60_000L else now + 1_800_000L,
                exactAlarmGranted = true,
                state = state.name,
                attemptCount = if (isSent) 1 else 0,
                createdAtEpochMillis = now - 120_000L,
                updatedAtEpochMillis = now - 30_000L,
                recurrenceRule = recurrenceRule,
                recurrenceCompletedCount = recurrenceCompletedCount,
            ),
        parts = emptyList(),
    )
}
