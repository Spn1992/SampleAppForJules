package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV20SettingsIoMetadataAndErasureTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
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
    fun `SettingsViewModel initial hydration runs Binder IPC off caller thread on ioDispatcher`() =
        runBlocking {
            val workerName = "wave-v20-settings-io-worker"
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, workerName) }
            val ioDispatcher = executor.asCoroutineDispatcher()
            val callerThreadName = Thread.currentThread().name
            val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()
            val gate = CountDownLatch(1)

            try {
                val viewModel =
                    SettingsViewModel(
                        context = context,
                        installSourceDetector =
                            RecordingInstallSourceDetector(
                                recordedThreads = recordedThreads,
                                gate = gate,
                                classification =
                                    InstallSourceClassification(
                                        sdkInt = 34,
                                        sourceKind = PackageSourceKind.STORE,
                                        rawPackageSource = PackageSourceKind.STORE.code,
                                        installingPackageName = "com.android.vending",
                                    ),
                            ),
                        smsRoleController = RecordingSmsRoleController(recordedThreads, smsHeld = true, notificationsGranted = true),
                        backgroundInboxSorter = RecordingBackgroundInboxSorter(recordedThreads),
                        contactsResolver = RecordingContactsResolver(recordedThreads, granted = false),
                        smsSignaturePreferencesStore = SmsSignaturePreferencesStore(database.appMetadataDao()),
                        activeSimProvider = RecordingActiveSimProvider(recordedThreads),
                        batteryOptimizationChecker =
                            object : BatteryOptimizationChecker {
                                override fun checkStatus(): BatteryOptimizationStatus {
                                    recordedThreads += "batteryCheck" to Thread.currentThread().name
                                    return BatteryOptimizationStatus.EXEMPTED
                                }
                            },
                        ioDispatcher = ioDispatcher,
                    )

                // Before ioDispatcher gate opens, zero IPC has run on the caller thread.
                assertEquals(PackageSourceKind.UNSPECIFIED, viewModel.uiState.value.installSource.sourceKind)
                assertFalse(viewModel.uiState.value.isSmsRoleHeld)
                assertEquals(BatteryOptimizationStatus.UNKNOWN, viewModel.uiState.value.batteryOptimizationStatus)

                gate.countDown()
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.isSmsRoleHeld &&
                            state.isNotificationsGranted &&
                            !state.isContactsGranted &&
                            state.installSource.sourceKind == PackageSourceKind.STORE &&
                            state.batteryOptimizationStatus == BatteryOptimizationStatus.EXEMPTED &&
                            state.activeSims.size == 1
                    }
                }

                assertTrue(recordedThreads.isNotEmpty())
                assertAllOpsOnWorkerThread(recordedThreads, workerName, callerThreadName)
            } finally {
                gate.countDown()
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    private fun assertAllOpsOnWorkerThread(
        recordedThreads: List<Pair<String, String>>,
        workerName: String,
        callerThreadName: String,
    ) {
        recordedThreads.forEach { (op, threadName) ->
            assertTrue(
                "Expected $op to execute on ioDispatcher worker ($workerName), was $threadName",
                threadName.startsWith(workerName),
            )
            assertTrue("Expected $op to avoid caller thread $callerThreadName", threadName != callerThreadName)
        }
    }

    @Test
    fun `SettingsViewModel onForegroundResume and onSmsRoleRequestResult dispatch Binder IPC on ioDispatcher`() =
        runBlocking {
            val workerName = "wave-v20-resume-io-worker"
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, workerName) }
            val ioDispatcher = executor.asCoroutineDispatcher()
            val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()
            val roleController = RecordingSmsRoleController(recordedThreads, smsHeld = false, notificationsGranted = false)

            try {
                val viewModel =
                    SettingsViewModel(
                        context = context,
                        installSourceDetector = RecordingInstallSourceDetector(recordedThreads),
                        smsRoleController = roleController,
                        backgroundInboxSorter = RecordingBackgroundInboxSorter(recordedThreads),
                        contactsResolver = RecordingContactsResolver(recordedThreads, granted = true),
                        batteryOptimizationChecker =
                            object : BatteryOptimizationChecker {
                                override fun checkStatus(): BatteryOptimizationStatus {
                                    recordedThreads += "batteryCheck" to Thread.currentThread().name
                                    return BatteryOptimizationStatus.RESTRICTED
                                }
                            },
                        ioDispatcher = ioDispatcher,
                    )
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.batteryOptimizationStatus == BatteryOptimizationStatus.RESTRICTED }
                }
                recordedThreads.clear()

                roleController.smsHeld = true
                roleController.notificationsGranted = true
                viewModel.onForegroundResume()
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.isSmsRoleHeld && it.isNotificationsGranted }
                }

                assertTrue(recordedThreads.any { it.first == "isSmsRoleHeld" })
                assertTrue(recordedThreads.any { it.first == "batteryCheck" })
                recordedThreads.forEach { (op, threadName) ->
                    assertTrue(
                        "Expected $op on ioDispatcher worker ($workerName), was $threadName",
                        threadName.startsWith(workerName),
                    )
                }

                recordedThreads.clear()
                viewModel.onSmsRoleRequestResult()
                val awaitDone = CountDownLatch(1)
                executor.execute { awaitDone.countDown() }
                assertTrue(awaitDone.await(5, TimeUnit.SECONDS))
                assertTrue(recordedThreads.any { it.first == "syncAuthorizationState" })
                recordedThreads.forEach { (op, threadName) ->
                    assertTrue(
                        "Expected $op on ioDispatcher worker ($workerName), was $threadName",
                        threadName.startsWith(workerName),
                    )
                }
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `preference stores use batched observeByKeys and getByKeys instead of per-key fan-out`() =
        runBlocking {
            val spyDao = SpyAppMetadataDao(database.appMetadataDao())

            val experienceStore = SettingsExperiencePreferencesStore(spyDao)
            experienceStore.observePreferences().first()
            experienceStore.observeHideNotificationPreviews().first()
            assertEquals(0, spyDao.observeByKeyCalls.get())
            assertEquals(2, spyDao.observeByKeysCalls.get())

            spyDao.resetCounts()
            val inboxStore = InboxPreferencesStore(spyDao)
            inboxStore.observePreferences().first()
            inboxStore.getPreferences()
            assertEquals(0, spyDao.observeByKeyCalls.get())
            assertEquals(1, spyDao.observeByKeysCalls.get())
            assertEquals(0, spyDao.getByKeyCalls.get())
            assertEquals(1, spyDao.getByKeysCalls.get())

            spyDao.resetCounts()
            val mmsStore = MmsAutoDownloadPreferencesStore(spyDao)
            mmsStore.observePreferences().first()
            mmsStore.getPreferences()
            assertEquals(0, spyDao.observeByKeyCalls.get())
            assertEquals(1, spyDao.observeByKeysCalls.get())
            assertEquals(0, spyDao.getByKeyCalls.get())
            assertEquals(1, spyDao.getByKeysCalls.get())

            spyDao.resetCounts()
            val signatureStore = SmsSignaturePreferencesStore(spyDao)
            signatureStore.loadSettings(subscriptionIds = listOf(1, 2))
            assertEquals(0, spyDao.getByKeyCalls.get())
            assertEquals(1, spyDao.getByKeysCalls.get())
        }

    @Test
    fun `settings preference flows suppress duplicate emissions via distinctUntilChanged`() =
        runTest(testDispatcher) {
            val dao = database.appMetadataDao()
            val experienceStore = SettingsExperiencePreferencesStore(dao)
            val inboxStore = InboxPreferencesStore(dao)
            val mmsStore = MmsAutoDownloadPreferencesStore(dao)
            val quickRepliesStore = CustomQuickRepliesStore(dao)

            val expEmissions = mutableListOf<SettingsExperiencePreferences>()
            val inboxEmissions = mutableListOf<InboxPreferences>()
            val mmsEmissions = mutableListOf<MmsAutoDownloadPreferences>()
            val replyEmissions = mutableListOf<List<String>>()

            val jobs =
                listOf(
                    launch { experienceStore.observePreferences().collect { expEmissions += it } },
                    launch { inboxStore.observePreferences().collect { inboxEmissions += it } },
                    launch { mmsStore.observePreferences().collect { mmsEmissions += it } },
                    launch { quickRepliesStore.observeTemplates().collect { replyEmissions += it } },
                )
            advanceUntilIdle()

            // Unrelated app_metadata table writes must not cause redundant emissions.
            dao.upsertValue("unrelated_metadata_key_1", "alpha", nowMillis = 1_000L)
            dao.upsertValue("unrelated_metadata_key_2", "beta", nowMillis = 2_000L)
            advanceUntilIdle()

            assertEquals(1, expEmissions.size)
            assertEquals(1, inboxEmissions.size)
            assertEquals(1, mmsEmissions.size)
            assertEquals(1, replyEmissions.size)

            // Rewriting the same effective value must also not emit duplicates.
            experienceStore.setChatFontSize(ChatFontSizeOption.NORMAL, nowMillis = 3_000L)
            inboxStore.setShowIphoneReactionsAsEmoji(
                InboxPreferencesStore.DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI,
                nowMillis = 3_100L,
            )
            mmsStore.setAutoDownloadMms(
                MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS,
                nowMillis = 3_200L,
            )
            advanceUntilIdle()

            assertEquals(1, expEmissions.size)
            assertEquals(1, inboxEmissions.size)
            assertEquals(1, mmsEmissions.size)

            jobs.forEach { it.cancel() }
        }

    @Test
    fun `onEraseAllAppManagedDataConfirmed clears stale in-memory SMS signatures`() =
        runTest(testDispatcher) {
            val signatureStore = SmsSignaturePreferencesStore(database.appMetadataDao())
            signatureStore.setGlobalSignature("Sent from Private SMS", nowMillis = 1_000L)
            signatureStore.setPerSimSignature(subscriptionId = 7, signature = "Work SIM", nowMillis = 1_100L)
            signatureStore.setSignatureEnabled(false, nowMillis = 1_200L)

            val viewModel =
                SettingsViewModel(
                    context = context,
                    installSourceDetector = RecordingInstallSourceDetector(CopyOnWriteArrayList()),
                    smsRoleController = RecordingSmsRoleController(CopyOnWriteArrayList()),
                    backgroundInboxSorter = RecordingBackgroundInboxSorter(CopyOnWriteArrayList()),
                    dataMaintenanceGateway =
                        object : SettingsDataMaintenanceGateway {
                            override suspend fun computeStorageBreakdown(): LocalStorageBreakdown = LocalStorageBreakdown()

                            override suspend fun runIntegrityCheck(): DbMaintenanceResult = DbMaintenanceResult()

                            override suspend fun runVacuum(): DbMaintenanceResult = DbMaintenanceResult()

                            override suspend fun clearCaches(): String = "Cleared"

                            override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String = "Cleared"

                            override suspend fun eraseAllAppManagedData(): String {
                                database.clearAllTables()
                                return "Erased"
                            }
                        },
                    smsSignaturePreferencesStore = signatureStore,
                    activeSimProvider =
                        object : ActiveSimProvider {
                            override fun hasReadPhoneStatePermission(): Boolean = true

                            override fun getActiveSims(): List<ActiveSimSlot> =
                                listOf(
                                    ActiveSimSlot(
                                        subscriptionId = 7,
                                        simSlotIndex = 0,
                                        displayName = "SIM 1",
                                        carrierName = "Carrier",
                                    ),
                                )

                            override fun getDefaultSmsSubscriptionId(): Int = 7
                        },
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            assertEquals("Sent from Private SMS", viewModel.uiState.value.globalSmsSignature)
            assertEquals("Work SIM", viewModel.uiState.value.perSimSignatures[7])
            assertFalse(viewModel.uiState.value.isSmsSignatureEnabled)

            viewModel.onEraseAllAppManagedDataConfirmed()
            advanceUntilIdle()

            assertEquals("", viewModel.uiState.value.globalSmsSignature)
            assertTrue(
                viewModel.uiState.value.perSimSignatures
                    .isEmpty(),
            )
            assertTrue(viewModel.uiState.value.isSmsSignatureEnabled)
        }
}

