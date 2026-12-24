package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.AndroidActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultSystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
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
import org.junit.Assert.assertFalse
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
class ComposeSystemCapabilityCoordinatorTest {
    private val mainTestDispatcher = StandardTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(mainTestDispatcher)
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `ComposeViewModel init, refreshRoleState, and onOpenScheduleSheet perform zero main-thread IPCs`() =
        runTest(mainTestDispatcher) {
            val mainThreadId = Thread.currentThread().id
            val executor = Executors.newSingleThreadExecutor { Thread(it, "compose-cap-io") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val mainThreadIpcViolations = AtomicInteger(0)
                val exactAlarmAllowed = AtomicBoolean(false)
                val exactAlarmCalls = AtomicInteger(0)
                val simCalls = AtomicInteger(0)
                val roleCalls = AtomicInteger(0)
                val alarmRefreshDone = CountDownLatch(1)
                val simProvider = createThreadAssertingSimProvider(mainThreadId, mainThreadIpcViolations, simCalls)
                val roleController = createThreadAssertingRoleController(mainThreadId, mainThreadIpcViolations, roleCalls)
                val alarmCapability =
                    object : ExactAlarmCapability {
                        override fun canScheduleExactAlarms(): Boolean {
                            if (Thread.currentThread().id == mainThreadId) mainThreadIpcViolations.incrementAndGet()
                            if (exactAlarmCalls.incrementAndGet() >= 2) alarmRefreshDone.countDown()
                            return exactAlarmAllowed.get()
                        }

                        override fun createRequestExactAlarmIntent(): Intent = Intent()
                    }
                val coordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(simProvider, roleController, alarmCapability, ioDispatcher)
                val viewModel =
                    ComposeViewModel(
                        savedStateHandle =
                            SavedStateHandle(
                                mapOf(
                                    ComposeDestination::recipients.name to "+919820144120",
                                    ComposeDestination::body.name to "Hello schedule",
                                ),
                            ),
                        smsRoleController = roleController,
                        outboundSmsCustodyHandler = createOutboundHandler(),
                        activeSimProvider = simProvider,
                        exactAlarmCapability = alarmCapability,
                        ioDispatcher = ioDispatcher,
                        systemCapabilityCoordinator = coordinator,
                    )

                assertEquals(
                    listOf(0, 0, 0, 0),
                    listOf(mainThreadIpcViolations.get(), simCalls.get(), roleCalls.get(), exactAlarmCalls.get()),
                )

                advanceUntilIdle()
                awaitCondition { viewModel.uiState.value.availableSims.size == 2 && viewModel.uiState.value.isSmsRoleHeld }
                assertFalse(viewModel.uiState.value.canScheduleExactAlarms)

                exactAlarmAllowed.set(true)
                viewModel.onOpenScheduleSheet()
                assertTrue(viewModel.uiState.value.showScheduleSheet)
                assertEquals(0, mainThreadIpcViolations.get())

                advanceUntilIdle()
                assertTrue(alarmRefreshDone.await(5, TimeUnit.SECONDS))
                awaitCondition { viewModel.uiState.value.canScheduleExactAlarms }
                assertEquals(0, mainThreadIpcViolations.get())
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `ComposeViewModel init followed immediately by refreshRoleState deduplicates SIM and role IPCs`() =
        runTest(mainTestDispatcher) {
            val simCalls = AtomicInteger(0)
            val roleCalls = AtomicInteger(0)
            val alarmCalls = AtomicInteger(0)
            val clearCacheCalls = AtomicInteger(0)
            val contactsPermGranted = AtomicBoolean(false)

            val simProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> {
                        simCalls.incrementAndGet()
                        return sampleDualSims()
                    }

                    override fun getDefaultSmsSubscriptionId(): Int = 1
                }
            val roleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean {
                        roleCalls.incrementAndGet()
                        return true
                    }

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                }
            val alarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean {
                        alarmCalls.incrementAndGet()
                        return true
                    }

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                }
            val contactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = contactsPermGranted.get()

                    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

