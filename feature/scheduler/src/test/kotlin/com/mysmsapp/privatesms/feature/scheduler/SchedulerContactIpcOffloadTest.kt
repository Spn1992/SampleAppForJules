package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SchedulerContactIpcOffloadTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD_NAME) }
    private val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, IO_THREAD_NAME) }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = ioDispatcher
            override val default: CoroutineDispatcher = ioDispatcher
            override val main: CoroutineDispatcher = mainDispatcher
        }

    private val viewModelStore = ViewModelStore()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "scheduler_contact_ipc_offload.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        mainExecutor.shutdown()
        ioExecutor.shutdown()
        if (!mainExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
            mainExecutor.shutdownNow()
            mainExecutor.awaitTermination(2, TimeUnit.SECONDS)
        }
        if (!ioExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
            ioExecutor.shutdownNow()
            ioExecutor.awaitTermination(2, TimeUnit.SECONDS)
        }
        Dispatchers.resetMain()
        database.close()
        dbFile.delete()
    }

    @Test
    fun `sentItems format single and multi-part counts with plurals resource`() {
        val now = System.currentTimeMillis()
        runBlocking {
            val dao = database.scheduledMessageLedgerDao()
            dao.upsertMessage(createMessage("sent-single", "+919820144120", "Single Part", ScheduledMessageState.SENT, now))
            dao.upsertMessage(createMessage("sent-multi", "+919900112233", "Multi Part", ScheduledMessageState.SENT, now))
            dao.upsertParts(
                (0 until 3).map { index ->
                    ScheduledMessagePartEntity(
                        scheduleUuid = "sent-multi",
                        partIndex = index,
                        totalParts = 3,
                        charStartOffset = index * 10,
                        charEndOffset = (index + 1) * 10,
                        state = ScheduledMessagePartState.SENT.name,
                        requestCode = 400 + index,
                        attemptCount = 1,
                        completedAtEpochMillis = now,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                },
            )
        }

        val viewModel = createViewModel(RecordingContactsResolver(emptyMap()))
        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.sentItems.size == 2 }
            val sentByUuid = latestState.value.sentItems.associateBy { it.scheduleUuid }
            assertTrue(
                "Expected singular plural resource for 1-part sent SMS, got ${sentByUuid["sent-single"]?.timingSubtitle}",
                sentByUuid.getValue("sent-single").timingSubtitle.endsWith("· Sent (1 SMS part)"),
            )
            assertTrue(
                "Expected plural resource for 3-part sent SMS, got ${sentByUuid["sent-multi"]?.timingSubtitle}",
                sentByUuid.getValue("sent-multi").timingSubtitle.endsWith("· Sent (3 SMS parts)"),
            )
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `uiState resolves contacts off main thread and deduplicates across rows and emissions`() {
        val now = System.currentTimeMillis()
        val repeatedAddress = "+919820144120"
        val unknownAddress = "+919900112233"
        val contactsMap = ConcurrentHashMap<String, String>().apply { put(repeatedAddress, "Priya Sharma") }
        val resolver = RecordingContactsResolver(contactsMap)

        runBlocking {
            val dao = database.scheduledMessageLedgerDao()
            dao.upsertMessage(createMessage("uuid-1", repeatedAddress, "Stored 1", ScheduledMessageState.SCHEDULED, now))
            dao.upsertMessage(createMessage("uuid-2", repeatedAddress, "Stored 2", ScheduledMessageState.NEEDS_ATTENTION, now))
            dao.upsertMessage(createMessage("uuid-3", repeatedAddress, "Stored 3", ScheduledMessageState.SENT, now))
            dao.upsertMessage(createMessage("uuid-4", unknownAddress, "Fallback Name", ScheduledMessageState.SENT, now))
        }

        val viewModel = createViewModel(resolver)
        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition {
                val state = latestState.value
                !state.isLoading &&
                    state.scheduledItems.size == 1 &&
                    state.needsAttentionItems.size == 1 &&
                    state.sentItems.size == 2
            }

            val initialState = latestState.value
            assertEquals("Priya Sharma", initialState.scheduledItems.single().recipientTitle)
            assertEquals("Priya Sharma", initialState.needsAttentionItems.single().recipientTitle)
            assertEquals(
                listOf("Priya Sharma", "Fallback Name"),
                initialState.sentItems.map { it.recipientTitle }.sortedByDescending { it },
            )
            assertTrue("Expected contact lookups to occur", resolver.observedThreads.isNotEmpty())
            assertTrue(
                "Contact IPC must run on $IO_THREAD_NAME and never $MAIN_THREAD_NAME; saw ${resolver.observedThreads}",
                resolver.observedThreads.all { it.startsWith(IO_THREAD_NAME) && !it.startsWith(MAIN_THREAD_NAME) },
            )
            assertEquals(1, resolver.lookupCount(repeatedAddress))
            assertEquals(1, resolver.lookupCount(unknownAddress))

            // Trigger subsequent emissions without changing recipient phone numbers.
            viewModel.onEditScheduledMessage(scheduleUuid = "uuid-1", scheduledForEpochMillis = now - 60_000L, nowEpochMillis = now)
            waitForCondition { latestState.value.statusMessage == "Choose a future date and time." }
            viewModel.onDismissStatusMessage()
            waitForCondition { latestState.value.statusMessage == null }

            assertEquals("Repeated emission must reuse cached contact", 1, resolver.lookupCount(repeatedAddress))
            assertEquals("Repeated emission must reuse negative cache", 1, resolver.lookupCount(unknownAddress))
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `onForegroundResume clears contact cache so updated contact names refresh`() {
        val now = System.currentTimeMillis()
        val address = "+919820144120"
        val contactsMap = ConcurrentHashMap<String, String>().apply { put(address, "Initial Name") }
        val resolver = RecordingContactsResolver(contactsMap)

        runBlocking {
            database
                .scheduledMessageLedgerDao()
                .upsertMessage(createMessage("uuid-refresh", address, "Stored", ScheduledMessageState.SCHEDULED, now))
        }

        val viewModel = createViewModel(resolver)
        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.scheduledItems.size == 1 }
            assertEquals(
                "Initial Name",
                latestState.value.scheduledItems
                    .single()
                    .recipientTitle,
            )
            assertEquals(1, resolver.lookupCount(address))

            contactsMap[address] = "Renamed Contact"
            viewModel.onForegroundResume()
            viewModel.onEditScheduledMessage(scheduleUuid = "uuid-refresh", scheduledForEpochMillis = now - 1_000L, nowEpochMillis = now)
            waitForCondition {
                latestState.value.scheduledItems
                    .singleOrNull()
                    ?.recipientTitle == "Renamed Contact"
            }
            assertEquals(2, resolver.lookupCount(address))
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `revoking READ_CONTACTS clears cached contact names and falls back without leaking`() {
        val now = System.currentTimeMillis()
        val address = "+919820144120"
        val contactsMap = ConcurrentHashMap<String, String>().apply { put(address, "Priya Sharma") }
        val resolver = RecordingContactsResolver(contactsMap, initialPermissionGranted = true)

        runBlocking {
            database
                .scheduledMessageLedgerDao()
                .upsertMessage(createMessage("uuid-revoke", address, "", ScheduledMessageState.SCHEDULED, now))
        }

        val viewModel = createViewModel(resolver)
        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition {
                !latestState.value.isLoading &&
                    latestState.value.scheduledItems
                        .singleOrNull()
                        ?.recipientTitle == "Priya Sharma"
            }
            assertEquals(1, resolver.lookupCount(address))

            resolver.permissionGranted.set(false)
            viewModel.onEditScheduledMessage(scheduleUuid = "uuid-revoke", scheduledForEpochMillis = now - 1_000L, nowEpochMillis = now)
            waitForCondition {
                latestState.value.statusMessage != null &&
                    latestState.value.scheduledItems
                        .singleOrNull()
                        ?.recipientTitle == address
            }
            assertEquals("Revoked permission must not invoke lookupByPhoneNumber", 1, resolver.lookupCount(address))

            // Re-granting permission should re-query because revoke cleared the cache.
            contactsMap[address] = "Priya Updated"
            resolver.permissionGranted.set(true)
            viewModel.onDismissStatusMessage()
            waitForCondition {
                latestState.value.statusMessage == null &&
                    latestState.value.scheduledItems
                        .singleOrNull()
                        ?.recipientTitle == "Priya Updated"
            }
            assertEquals("Re-granting after revoke must re-query cleared cache", 2, resolver.lookupCount(address))
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `denied READ_CONTACTS does not negative cache and resolves once permission is granted`() {
        val now = System.currentTimeMillis()
        val address = "+919820144120"
        val contactsMap = ConcurrentHashMap<String, String>().apply { put(address, "Priya Sharma") }
        val resolver = RecordingContactsResolver(contactsMap, initialPermissionGranted = false)

        runBlocking {
            database
                .scheduledMessageLedgerDao()
                .upsertMessage(createMessage("uuid-denied", address, "Stored Fallback", ScheduledMessageState.SCHEDULED, now))
        }

        val viewModel = createViewModel(resolver)
        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition {
                !latestState.value.isLoading &&
                    latestState.value.scheduledItems.size == 1
            }
            assertEquals(
                "Stored Fallback",
                latestState.value.scheduledItems
                    .single()
                    .recipientTitle,
            )
            assertEquals("Denied permission must skip lookupByPhoneNumber", 0, resolver.lookupCount(address))

            resolver.permissionGranted.set(true)
            viewModel.onEditScheduledMessage(scheduleUuid = "uuid-denied", scheduledForEpochMillis = now - 1_000L, nowEpochMillis = now)
            waitForCondition {
                latestState.value.statusMessage != null &&
                    latestState.value.scheduledItems
                        .singleOrNull()
                        ?.recipientTitle == "Priya Sharma"
            }
            assertEquals("Granting permission must resolve without stale negative cache", 1, resolver.lookupCount(address))
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    private fun createViewModel(contactsResolver: ContactsResolver): SchedulerViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = noOpTransport(),
                providerStore = TelephonySmsProviderStore(context, noOpInboxSorter()),
                smsRoleController = grantedRoleController(context),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = ioDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
            )
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        coordinator = coordinator,
                        radioDispatcher = radioDispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        appContext = ApplicationProvider.getApplicationContext(),
                        contactsResolver = contactsResolver,
                        dispatcherProvider = testDispatcherProvider,
                    ) as T
            }
        return ViewModelProvider(viewModelStore, factory)[SchedulerViewModel::class.java]
    }

    private class RecordingContactsResolver(
        private val namesByNumber: Map<String, String>,
        initialPermissionGranted: Boolean = true,
    ) : ContactsResolver {
        val permissionGranted = AtomicBoolean(initialPermissionGranted)
        val observedThreads = CopyOnWriteArrayList<String>()
        private val countsByNumber = ConcurrentHashMap<String, AtomicInteger>()

        override fun hasReadContactsPermission(): Boolean = permissionGranted.get()

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            observedThreads.add(Thread.currentThread().name)
            countsByNumber.computeIfAbsent(address) { AtomicInteger(0) }.incrementAndGet()
            val name = namesByNumber[address] ?: return null
            return ContactSummary(displayName = name, phoneNumber = address)
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        fun lookupCount(address: String): Int = countsByNumber[address]?.get() ?: 0
    }

    companion object {
        private const val MAIN_THREAD_NAME = "test-sched-contact-main"
        private const val IO_THREAD_NAME = "test-sched-contact-io"

        private fun createMessage(
            uuid: String,
            address: String,
            storedName: String,
            state: ScheduledMessageState,
            now: Long,
        ): ScheduledMessageEntity =
            ScheduledMessageEntity(
                scheduleUuid = uuid,
                conversationId = 1L,
                recipientAddress = address,
                recipientDisplayName = storedName,
                bodyText = "Scheduled test message",
                scheduledForEpochMillis = now + 3_600_000L,
                exactAlarmGranted = true,
                state = state.name,
                attemptCount = 0,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )

        private fun noOpInboxSorter(): BackgroundInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }

        private fun grantedRoleController(context: Application): SmsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }

        private fun noOpTransport(): SmsRadioTransport =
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

        private fun waitForCondition(predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline) {
                if (predicate()) return
                Thread.sleep(20)
            }
            assertTrue("Condition was not met within timeout", predicate())
        }
    }
}
