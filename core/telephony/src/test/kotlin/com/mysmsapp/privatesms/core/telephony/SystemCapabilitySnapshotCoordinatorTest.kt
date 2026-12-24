package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ExactAlarmDeliveryMode
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SystemCapabilitySnapshotCoordinatorTest {
    @Test
    fun `refresh runs all provider queries on ioDispatcher and deduplicates concurrent callers`() =
        runBlocking {
            val callerThreadName = Thread.currentThread().name
            val executor = Executors.newSingleThreadExecutor { Thread(it, "capability-io-worker") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val enteredLatch = CountDownLatch(1)
                val releaseLatch = CountDownLatch(1)
                val violations = AtomicInteger(0)
                val counts = IntArray(4)
                val onCall: (Int) -> Unit = { idx ->
                    if (Thread.currentThread().name == callerThreadName) violations.incrementAndGet()
                    synchronized(counts) { counts[idx]++ }
                }
                val coordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(
                        activeSimProvider =
                            createFakeSimProvider(
                                hasPerm = { true },
                                sims = { sampleDualSims() },
                                onPermCall = { onCall(0) },
                                onGetSimsCall = {
                                    onCall(1)
                                    enteredLatch.countDown()
                                    assertTrue(releaseLatch.await(5, TimeUnit.SECONDS))
                                },
                            ),
                        smsRoleController = createFakeRoleController(roleHeld = { true }) { onCall(2) },
                        exactAlarmCapability = createFakeExactAlarmCapability(canSchedule = { false }) { onCall(3) },
                        ioDispatcher = ioDispatcher,
                    )

                val first = async(Dispatchers.Default) { coordinator.refresh() }
                assertTrue(enteredLatch.await(5, TimeUnit.SECONDS))
                val second =
                    async(
                        context = Dispatchers.Default,
                        start = CoroutineStart.UNDISPATCHED,
                    ) {
                        coordinator.refresh()
                    }
                releaseLatch.countDown()

                val snap1 = first.await()
                val snap2 = second.await()
                assertEquals(0, violations.get())
                assertEquals(listOf(1, 1, 1, 1), counts.toList())
                assertEquals(snap1, snap2)
                assertTrue(snap1.hasLoaded && snap1.hasReadPhoneStatePermission && snap1.isSmsRoleHeld)
                assertEquals(2, snap1.availableSims.size)
                assertFalse(snap1.canScheduleExactAlarms)
                assertEquals(snap1, coordinator.snapshot.value)
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `refresh skips getActiveSims when READ_PHONE_STATE is denied and picks up subsequent grant`() =
        runBlocking {
            val permissionGranted = AtomicBoolean(false)
            val roleHeld = AtomicBoolean(false)
            val getActiveSimsCalls = AtomicInteger(0)
            val executor = Executors.newSingleThreadExecutor()
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(
                        activeSimProvider =
                            createFakeSimProvider(
                                hasPerm = { permissionGranted.get() },
                                sims = { sampleDualSims() },
                                onGetSimsCall = { getActiveSimsCalls.incrementAndGet() },
                            ),
                        smsRoleController = createFakeRoleController(roleHeld = { roleHeld.get() }),
                        exactAlarmCapability = createFakeExactAlarmCapability(canSchedule = { true }),
                        ioDispatcher = ioDispatcher,
                    )

                val denied = coordinator.refresh()
                assertFalse(denied.hasReadPhoneStatePermission)
                assertTrue(denied.availableSims.isEmpty())
                assertFalse(denied.isSmsRoleHeld)
                assertEquals(0, getActiveSimsCalls.get())

                permissionGranted.set(true)
                roleHeld.set(true)
                val granted = coordinator.refresh()
                assertTrue(granted.hasReadPhoneStatePermission)
                assertEquals(2, granted.availableSims.size)
                assertTrue(granted.isSmsRoleHeld)
                assertEquals(1, getActiveSimsCalls.get())
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `DirectBootScheduleCoordinator stays synchronized bidirectionally with SystemCapabilitySnapshotCoordinator`() =
        runBlocking {
            val exactAllowed = AtomicBoolean(true)
            val observedAlarmThread = AtomicReference<String?>(null)
            val executor = Executors.newSingleThreadExecutor { Thread(it, "sync-io-worker") }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val exactAlarmCapability =
                    createFakeExactAlarmCapability(
                        canSchedule = { exactAllowed.get() },
                        onCall = { observedAlarmThread.set(Thread.currentThread().name) },
                    )
                val capabilityCoordinator =
                    DefaultSystemCapabilitySnapshotCoordinator(
                        activeSimProvider = EmptyActiveSimProvider,
                        smsRoleController = createFakeRoleController(roleHeld = { true }),
                        exactAlarmCapability = exactAlarmCapability,
                        ioDispatcher = ioDispatcher,
                    )
                val scheduleCoordinator =
                    buildDirectBootCoordinator(
                        exactAlarmCapability = exactAlarmCapability,
                        systemCapabilityCoordinator = capabilityCoordinator,
                        ioDispatcher = ioDispatcher,
                    )

                assertTrue(scheduleCoordinator.canScheduleExactAlarms.value)
                assertTrue(capabilityCoordinator.snapshot.value.canScheduleExactAlarms)

                // Change exact-alarm capability via SystemCapabilitySnapshotCoordinator -> syncs to DirectBootScheduleCoordinator
                exactAllowed.set(false)
                val refreshed = capabilityCoordinator.refreshExactAlarmCapability()
                assertFalse(refreshed)
                assertTrue(
                    "Expected IO worker thread, got ${observedAlarmThread.get()}",
                    observedAlarmThread.get()?.startsWith("sync-io-worker") == true,
                )
                assertFalse(capabilityCoordinator.snapshot.value.canScheduleExactAlarms)
                assertFalse(scheduleCoordinator.canScheduleExactAlarms.value)
                assertEquals(ExactAlarmDeliveryMode.INEXACT_FALLBACK, scheduleCoordinator.deliveryMode.value)

                // Change back via DirectBootScheduleCoordinator -> syncs to SystemCapabilitySnapshotCoordinator
                exactAllowed.set(true)
                assertTrue(scheduleCoordinator.refreshExactAlarmCapabilityState())
                assertTrue(scheduleCoordinator.canScheduleExactAlarms.value)
                assertEquals(ExactAlarmDeliveryMode.EXACT, scheduleCoordinator.deliveryMode.value)
                assertTrue(capabilityCoordinator.snapshot.value.canScheduleExactAlarms)
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    private fun buildDirectBootCoordinator(
        exactAlarmCapability: ExactAlarmCapability,
        systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): DirectBootScheduleCoordinator {
        val context: Context = ApplicationProvider.getApplicationContext<Application>()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val noOpFallback =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
            fallbackWorkScheduler = noOpFallback,
            reminderDaoProvider = Provider { error("Unused in test") },
            ledgerDaoProvider = Provider { error("Unused in test") },
            radioDispatcherProvider = Provider { error("Unused in test") },
            ioDispatcher = ioDispatcher,
            systemCapabilityCoordinator = systemCapabilityCoordinator,
        )
    }

    private fun createFakeSimProvider(
        hasPerm: () -> Boolean,
        sims: () -> List<ActiveSimSlot>,
        onPermCall: () -> Unit = {},
        onGetSimsCall: () -> Unit = {},
    ): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean {
                onPermCall()
                return hasPerm()
            }

            override fun getActiveSims(): List<ActiveSimSlot> {
                onGetSimsCall()
                return sims()
            }

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun createFakeRoleController(
        roleHeld: () -> Boolean,
        onCall: () -> Unit = {},
    ): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean {
                onCall()
                return roleHeld()
            }

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun createFakeExactAlarmCapability(
        canSchedule: () -> Boolean,
        onCall: () -> Unit = {},
    ): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean {
                onCall()
                return canSchedule()
            }

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }

    private fun sampleDualSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel", isDefaultSms = true),
            ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "Jio", isDefaultSms = false),
        )
}
