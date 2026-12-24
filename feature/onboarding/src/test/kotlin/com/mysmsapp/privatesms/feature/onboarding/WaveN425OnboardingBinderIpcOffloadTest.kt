package com.mysmsapp.privatesms.feature.onboarding

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
class WaveN425OnboardingBinderIpcOffloadTest {
    private val mainThreadName = "onboarding-test-main"
    private val ioThreadName = "onboarding-test-io"

    private lateinit var mainExecutor: java.util.concurrent.ExecutorService
    private lateinit var ioExecutor: java.util.concurrent.ExecutorService
    private lateinit var mainDispatcher: CoroutineDispatcher
    private lateinit var ioDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
        mainExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, mainThreadName) }
        ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadName) }
        mainDispatcher = mainExecutor.asCoroutineDispatcher()
        ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        ioExecutor.shutdownNow()
        mainExecutor.shutdownNow()
    }

    @Test
    fun constructionAndLifecycleRoleChecks_runExclusivelyOnIoDispatcher_neverOnMainThread() {
        val recordedCalls = CopyOnWriteArrayList<Pair<String, String>>()
        val roleHeld = AtomicBoolean(false)
        val contactsGranted = AtomicBoolean(false)

        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification {
                    recordedCalls.add("classifyInstallSource" to Thread.currentThread().name)
                    return InstallSourceClassification.fromApi33InstallSource(34, 4)
                }

                override fun detectOemSkin(): OemSkin {
                    recordedCalls.add("detectOemSkin" to Thread.currentThread().name)
                    return OemSkin.SAMSUNG
                }
            }
        val roleController =
            RecordingRoleController(
                roleHeldProvider = { roleHeld.get() },
                recordedCalls = recordedCalls,
            )
        val contactsResolver =
            RecordingContactsResolver(
                grantedProvider = { contactsGranted.get() },
                recordedCalls = recordedCalls,
            )

        lateinit var vm: OnboardingViewModel
        runOnMainBlocking {
            vm =
                OnboardingViewModel(
                    installSourceDetector = detector,
                    smsRoleController = roleController,
                    onboardingStateStore = FakeOnboardingStore(),
                    backgroundInboxSorter = FakeInboxSorter(),
                    contactsResolver = contactsResolver,
                    ioDispatcher = ioDispatcher,
                )
        }

        awaitCondition { vm.uiState.value.installSource.isRestrictedSettingsGuarded }
        assertEquals(OemSkin.SAMSUNG, vm.uiState.value.selectedOemSkin)
        assertTrue(vm.uiState.value.isOemGuideExpanded)

        runOnMainBlocking { vm.onRequestInitialSmsRoleClicked() }
        awaitCondition { vm.uiState.value.step == OnboardingStep.ROLE_TRIGGER }

        runOnMainBlocking { vm.onSmsRoleRequestResult() }
        awaitCondition { vm.uiState.value.step == OnboardingStep.APP_INFO_UNLOCK }

        runOnMainBlocking { vm.onManualRetryRoleClicked() }
        awaitCondition { vm.uiState.value.step == OnboardingStep.FINAL_GRANT }

        roleHeld.set(true)
        contactsGranted.set(true)
        runOnMainBlocking { vm.onForegroundResume() }
        awaitCondition { vm.uiState.value.step == OnboardingStep.NOTIFICATIONS }

        runOnMainBlocking { vm.onSkipToInboxClicked() }
        awaitCondition { vm.uiState.value.step == OnboardingStep.COMPLETED }

        assertTrue("Expected platform IPC calls to be recorded", recordedCalls.isNotEmpty())
        val mainThreadCalls = recordedCalls.filter { (_, thread) -> thread.startsWith(mainThreadName) }
        assertTrue("Zero Binder IPC calls may execute on the main thread, found: $mainThreadCalls", mainThreadCalls.isEmpty())
        assertTrue(
            "All recorded IPC calls must execute on the IO dispatcher, found: $recordedCalls",
            recordedCalls.all { (_, thread) -> thread.startsWith(ioThreadName) },
        )
    }

    @Test
    fun rapidForegroundResume_cancelsPriorInFlightRefresh_soStaleCompletionCannotOverwriteNewerState() {
        val firstCallStarted = CountDownLatch(1)
        val releaseFirstCall = CountDownLatch(1)
        val callCount = AtomicInteger(0)

        val multiThreadIo = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "$ioThreadName-pool") }
        val poolDispatcher = multiThreadIo.asCoroutineDispatcher()
        try {
            val roleController =
                object : SmsRoleController {
                    override val sdkInt: Int = 34
                    override val packageName: String = "com.mysmsapp.privatesms"

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean =
                        when (callCount.incrementAndGet()) {
                            1 -> false // initial hydration
                            2 -> {
                                // First onForegroundResume: slow stale result (roleHeld = false)
                                firstCallStarted.countDown()
                                releaseFirstCall.await(2, TimeUnit.SECONDS)
                                false
                            }
                            else -> true // Second onForegroundResume: newer state (roleHeld = true)
                        }

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_REQUEST_ROLE_SMS")

                    override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                }

            val detector =
                object : InstallSourceDetector {
                    override fun classifyInstallSource(): InstallSourceClassification =
                        InstallSourceClassification.fromApi33InstallSource(34, 4)

                    override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
                }

            val vm =
                OnboardingViewModel(
                    installSourceDetector = detector,
                    smsRoleController = roleController,
                    onboardingStateStore = FakeOnboardingStore(),
                    backgroundInboxSorter = FakeInboxSorter(),
                    ioDispatcher = poolDispatcher,
                )
            awaitCondition { callCount.get() >= 1 }

            // Trigger first (stale) resume refresh and wait until it is executing on IO
            runOnMainBlocking { vm.onForegroundResume() }
            assertTrue(firstCallStarted.await(2, TimeUnit.SECONDS))

            // Trigger newer resume refresh which should cancel the stale job and advance to NOTIFICATIONS
            runOnMainBlocking { vm.onForegroundResume() }
            awaitCondition { vm.uiState.value.step == OnboardingStep.NOTIFICATIONS }

            // Release the stale first call and confirm it does not overwrite newer state
            releaseFirstCall.countDown()
            Thread.sleep(50L)
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
            assertTrue(vm.uiState.value.isSmsRoleHeld)
        } finally {
            multiThreadIo.shutdownNow()
        }
    }

    @Test
    fun simulatedBinderLatencyBenchmark_keepsMainThreadConstructionAndResumeSubIpcDuration() {
        val simulatedIpcLatencyMs = 45L
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification {
                    Thread.sleep(simulatedIpcLatencyMs)
                    return InstallSourceClassification.fromApi33InstallSource(34, 4)
                }

                override fun detectOemSkin(): OemSkin {
                    Thread.sleep(simulatedIpcLatencyMs)
                    return OemSkin.PIXEL
                }
            }
        val roleController =
            object : SmsRoleController {
                override val sdkInt: Int = 34
                override val packageName: String = "com.mysmsapp.privatesms"

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean {
                    Thread.sleep(simulatedIpcLatencyMs)
                    return false
                }

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_REQUEST_ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            }

        // Baseline synchronous cost: 3 Binder IPC calls (classifyInstallSource + detectOemSkin + isSmsRoleHeld)
        val syncBaselineMs =
            TimeUnit.NANOSECONDS.toMillis(
                measureNanoTime {
                    detector.classifyInstallSource()
                    detector.detectOemSkin()
                    roleController.isSmsRoleHeld()
                },
            )
        assertTrue(
            "Expected simulated sync baseline >= ${simulatedIpcLatencyMs * 3}ms, was ${syncBaselineMs}ms",
            syncBaselineMs >= simulatedIpcLatencyMs * 3,
        )

        warmUpOnboardingViewModel()

        // Offloaded main-thread cost for construction + onForegroundResume should not block on simulated IPC
        var mainThreadElapsedMs = 0L
        lateinit var vm: OnboardingViewModel
        runOnMainBlocking {
            mainThreadElapsedMs =
                TimeUnit.NANOSECONDS.toMillis(
                    measureNanoTime {
                        vm =
                            OnboardingViewModel(
                                installSourceDetector = detector,
                                smsRoleController = roleController,
                                onboardingStateStore = FakeOnboardingStore(),
                                backgroundInboxSorter = FakeInboxSorter(),
                                ioDispatcher = ioDispatcher,
                            )
                        vm.onForegroundResume()
                    },
                )
        }

        assertTrue(
            "Main-thread dispatch (${mainThreadElapsedMs}ms) must stay far below synchronous IPC baseline (${syncBaselineMs}ms)",
            mainThreadElapsedMs < simulatedIpcLatencyMs,
        )
        awaitCondition { vm.uiState.value.installSource.isRestrictedSettingsGuarded }
        assertFalse(vm.uiState.value.isSmsRoleHeld)
    }

    private fun warmUpOnboardingViewModel() {
        val warmupVm =
            OnboardingViewModel(
                installSourceDetector =
                    object : InstallSourceDetector {
                        override fun classifyInstallSource(): InstallSourceClassification =
                            InstallSourceClassification.fromApi33InstallSource(34, 4)

                        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
                    },
                smsRoleController =
                    RecordingRoleController(
                        roleHeldProvider = { false },
                        recordedCalls = CopyOnWriteArrayList(),
                    ),
                onboardingStateStore = FakeOnboardingStore(),
                backgroundInboxSorter = FakeInboxSorter(),
                ioDispatcher = ioDispatcher,
            )
        warmupVm.onForegroundResume()
    }

    private fun runOnMainBlocking(block: () -> Unit) {
        val future = mainExecutor.submit(block)
        future.get(5, TimeUnit.SECONDS)
    }

    private fun awaitCondition(
        timeoutMs: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            Thread.sleep(5L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    private class RecordingRoleController(
        private val roleHeldProvider: () -> Boolean,
        private val recordedCalls: CopyOnWriteArrayList<Pair<String, String>>,
    ) : SmsRoleController {
        override val sdkInt: Int = 34
        override val packageName: String = "com.mysmsapp.privatesms"

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean {
            recordedCalls.add("isSmsRoleHeld" to Thread.currentThread().name)
            return roleHeldProvider()
        }

        override fun isNotificationsPermissionGranted(): Boolean {
            recordedCalls.add("isNotificationsPermissionGranted" to Thread.currentThread().name)
            return true
        }

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_REQUEST_ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class RecordingContactsResolver(
        private val grantedProvider: () -> Boolean,
        private val recordedCalls: CopyOnWriteArrayList<Pair<String, String>>,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean {
            recordedCalls.add("hasReadContactsPermission" to Thread.currentThread().name)
            return grantedProvider()
        }

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() = Unit
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Incomplete)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class FakeInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit

        override fun syncAuthorizationState() = Unit
    }
}