private class SpyAppMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    val observeByKeyCalls = AtomicInteger(0)
    val observeByKeysCalls = AtomicInteger(0)
    val getByKeyCalls = AtomicInteger(0)
    val getByKeysCalls = AtomicInteger(0)

    fun resetCounts() {
        observeByKeyCalls.set(0)
        observeByKeysCalls.set(0)
        getByKeyCalls.set(0)
        getByKeysCalls.set(0)
    }

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> {
        observeByKeyCalls.incrementAndGet()
        return delegate.observeByKey(key)
    }

    override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> {
        observeByKeysCalls.incrementAndGet()
        return delegate.observeByKeys(keys)
    }

    override suspend fun getByKey(key: String): AppMetadataEntity? {
        getByKeyCalls.incrementAndGet()
        return delegate.getByKey(key)
    }

    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        getByKeysCalls.incrementAndGet()
        return delegate.getByKeys(keys)
    }
}

private class RecordingInstallSourceDetector(
    private val recordedThreads: CopyOnWriteArrayList<Pair<String, String>>,
    private val gate: CountDownLatch? = null,
    private val classification: InstallSourceClassification =
        InstallSourceClassification(
            sdkInt = 34,
            sourceKind = PackageSourceKind.UNKNOWN,
            rawPackageSource = PackageSourceKind.UNKNOWN.code,
        ),
) : InstallSourceDetector {
    override fun classifyInstallSource(): InstallSourceClassification {
        gate?.await(5, TimeUnit.SECONDS)
        recordedThreads += "classifyInstallSource" to Thread.currentThread().name
        return classification
    }

    override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
}

