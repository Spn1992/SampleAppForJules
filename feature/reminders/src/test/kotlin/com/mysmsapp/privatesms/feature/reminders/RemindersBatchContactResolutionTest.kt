package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RemindersBatchContactResolutionTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "rem-batch-main") }
    private val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "rem-batch-io") }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val dispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = ioDispatcher
            override val default: CoroutineDispatcher = ioDispatcher
            override val main: CoroutineDispatcher = mainDispatcher
        }

    private val viewModelStore = ViewModelStore()
    private val activeViewModelJobs = CopyOnWriteArrayList<Job>()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "reminders_batch_contacts.db").apply { delete() }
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
        runBlocking {
            withTimeoutOrNull(5_000L) {
                activeViewModelJobs.forEach { it.join() }
            }
        }
        activeViewModelJobs.clear()
        database.close()
        mainExecutor.shutdown()
        ioExecutor.shutdown()
        mainExecutor.awaitTermination(5, TimeUnit.SECONDS)
        ioExecutor.awaitTermination(5, TimeUnit.SECONDS)
        kotlinx.coroutines.Dispatchers.resetMain()
        dbFile.delete()
    }

    @Test
    fun `reminders resolves attention messages in one batch and excludes vaulted and non-attention rows`() {
        val now = System.currentTimeMillis()
        val vaultedAddress = "+15559990088"
        val nonAttentionAddress = "+15558880077"
        val names =
            mapOf(
                "+15550000010" to "Alice",
                "+15550000011" to "Bob",
                vaultedAddress to "Vault Secret",
                nonAttentionAddress to "Scheduled Only",
            )
        runBlocking {
            val dao = database.scheduledMessageLedgerDao()
            dao.upsertMessage(createMessage("att-1", "+15550000010", ScheduledMessageState.NEEDS_ATTENTION, now))
            dao.upsertMessage(createMessage("att-2", "+15550000011", ScheduledMessageState.FAILED, now))
            dao.upsertMessage(
                createMessage("vault-1", vaultedAddress, ScheduledMessageState.FAILED, now, conversationId = 88L),
            )
            dao.upsertMessage(createMessage("sched-1", nonAttentionAddress, ScheduledMessageState.SCHEDULED, now))
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 88L,
                    normalizedAddressKey = vaultedAddress,
                    lockedAtMillis = now,
                ),
            )
        }

        val resolver = BatchSpyContactsResolver(names)
        val viewModel = createViewModel(resolver)
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latest = MutableStateFlow(viewModel.uiState.value)
        val job = scope.launch { viewModel.uiState.collect { latest.value = it } }

        try {
            waitForCondition { !latest.value.isLoading && latest.value.needsAttentionMessages.size == 2 }
            val byUuid = latest.value.needsAttentionMessages.associateBy { it.scheduleUuid }
            assertEquals("Alice", byUuid.getValue("att-1").recipientTitle)
            assertEquals("Bob", byUuid.getValue("att-2").recipientTitle)
            assertEquals(1, resolver.batchCalls.get())
            assertEquals(0, resolver.singleCalls.get())
            assertTrue(
                "Expected O(1) permission checks (<= 10), got ${resolver.permissionChecks.get()}",
                resolver.permissionChecks.get() <= 10,
            )
            val queried = resolver.queriedBatches.flatten()
            assertFalse("Vaulted recipient must not be queried", queried.contains(vaultedAddress))
            assertFalse("Non-attention recipient must not be queried", queried.contains(nonAttentionAddress))
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `reminders resolves 100 failed attention recipients in a single batch call`() {
        val now = System.currentTimeMillis()
        val addresses = (1..100).map { i -> "+1555300${i.toString().padStart(4, '0')}" }
        val names = addresses.withIndex().associate { (i, addr) -> addr to "Failed Contact $i" }
        runBlocking {
            val dao = database.scheduledMessageLedgerDao()
            addresses.forEachIndexed { idx, addr ->
                dao.upsertMessage(createMessage("fail-$idx", addr, ScheduledMessageState.FAILED, now + idx))
            }
        }

        val resolver = BatchSpyContactsResolver(names)
        val viewModel = createViewModel(resolver)
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latest = MutableStateFlow(viewModel.uiState.value)
        val job = scope.launch { viewModel.uiState.collect { latest.value = it } }

        try {
            waitForCondition { !latest.value.isLoading && latest.value.needsAttentionMessages.size == 100 }
            assertEquals(1, resolver.batchCalls.get())
            assertEquals(0, resolver.singleCalls.get())
            assertTrue(
                "Expected O(1) permission checks for 100 recipients (<= 10 vs 200+ baseline), got ${resolver.permissionChecks.get()}",
                resolver.permissionChecks.get() <= 10,
            )
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    private fun waitForCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun createViewModel(contactsResolver: ContactsResolver): RemindersViewModel {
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
                    RemindersViewModel(
                        reminderDao = database.reminderScheduleDao(),
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        passbookDao = database.passbookDao(),
                        coordinator = coordinator,
                        radioDispatcher = radioDispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        financeAuthSessionManager = FinanceAuthSessionManager(),
                        contactsResolver = contactsResolver,
                        dispatcherProvider = dispatcherProvider,
                        vaultTrashDao = database.vaultTrashDao(),
                    ) as T
            }
        return ViewModelProvider(viewModelStore, factory)[RemindersViewModel::class.java].also { viewModel ->
            viewModel.viewModelScope.coroutineContext[Job]?.let { activeViewModelJobs.add(it) }
        }
    }

    private class BatchSpyContactsResolver(
        private val names: Map<String, String>,
    ) : ContactsResolver {
        val permissionChecks = AtomicInteger(0)
        val singleCalls = AtomicInteger(0)
        val batchCalls = AtomicInteger(0)
        val queriedBatches = CopyOnWriteArrayList<List<String>>()

        override fun hasReadContactsPermission(): Boolean {
            permissionChecks.incrementAndGet()
            return true
        }

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            singleCalls.incrementAndGet()
            return names[address]?.let { ContactSummary(displayName = it, phoneNumber = address) }
        }

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
            batchCalls.incrementAndGet()
            queriedBatches.add(addresses.toList())
            return addresses.associateWith { addr ->
                names[addr]?.let { ContactSummary(displayName = it, phoneNumber = addr) }
            }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    companion object {
        private fun createMessage(
            uuid: String,
            address: String,
            state: ScheduledMessageState,
            now: Long,
            conversationId: Long = 1L,
        ): ScheduledMessageEntity =
            ScheduledMessageEntity(
                scheduleUuid = uuid,
                conversationId = conversationId,
                recipientAddress = address,
                recipientDisplayName = "Stored $uuid",
                bodyText = "Attention body",
                scheduledForEpochMillis = now + 3_600_000L,
                exactAlarmGranted = true,
                state = state.name,
                attemptCount = 1,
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
    }
}