                    override fun clearCache() {
                        clearCacheCalls.incrementAndGet()
                    }
                }

            val coordinator =
                DefaultSystemCapabilitySnapshotCoordinator(
                    activeSimProvider = simProvider,
                    smsRoleController = roleController,
                    exactAlarmCapability = alarmCapability,
                    ioDispatcher = mainTestDispatcher,
                )
            val viewModel =
                ComposeViewModel(
                    savedStateHandle = SavedStateHandle(),
                    smsRoleController = roleController,
                    outboundSmsCustodyHandler = createOutboundHandler(),
                    activeSimProvider = simProvider,
                    exactAlarmCapability = alarmCapability,
                    contactsResolver = contactsResolver,
                    ioDispatcher = mainTestDispatcher,
                    systemCapabilityCoordinator = coordinator,
                )

            // Immediately simulate LifecycleResumeEffect(Unit) firing right after init
            viewModel.refreshRoleState()
            advanceUntilIdle()

            assertEquals(1, simCalls.get())
            assertEquals(1, roleCalls.get())
            assertEquals(1, alarmCalls.get())
            assertEquals(2, viewModel.uiState.value.availableSims.size)
            assertEquals(1, viewModel.uiState.value.selectedSubscriptionId)
            assertTrue(viewModel.uiState.value.isSmsRoleHeld)

            // Verify manual SIM override and contacts permission cache invalidation on subsequent resume
            viewModel.onSelectSim(2)
            contactsPermGranted.set(true)
            viewModel.refreshRoleState()
            advanceUntilIdle()

            assertEquals(2, viewModel.uiState.value.selectedSubscriptionId)
            assertTrue(viewModel.uiState.value.hasReadContactsPermission)
            assertEquals(1, clearCacheCalls.get())
        }

    @Test
    fun `regression check records zero main-thread SubscriptionManager RoleManager AlarmManager calls on Compose open`() =
        runTest(mainTestDispatcher) {
            val mainThreadServiceCalls = AtomicInteger(0)
            val trackingContext =
                object : ContextWrapper(context) {
                    override fun getSystemService(name: String): Any? {
                        val isTargetService =
                            name == Context.TELEPHONY_SUBSCRIPTION_SERVICE ||
                                name == Context.ROLE_SERVICE ||
                                name == Context.ALARM_SERVICE
                        if (isTargetService && Looper.myLooper() == Looper.getMainLooper()) {
                            mainThreadServiceCalls.incrementAndGet()
                        }
                        return super.getSystemService(name)
                    }
                }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "compose-regression-io") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val activeSimProvider = AndroidActiveSimProvider(trackingContext)
                val roleController = AndroidSmsRoleController(trackingContext)
                val exactAlarmCapability = AndroidExactAlarmCapability(trackingContext)
                val coordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(
                        activeSimProvider = activeSimProvider,
                        smsRoleController = roleController,
                        exactAlarmCapability = exactAlarmCapability,
                        ioDispatcher = ioDispatcher,
                    )

                val startNanos = System.nanoTime()
                val viewModel =
                    ComposeViewModel(
                        savedStateHandle =
                            SavedStateHandle(
                                mapOf(
                                    ComposeDestination::recipients.name to "+919820144120",
                                    ComposeDestination::body.name to "Benchmark draft",
                                ),
                            ),
                        smsRoleController = roleController,
                        outboundSmsCustodyHandler = createOutboundHandler(),
                        activeSimProvider = activeSimProvider,
                        exactAlarmCapability = exactAlarmCapability,
                        ioDispatcher = ioDispatcher,
                        systemCapabilityCoordinator = coordinator,
                    )
                viewModel.refreshRoleState()
                viewModel.onOpenScheduleSheet()
                val mainThreadDurationMs = (System.nanoTime() - startNanos) / 1_000_000L

                advanceUntilIdle()
                assertEquals(
                    "Expected 0 main-thread SubscriptionManager/RoleManager/AlarmManager calls (took ${mainThreadDurationMs}ms)",
                    0,
                    mainThreadServiceCalls.get(),
                )
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    private fun createThreadAssertingSimProvider(
        mainThreadId: Long,
        violations: AtomicInteger,
        calls: AtomicInteger,
    ): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean {
                if (Thread.currentThread().id == mainThreadId) violations.incrementAndGet()
                return true
            }

            override fun getActiveSims(): List<ActiveSimSlot> {
                if (Thread.currentThread().id == mainThreadId) violations.incrementAndGet()
                calls.incrementAndGet()
                return sampleDualSims()
            }

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun createThreadAssertingRoleController(
        mainThreadId: Long,
        violations: AtomicInteger,
        calls: AtomicInteger,
    ): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean {
                if (Thread.currentThread().id == mainThreadId) violations.incrementAndGet()
                calls.incrementAndGet()
                return true
            }

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun createOutboundHandler(): OutboundSmsCustodyHandler =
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

    private fun sampleDualSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel", isDefaultSms = true),
            ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "Jio", isDefaultSms = false),
        )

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