private class RecordingSmsRoleController(
    private val recordedThreads: CopyOnWriteArrayList<Pair<String, String>>,
    @Volatile var smsHeld: Boolean = false,
    @Volatile var notificationsGranted: Boolean = false,
) : SmsRoleController {
    override val sdkInt: Int = 34
    override val packageName: String = "com.mysmsapp.privatesms.test"

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean {
        recordedThreads += "isSmsRoleHeld" to Thread.currentThread().name
        return smsHeld
    }

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()

    override fun isNotificationsPermissionGranted(): Boolean {
        recordedThreads += "isNotificationsPermissionGranted" to Thread.currentThread().name
        return notificationsGranted
    }
}

private class RecordingBackgroundInboxSorter(
    private val recordedThreads: CopyOnWriteArrayList<Pair<String, String>>,
) : BackgroundInboxSorter {
    private val state = MutableStateFlow<InboxSortingState>(InboxSortingState.BlockedUntilOnboardingComplete)
    override val sortingState: StateFlow<InboxSortingState> = state

    override fun startInitialSortIfAuthorized() = Unit

    override fun syncAuthorizationState() {
        recordedThreads += "syncAuthorizationState" to Thread.currentThread().name
    }
}

private class RecordingContactsResolver(
    private val recordedThreads: CopyOnWriteArrayList<Pair<String, String>>,
    private val granted: Boolean,
) : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean {
        recordedThreads += "hasReadContactsPermission" to Thread.currentThread().name
        return granted
    }

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

private class RecordingActiveSimProvider(
    private val recordedThreads: CopyOnWriteArrayList<Pair<String, String>>,
) : ActiveSimProvider {
    override fun hasReadPhoneStatePermission(): Boolean = true

    override fun getActiveSims(): List<ActiveSimSlot> {
        recordedThreads += "getActiveSims" to Thread.currentThread().name
        return listOf(ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "SIM 1", carrierName = "Carrier"))
    }

    override fun getDefaultSmsSubscriptionId(): Int = 1
}
