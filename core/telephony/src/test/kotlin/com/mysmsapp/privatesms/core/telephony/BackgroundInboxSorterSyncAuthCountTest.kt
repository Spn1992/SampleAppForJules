package com.mysmsapp.privatesms.core.telephony

import android.content.Intent
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundInboxSorterSyncAuthCountTest {
    @Test
    fun `syncAuthorizationState checks onboarding and SMS role only once on initial sort transition`() =
        runTest {
            val onboardingStore = CountingOnboardingStateStore(OnboardingCompletionState.Completed)
            val roleController = CountingSmsRoleController(held = true)
            val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
            val counterCalls = AtomicInteger(0)
            val counter =
                object : TelephonyInboxCounter {
                    override suspend fun countInboxMessagesReadOnly(): Int = counterCalls.incrementAndGet() * 10
                }
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = onboardingStore,
                    smsRoleController = roleController,
                    accessGuard = accessGuard,
                    inboxCounter = counter,
                    ioDispatcher = ioDispatcher,
                )

            sorter.syncAuthorizationState()

            // Before the launched IO coroutine runs, syncAuthorizationState itself must check
            // onboarding and ROLE_SMS once (not re-enter accessGuard.canReadHistoricalTelephony).
            assertEquals(1, onboardingStore.totalSyncChecks())
            assertEquals(1, roleController.isSmsRoleHeldCalls.get())

            testScheduler.advanceUntilIdle()
            assertEquals(1, counterCalls.get())
            assertEquals(InboxSortingState.UpToDate(categorizedMessages = 10), sorter.sortingState.value)
        }

    @Test
    fun `syncAuthorizationState checks onboarding and SMS role only once on refresh transition`() =
        runTest {
            val onboardingStore = CountingOnboardingStateStore(OnboardingCompletionState.Completed)
            val roleController = CountingSmsRoleController(held = true)
            val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
            val counter =
                object : TelephonyInboxCounter {
                    override suspend fun countInboxMessagesReadOnly(): Int = 5
                }
            val loaderCalls = AtomicInteger(0)
            val loader =
                object : TelephonyInboxThreadLoader {
                    override suspend fun loadThreadsReadOnly(onProgress: (processed: Int, total: Int) -> Unit): List<InboxThreadSummary> {
                        loaderCalls.incrementAndGet()
                        return emptyList()
                    }
                }
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = onboardingStore,
                    smsRoleController = roleController,
                    accessGuard = accessGuard,
                    inboxCounter = counter,
                    ioDispatcher = ioDispatcher,
                    threadLoader = loader,
                )

            // Reach UpToDate first.
            sorter.syncAuthorizationState()
            testScheduler.advanceUntilIdle()
            assertEquals(InboxSortingState.UpToDate(categorizedMessages = 5), sorter.sortingState.value)

            onboardingStore.resetCounts()
            roleController.isSmsRoleHeldCalls.set(0)

            sorter.syncAuthorizationState()

            assertEquals(1, onboardingStore.totalSyncChecks())
            assertEquals(1, roleController.isSmsRoleHeldCalls.get())

            testScheduler.advanceUntilIdle()
            assertEquals(2, loaderCalls.get())
        }

    @Test
    fun `direct startInitialSortIfAuthorized refreshInboxIfAuthorized and TelephonyAccessGuard remain fail-closed`() =
        runTest {
            val onboardingStore = CountingOnboardingStateStore(OnboardingCompletionState.Incomplete)
            val roleController = CountingSmsRoleController(held = false)
            val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
            val counterCalls = AtomicInteger(0)
            val loaderCalls = AtomicInteger(0)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = onboardingStore,
                    smsRoleController = roleController,
                    accessGuard = accessGuard,
                    inboxCounter =
                        object : TelephonyInboxCounter {
                            override suspend fun countInboxMessagesReadOnly(): Int = counterCalls.incrementAndGet()
                        },
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    threadLoader =
                        object : TelephonyInboxThreadLoader {
                            override suspend fun loadThreadsReadOnly(
                                onProgress: (processed: Int, total: Int) -> Unit,
                            ): List<InboxThreadSummary> {
                                loaderCalls.incrementAndGet()
                                return emptyList()
                            }
                        },
                )

            assertFalse(accessGuard.canAcceptInboundCustody())
            assertFalse(accessGuard.canReadHistoricalTelephony())

            sorter.startInitialSortIfAuthorized()
            sorter.refreshInboxIfAuthorized()
            testScheduler.advanceUntilIdle()
            assertEquals(0, counterCalls.get())
            assertEquals(0, loaderCalls.get())
            assertEquals(InboxSortingState.BlockedUntilOnboardingComplete, sorter.sortingState.value)

            // Role granted while onboarding still incomplete -> inbound custody allowed, historical reads still blocked.
            roleController.held = true
            assertTrue(accessGuard.canAcceptInboundCustody())
            assertFalse(accessGuard.canReadHistoricalTelephony())
            sorter.refreshInboxIfAuthorized()
            testScheduler.advanceUntilIdle()
            assertEquals(0, loaderCalls.get())

            // Onboarding completed then role revoked -> both blocked.
            onboardingStore.state.value = OnboardingCompletionState.Completed
            roleController.held = false
            assertFalse(accessGuard.canAcceptInboundCustody())
            assertFalse(accessGuard.canReadHistoricalTelephony())
            sorter.startInitialSortIfAuthorized()
            testScheduler.advanceUntilIdle()
            assertEquals(0, counterCalls.get())
            assertEquals(InboxSortingState.PausedDefaultSmsRoleLost, sorter.sortingState.value)
        }

    private class CountingOnboardingStateStore(
        initialState: OnboardingCompletionState,
    ) : OnboardingStateStore {
        val state = MutableStateFlow(initialState)
        val completionStateSyncCalls = AtomicInteger(0)
        val isOnboardingCompletedSyncCalls = AtomicInteger(0)

        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState {
            completionStateSyncCalls.incrementAndGet()
            return state.value
        }

        override fun isOnboardingCompletedSync(): Boolean {
            isOnboardingCompletedSyncCalls.incrementAndGet()
            return state.value == OnboardingCompletionState.Completed
        }

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }

        fun totalSyncChecks(): Int = completionStateSyncCalls.get() + isOnboardingCompletedSyncCalls.get()

        fun resetCounts() {
            completionStateSyncCalls.set(0)
            isOnboardingCompletedSyncCalls.set(0)
        }
    }

    private class CountingSmsRoleController(
        @Volatile var held: Boolean,
    ) : SmsRoleController {
        val isSmsRoleHeldCalls = AtomicInteger(0)

        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean {
            isSmsRoleHeldCalls.incrementAndGet()
            return held
        }

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.action.REQUEST_SMS_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.action.APP_INFO")
    }
}
