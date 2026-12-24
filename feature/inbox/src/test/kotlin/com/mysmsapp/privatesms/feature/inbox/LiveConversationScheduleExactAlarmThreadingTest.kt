package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.schedule.AndroidExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationScheduleExactAlarmThreadingTest {
    private val mainTestDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(mainTestDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `onOpenScheduleSheet uses cached exact alarm state with zero main-thread IPCs and refreshes asynchronously`() =
        runTest(mainTestDispatcher) {
            val mainThreadId = Thread.currentThread().id
            val executor = Executors.newSingleThreadExecutor { Thread(it, "conv-alarm-io") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val mainThreadViolations = AtomicInteger(0)
                val exactAllowed = AtomicBoolean(false)
                val refreshCompleted = CountDownLatch(1)
                val alarmCapability =
                    object : ExactAlarmCapability {
                        override fun canScheduleExactAlarms(): Boolean {
                            if (Thread.currentThread().id == mainThreadId) mainThreadViolations.incrementAndGet()
                            val allowed = exactAllowed.get()
                            refreshCompleted.countDown()
                            return allowed
                        }

                        override fun createRequestExactAlarmIntent(): Intent = Intent()
                    }
                val coordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(
                        activeSimProvider = EmptyActiveSimProvider,
                        smsRoleController = createRoleController(),
                        exactAlarmCapability = alarmCapability,
                        ioDispatcher = ioDispatcher,
                    )
                val vm =
                    createViewModel(
                        exactAlarmCapability = alarmCapability,
                        coordinator = coordinator,
                        ioDispatcher = ioDispatcher,
                    )

                vm.onReplyDraftChanged("See you tomorrow")
                vm.onOpenScheduleSheet()

                // Opens immediately with cached default (true) and zero main-thread IPCs
                assertTrue(vm.uiState.value.showScheduleSheet)
                assertTrue(vm.uiState.value.canScheduleExactAlarms)
                assertEquals(0, mainThreadViolations.get())

                // Async refresh completes on ioDispatcher and updates UI state to false
                advanceUntilIdle()
                assertTrue(refreshCompleted.await(5, TimeUnit.SECONDS))
                awaitCondition { !vm.uiState.value.canScheduleExactAlarms }
                assertEquals(0, mainThreadViolations.get())
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `regression check records zero main-thread AlarmManager calls on LiveConversationViewModel schedule sheet open`() =
        runTest(mainTestDispatcher) {
            val mainThreadAlarmCalls = AtomicInteger(0)
            val trackingContext =
                object : ContextWrapper(context) {
                    override fun getSystemService(name: String): Any? {
                        if (name == Context.ALARM_SERVICE && Looper.myLooper() == Looper.getMainLooper()) {
                            mainThreadAlarmCalls.incrementAndGet()
                        }
                        return super.getSystemService(name)
                    }
                }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "conv-regression-io") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val alarmCapability = AndroidExactAlarmCapability(trackingContext)
                val coordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(
                        activeSimProvider = EmptyActiveSimProvider,
                        smsRoleController = createRoleController(),
                        exactAlarmCapability = alarmCapability,
                        ioDispatcher = ioDispatcher,
                    )
                val vm =
                    createViewModel(
                        exactAlarmCapability = alarmCapability,
                        coordinator = coordinator,
                        ioDispatcher = ioDispatcher,
                    )
                vm.onReplyDraftChanged("Schedule check")

                val startNanos = System.nanoTime()
                vm.onOpenScheduleSheet()
                val durationMs = (System.nanoTime() - startNanos) / 1_000_000L

                advanceUntilIdle()
                assertTrue(vm.uiState.value.showScheduleSheet)
                assertEquals(
                    "Expected 0 main-thread AlarmManager calls (took ${durationMs}ms)",
                    0,
                    mainThreadAlarmCalls.get(),
                )
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    private fun createViewModel(
        exactAlarmCapability: ExactAlarmCapability,
        coordinator: DefaultSystemCapabilitySnapshotCoordinator,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): LiveConversationViewModel {
        val passbookRepo = OfflinePassbookRepository(database.passbookDao())
        val scopedRepo =
            ScopedInboxRepository(
                database = database,
                passbookRepository = passbookRepo,
                ioDispatcher = ioDispatcher,
            )
        val threadRepo =
            object : TelephonyThreadRepository {
                override suspend fun resolveThreadId(address: String): Long? = 10L

                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = emptyList()

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0
            }
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    },
                notificationDispatcher =
                    object : SmsNotificationDispatcher {
                        override fun ensureChannelsRegistered() = Unit

                        override fun notifyIncomingSms(
                            messageUri: Uri?,
                            sender: String,
                            body: String,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyIncomingMms(
                            mmsUri: Uri?,
                            sender: String?,
                            subject: String?,
                            retryableDownloadPending: Boolean,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyFailedMessage(
                            messageUri: Uri?,
                            recipient: String,
                        ) = Unit
                    },
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepo,
            offlinePassbookRepository = passbookRepo,
            telephonyThreadRepository = threadRepo,
            outboundSmsCustodyHandler = custodyHandler,
            activeSimProvider = EmptyActiveSimProvider,
            smsRoleController = createRoleController(),
            exactAlarmCapability = exactAlarmCapability,
            ioDispatcher = ioDispatcher,
            systemCapabilityCoordinator = coordinator,
        )
    }

    private fun createRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun kotlinx.coroutines.test.TestScope.awaitCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate() && System.nanoTime() < deadline) {
            advanceUntilIdle()
            Thread.sleep(10L)
        }
        advanceUntilIdle()
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
    }
}
