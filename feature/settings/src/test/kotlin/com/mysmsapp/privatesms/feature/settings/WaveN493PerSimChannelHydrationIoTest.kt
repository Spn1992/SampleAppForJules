package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN493PerSimChannelHydrationIoTest {
    private lateinit var appContext: Context
    private lateinit var database: PrivateSmsDatabase
    private val mainDispatcher = UnconfinedTestDispatcher()

    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Jio",
            displayName = "Jio 4G",
            isDefaultSms = true,
        )
    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = false,
        )

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        appContext = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(appContext, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `observePreferences offloads ensureAndReadSimSlotChannels to ioDispatcher rather than main dispatcher`() =
        runTest(mainDispatcher) {
            val backgroundDispatcher = StandardTestDispatcher(testScheduler)
            val trackingDispatcher = TrackingDispatcher(backgroundDispatcher)
            val mainThreadNotificationLookups = AtomicInteger(0)
            val ioNotificationLookups = AtomicInteger(0)
            val recordingContext =
                NotificationLookupRecordingContext(
                    base = appContext,
                    onNotificationManagerLookup = {
                        if (trackingDispatcher.isExecutingOnIo.get()) {
                            ioNotificationLookups.incrementAndGet()
                        } else {
                            mainThreadNotificationLookups.incrementAndGet()
                        }
                    },
                )
            val store = SettingsExperiencePreferencesStore(database.appMetadataDao())
            val viewModel =
                createViewModel(
                    context = recordingContext,
                    store = store,
                    activeSims = listOf(sim1, sim2),
                    ioDispatcher = trackingDispatcher,
                )

            // Populate activeSims while perSimNotificationChannelsEnabled is false.
            backgroundDispatcher.scheduler.advanceUntilIdle()
            val initialState = viewModel.uiState.value
            assertEquals(listOf(sim1, sim2), initialState.activeSims)
            assertTrue(initialState.simNotificationChannels.isEmpty())

            // Reset counters after initial system hydration so we observe only the preference emission.
            mainThreadNotificationLookups.set(0)
            ioNotificationLookups.set(0)
            val notificationManager = appContext.getSystemService(NotificationManager::class.java)
            assertNull(notificationManager.getNotificationChannel("messages_sim_slot_1"))

            // Emit perSimNotificationChannelsEnabled = true via observePreferences().
            store.setPerSimNotificationChannelsEnabled(true)

            // Preference state updates immediately on main, while IPC has not run yet.
            val pendingState = viewModel.uiState.value
            assertTrue(pendingState.perSimNotificationChannelsEnabled)
            assertTrue(
                "simNotificationChannels must remain empty until ioDispatcher executes hydration",
                pendingState.simNotificationChannels.isEmpty(),
            )
            assertEquals(
                "NotificationManager IPC must not run on the main dispatcher",
                0,
                mainThreadNotificationLookups.get(),
            )
            assertNull(notificationManager.getNotificationChannel("messages_sim_slot_1"))

            // Advance ioDispatcher -> ensureAndReadSimSlotChannels executes on ioDispatcher and populates state.
            backgroundDispatcher.scheduler.advanceUntilIdle()

            assertEquals(0, mainThreadNotificationLookups.get())
            assertTrue("Expected NotificationManager IPC to execute on ioDispatcher", ioNotificationLookups.get() > 0)
            assertNotNull(notificationManager.getNotificationChannel("messages_sim_slot_1"))
            val hydratedIds =
                viewModel.uiState.value.simNotificationChannels
                    .map { it.channelId }
            assertEquals(listOf("messages_sim_slot_1", "messages_sim_slot_2"), hydratedIds)
        }

    @Test
    fun `disabling perSimNotificationChannelsEnabled while queued cancels pending hydration job`() =
        runTest(mainDispatcher) {
            val backgroundDispatcher = StandardTestDispatcher(testScheduler)
            val store = SettingsExperiencePreferencesStore(database.appMetadataDao())
            val viewModel =
                createViewModel(
                    context = appContext,
                    store = store,
                    activeSims = listOf(sim1, sim2),
                    ioDispatcher = backgroundDispatcher,
                )

            backgroundDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(sim1, sim2), viewModel.uiState.value.activeSims)

            val notificationManager = appContext.getSystemService(NotificationManager::class.java)
            assertNull(notificationManager.getNotificationChannel("messages_sim_slot_1"))

            // Queue hydration on ioDispatcher, then disable before ioDispatcher runs.
            store.setPerSimNotificationChannelsEnabled(true)
            assertTrue(viewModel.uiState.value.perSimNotificationChannelsEnabled)
            assertTrue(
                viewModel.uiState.value.simNotificationChannels
                    .isEmpty(),
            )

            store.setPerSimNotificationChannelsEnabled(false)
            assertFalse(viewModel.uiState.value.perSimNotificationChannelsEnabled)
            assertTrue(
                viewModel.uiState.value.simNotificationChannels
                    .isEmpty(),
            )

            backgroundDispatcher.scheduler.advanceUntilIdle()

            assertFalse(viewModel.uiState.value.perSimNotificationChannelsEnabled)
            assertTrue(
                viewModel.uiState.value.simNotificationChannels
                    .isEmpty(),
            )
            assertNull(
                "Cancelled hydration job must not register SIM channels",
                notificationManager.getNotificationChannel("messages_sim_slot_1"),
            )
        }

    @Test
    fun `disabling perSimNotificationChannelsEnabled during in-flight IPC ignores stale hydration result`() =
        runTest(mainDispatcher) {
            val executor = Executors.newSingleThreadExecutor()
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val gateEnabled = AtomicBoolean(false)
                val ipcStarted = CountDownLatch(1)
                val allowIpcToFinish = CountDownLatch(1)
                val gatedContext =
                    NotificationLookupRecordingContext(
                        base = appContext,
                        onNotificationManagerLookup = {
                            if (gateEnabled.compareAndSet(true, false)) {
                                ipcStarted.countDown()
                                allowIpcToFinish.await(5, TimeUnit.SECONDS)
                            }
                        },
                    )
                val store = SettingsExperiencePreferencesStore(database.appMetadataDao())
                val viewModel =
                    createViewModel(
                        context = gatedContext,
                        store = store,
                        activeSims = listOf(sim1, sim2),
                        ioDispatcher = ioDispatcher,
                    )

                // Wait for initial refreshSmsSignatureSettings to populate activeSims.
                executor.submit {}.get(5, TimeUnit.SECONDS)
                assertEquals(listOf(sim1, sim2), viewModel.uiState.value.activeSims)
                assertTrue(
                    viewModel.uiState.value.simNotificationChannels
                        .isEmpty(),
                )

                // Arm gate so ensureAndReadSimSlotChannels blocks mid-IPC on the IO thread.
                gateEnabled.set(true)
                store.setPerSimNotificationChannelsEnabled(true)
                assertTrue(
                    "Expected background hydration IPC to start on ioDispatcher",
                    ipcStarted.await(5, TimeUnit.SECONDS),
                )

                // Disable while IPC is in flight, then allow the IO call to return.
                store.setPerSimNotificationChannelsEnabled(false)
                assertFalse(viewModel.uiState.value.perSimNotificationChannelsEnabled)
                allowIpcToFinish.countDown()

                // Flush executor queue to ensure the in-flight coroutine has completely finished.
                executor.submit {}.get(5, TimeUnit.SECONDS)

                assertFalse(viewModel.uiState.value.perSimNotificationChannelsEnabled)
                assertTrue(
                    "Stale in-flight SIM channels must never be written after disabling",
                    viewModel.uiState.value.simNotificationChannels
                        .isEmpty(),
                )
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `new preference emission while hydration is pending cancels prior job and hydrates cleanly`() =
        runTest(mainDispatcher) {
            val backgroundDispatcher = StandardTestDispatcher(testScheduler)
            val store = SettingsExperiencePreferencesStore(database.appMetadataDao())
            val viewModel =
                createViewModel(
                    context = appContext,
                    store = store,
                    activeSims = listOf(sim1, sim2),
                    ioDispatcher = backgroundDispatcher,
                )

            backgroundDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(sim1, sim2), viewModel.uiState.value.activeSims)

            store.setPerSimNotificationChannelsEnabled(true)
            store.setHideNotificationPreviews(true)

            assertTrue(viewModel.uiState.value.perSimNotificationChannelsEnabled)
            assertTrue(viewModel.uiState.value.hideNotificationPreviews)
            assertTrue(
                viewModel.uiState.value.simNotificationChannels
                    .isEmpty(),
            )

            backgroundDispatcher.scheduler.advanceUntilIdle()

            assertTrue(viewModel.uiState.value.hideNotificationPreviews)
            assertEquals(
                listOf("messages_sim_slot_1", "messages_sim_slot_2"),
                viewModel.uiState.value.simNotificationChannels
                    .map { it.channelId },
            )
        }

    private fun createViewModel(
        context: Context,
        store: SettingsExperiencePreferencesStore,
        activeSims: List<ActiveSimSlot>,
        ioDispatcher: CoroutineDispatcher,
    ): SettingsViewModel =
        SettingsViewModel(
            context = context,
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = FakeSmsRoleController(),
            backgroundInboxSorter = FakeInboxSorter(),
            activeSimProvider =
                object : ActiveSimProvider {
                    override fun getActiveSims(): List<ActiveSimSlot> = activeSims

                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getDefaultSmsSubscriptionId(): Int = activeSims.firstOrNull()?.subscriptionId ?: -1
                },
            settingsExperiencePreferencesStore = store,
            ioDispatcher = ioDispatcher,
        )

    private class TrackingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val isExecutingOnIo = AtomicBoolean(false)

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            delegate.dispatch(context) {
                isExecutingOnIo.set(true)
                try {
                    block.run()
                } finally {
                    isExecutingOnIo.set(false)
                }
            }
        }
    }

    private class NotificationLookupRecordingContext(
        base: Context,
        private val onNotificationManagerLookup: () -> Unit,
    ) : ContextWrapper(base) {
        override fun getSystemService(name: String): Any? {
            if (name == Context.NOTIFICATION_SERVICE) {
                onNotificationManagerLookup()
            }
            return super.getSystemService(name)
        }
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun invalidateAndRefreshIfAuthorized() = Unit
    }
}
