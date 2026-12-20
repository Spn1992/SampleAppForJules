package com.mysmsapp.privatesms.feature.scheduler

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveK4SchedulerResumeTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var testDispatcher: CoroutineDispatcher

    @get:Rule(order = 0)
    val testEnvironmentRule =
        object : ExternalResource() {
            override fun before() {
                context = ApplicationProvider.getApplicationContext()
                context
                    .createDeviceProtectedStorageContext()
                    .noBackupFilesDir
                    .listFiles()
                    ?.forEach { it.deleteRecursively() }
                testDispatcher = UnconfinedTestDispatcher()
                Dispatchers.setMain(testDispatcher)
                database =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .allowMainThreadQueries()
                        .build()
            }

            override fun after() {
                if (::database.isInitialized) {
                    database.close()
                }
                Dispatchers.resetMain()
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun schedulerRoute_lifecycleResumeEffectRefreshesContactsAndActiveSims() {
        seedScheduledMessage()
        val currentContactName = AtomicReference("Initial Contact")
        val currentSims =
            AtomicReference(
                listOf(ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "Jio", carrierName = "Jio")),
            )

        val viewModel =
            buildViewModel(
                contactsResolver = createMutableContactsResolver(currentContactName),
                activeSimProvider = createMutableSimProvider(currentSims),
            )
        val lifecycleOwner = FakeLifecycleOwner()
        lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    MySmsTheme {
                        SchedulerRoute(viewModel = viewModel, onBackClick = {})
                    }
                }
            }
            waitForContactAndSimCount(
                contactName = "Initial Contact",
                expectedSimCount = 1,
                viewModel = viewModel,
            )
            composeRule.onNodeWithText("Initial Contact", substring = true).assertIsDisplayed()
            assertEquals(1, viewModel.uiState.value.availableSims.size)

            // Update contact name and active SIMs while paused, then resume
            currentContactName.set("Refreshed Contact")
            currentSims.set(
                listOf(
                    ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "Jio", carrierName = "Jio"),
                    ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "Airtel", carrierName = "Airtel"),
                ),
            )
            composeRule.runOnIdle {
                lifecycleOwner.registry.currentState = Lifecycle.State.STARTED
                lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
            }
            waitForContactAndSimCount(
                contactName = "Refreshed Contact",
                expectedSimCount = 2,
                viewModel = viewModel,
            )

            composeRule.onNodeWithText("Refreshed Contact", substring = true).assertIsDisplayed()
            assertEquals(2, viewModel.uiState.value.availableSims.size)
            assertEquals(
                "Airtel",
                viewModel.uiState.value.availableSims[1]
                    .displayName,
            )
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    private fun waitForContactAndSimCount(
        contactName: String,
        expectedSimCount: Int,
        viewModel: SchedulerViewModel,
    ) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !viewModel.uiState.value.isLoading &&
                viewModel.uiState.value.availableSims.size == expectedSimCount &&
                composeRule
                    .onAllNodesWithText(contactName, substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun seedScheduledMessage() {
        val now = System.currentTimeMillis()
        runBlocking {
            database.scheduledMessageLedgerDao().upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = "sched-resume-1",
                    conversationId = 1L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "+919820144120",
                    bodyText = "See you tomorrow",
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
        }
    }

    private fun createMutableContactsResolver(currentContactName: AtomicReference<String>): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                currentContactName.get()?.let { ContactSummary(displayName = it, phoneNumber = address) }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private fun createMutableSimProvider(currentSims: AtomicReference<List<ActiveSimSlot>>): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getDefaultSmsSubscriptionId(): Int = 1

            override fun getActiveSims(): List<ActiveSimSlot> = currentSims.get()
        }

    private fun buildViewModel(
        contactsResolver: ContactsResolver,
        activeSimProvider: ActiveSimProvider,
    ): SchedulerViewModel {
        val exactAlarmCapability = createExactAlarmCapability()
        val (coordinator, radioDispatcher) = createScheduleStack(exactAlarmCapability)
        val dispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = testDispatcher
                override val default: CoroutineDispatcher = testDispatcher
                override val main: CoroutineDispatcher = testDispatcher
            }
        return SchedulerViewModel(
            ledgerDao = database.scheduledMessageLedgerDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            appContext = context,
            contactsResolver = contactsResolver,
            dispatcherProvider = dispatcherProvider,
            activeSimProvider = activeSimProvider,
        )
    }

    private fun createExactAlarmCapability(): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
        }

    private fun createScheduleStack(
        exactAlarmCapability: ExactAlarmCapability,
    ): Pair<DirectBootScheduleCoordinator, ScheduledSmsRadioDispatcher> {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createNoOpTransport(),
                providerStore = TelephonySmsProviderStore(context, createNoOpInboxSorter()),
                smsRoleController = createGrantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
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
                fallbackWorkScheduler = createNoOpFallbackScheduler(),
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = testDispatcher,
            )
        return coordinator to radioDispatcher
    }

    private fun createNoOpTransport(): SmsRadioTransport =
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

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createGrantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun createNoOpFallbackScheduler(): FallbackWorkScheduler =
        object : FallbackWorkScheduler {
            override fun scheduleInexactFallbackWork(
                uniqueKey: String,
                delayMillis: Long,
            ) = Unit

            override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
        }

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle
            get() = registry
    }
}
