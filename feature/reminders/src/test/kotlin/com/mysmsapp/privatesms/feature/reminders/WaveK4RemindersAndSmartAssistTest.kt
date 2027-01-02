package com.mysmsapp.privatesms.feature.reminders

import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmartReminderWithAccountProjection
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h840dp-xxhdpi")
class WaveK4RemindersAndSmartAssistTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var testDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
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
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun remindersRoute_lifecycleResumeEffectRefreshesStaleContacts() {
        val now = System.currentTimeMillis()
        runBlocking {
            database.scheduledMessageLedgerDao().upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = "sms-resume-1",
                    conversationId = 1L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "+919820144120",
                    bodyText = "Checking in",
                    scheduledForEpochMillis = now - 60_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.NEEDS_ATTENTION.name,
                    attemptCount = 1,
                    createdAtEpochMillis = now - 120_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
            )
        }

        val currentContactName = AtomicReference("Old Name")
        val mutableContactsResolver =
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

        val viewModel = buildViewModel(contactsResolver = mutableContactsResolver)
        val lifecycleOwner = FakeLifecycleOwner()
        lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    MySmsTheme {
                        RemindersRoute(viewModel = viewModel)
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Old Name", substring = true).assertIsDisplayed()

            currentContactName.set("Updated Contact")
            composeRule.runOnIdle {
                lifecycleOwner.registry.currentState = Lifecycle.State.STARTED
                lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Updated Contact", substring = true).assertIsDisplayed()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun remindersViewModel_resubscribesFailedRemindersStreamOnRetry() {
        val now = System.currentTimeMillis()
        val attempts = AtomicInteger(0)
        val recoveredBundle =
            ReminderWithSchedules(
                reminder =
                    ReminderEntity(
                        reminderId = "rem-recovered-1",
                        reminderType = ReminderType.BILL.name,
                        title = "Recovered Electricity Bill",
                        providerName = "BESCOM",
                        eventEpochMillis = now + 3_600_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                schedules =
                    listOf(
                        ReminderScheduleEntity(
                            scheduleId = "sched-recovered-1",
                            reminderId = "rem-recovered-1",
                            triggerEpochMillis = now + 3_600_000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
            )
        val flakyReminderDao =
            object : ReminderScheduleDao by database.reminderScheduleDao() {
                override fun observeNonDismissedRemindersWithSchedules(): Flow<List<ReminderWithSchedules>> =
                    flow {
                        if (attempts.incrementAndGet() == 1) {
                            error("Simulated Room failure")
                        }
                        emit(listOf(recoveredBundle))
                    }
            }

        val viewModel = buildViewModel(reminderDao = flakyReminderDao)
        try {
            runBlocking {
                val failedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.isLoading && it.hasLoadError }
                    }
                assertTrue(failedState.hasLoadError)
                assertTrue(failedState.canRetryError)
                assertEquals(R.string.reminders_error_load, failedState.errorMessageRes)
                assertTrue(failedState.activeReminders.isEmpty())

                viewModel.onRetryLastError()

                val recoveredState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.hasLoadError && it.activeReminders.isNotEmpty() }
                    }
                assertEquals(2, attempts.get())
                assertFalse(recoveredState.hasLoadError)
                assertNull(recoveredState.errorMessage)
                assertEquals(1, recoveredState.activeReminders.size)
                assertEquals("Recovered Electricity Bill", recoveredState.activeReminders.first().title)
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun remindersViewModel_resubscribesFailedAutoPayStreamOnRetry() {
        val now = System.currentTimeMillis()
        val attempts = AtomicInteger(0)
        val recoveredNotice =
            SmartReminderEntity(
                reminderId = "autopay-recovered-1",
                sourceSmsId = "sms:900",
                linkedTransactionId = "txn-900",
                title = "Netflix AutoPay",
                provider = "HDFC Bank",
                amountPaise = 64_900L,
                dueAtEpochMillis = now + 86_400_000L,
                umnOrMandateRef = "UMN123456",
                accountLast4 = "4821",
                state = ReminderLifecycleState.ACTIVE,
                createdAt = now,
                updatedAt = now,
            )
        val flakyPassbookDao =
            object : PassbookDao by database.passbookDao() {
                override fun observeRemindersWithAccount(): Flow<List<SmartReminderWithAccountProjection>> =
                    flow {
                        if (attempts.incrementAndGet() == 1) {
                            error("Simulated Passbook failure")
                        }
                        emit(
                            listOf(
                                SmartReminderWithAccountProjection(
                                    reminder = recoveredNotice,
                                    accountId = "acct-4821",
                                ),
                            ),
                        )
                    }
            }

        val financeAuth = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val viewModel = buildViewModel(passbookDao = flakyPassbookDao, financeAuthSessionManager = financeAuth)
        try {
            runBlocking {
                val failedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.isLoading && it.hasLoadError }
                    }
                assertTrue(failedState.hasLoadError)
                assertTrue("AutoPay load errors must expose a Retry action", failedState.canRetryError)
                assertEquals(R.string.reminders_error_load_autopay, failedState.errorMessageRes)
                assertTrue(failedState.autoPayNotices.isEmpty())

                viewModel.onRetryLastError()

                val recoveredState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.hasLoadError && it.autoPayNotices.isNotEmpty() }
                    }
                assertEquals(2, attempts.get())
                assertFalse(recoveredState.hasLoadError)
                assertNull(recoveredState.errorMessage)
                assertEquals(1, recoveredState.autoPayNotices.size)
                assertEquals("Netflix AutoPay", recoveredState.autoPayNotices.first().title)
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun remindersViewModel_resubscribesFailedAttentionSmsStreamOnRetry() {
        val now = System.currentTimeMillis()
        val attempts = AtomicInteger(0)
        val recoveredMessage =
            ScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = "sms-recovered-1",
                        conversationId = 1L,
                        recipientAddress = "+919820144120",
                        recipientDisplayName = "Aarav",
                        bodyText = "Recovered scheduled SMS",
                        scheduledForEpochMillis = now - 30_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.NEEDS_ATTENTION.name,
                        attemptCount = 1,
                        createdAtEpochMillis = now - 60_000L,
                        updatedAtEpochMillis = now - 30_000L,
                    ),
                parts = emptyList(),
            )
        val flakyLedgerDao =
            object : ScheduledMessageLedgerDao by database.scheduledMessageLedgerDao() {
                override fun observeWithPartsByStates(states: List<String>): Flow<List<ScheduledMessageWithParts>> =
                    flow {
                        if (attempts.incrementAndGet() == 1) {
                            error("Simulated ledger failure")
                        }
                        emit(listOf(recoveredMessage))
                    }
            }

        val viewModel = buildViewModel(ledgerDao = flakyLedgerDao)
        try {
            runBlocking {
                val failedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.isLoading && it.hasLoadError }
                    }
                assertTrue(failedState.hasLoadError)
                assertTrue(failedState.canRetryError)
                assertEquals(R.string.reminders_error_load_sms_alerts, failedState.errorMessageRes)
                assertTrue(failedState.needsAttentionMessages.isEmpty())

                viewModel.onRetryLastError()

                val recoveredState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.hasLoadError && it.needsAttentionMessages.isNotEmpty() }
                    }
                assertEquals(2, attempts.get())
                assertFalse(recoveredState.hasLoadError)
                assertNull(recoveredState.errorMessage)
                assertEquals(1, recoveredState.needsAttentionMessages.size)
                assertEquals("sms-recovered-1", recoveredState.needsAttentionMessages.first().scheduleUuid)
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun remindersScreen_showsErrorRecoveryStateInsteadOfEmptyStateWhenLoadFails() {
        var retryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            hasLoadError = true,
                            errorMessageRes = R.string.reminders_error_load,
                            canRetryError = true,
                        ),
                    onRetryErrorClick = { retryClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        saveAllRootViewsScreenshot(File("/tmp/wave_k4_reminders_error_state.png"))

        composeRule.onNodeWithTag(RemindersTestTags.ERROR_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryClicks)
    }

    @Test
    fun reminderDetailCard_rendersBillPayActionAndOneTapTravelPnrCopy() {
        val clickedActions = mutableListOf<SmartAssistAction>()
        val trainId = "train-k4-1"
        val billId = "bill-k4-1"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            activeReminders = listOf(createSampleTrainCard(trainId), createSampleBillCard(billId)),
                        ),
                    onSmartAssistActionClick = { clickedActions.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        saveAllRootViewsScreenshot(File("/tmp/wave_k4_reminders_bill_pay_and_pnr_copy.png"))

        // Travel card exposes accessible Copy PNR button; bill card does not
        composeRule.onNodeWithTag(RemindersTestTags.copyPnrButton(billId)).assertDoesNotExist()
        composeRule
            .onNodeWithTag(RemindersTestTags.copyPnrButton(trainId))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Copy PNR 8421904412 to clipboard")
            .performClick()
        composeRule.waitForIdle()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "8421904412",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        composeRule.onNodeWithText("Copied PNR 8421904412").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(4_500L)
        composeRule.waitForIdle()

        // Bill card exposes one-tap Pay Bill button
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("reminder_card_$billId"))
        composeRule
            .onNodeWithTag("smart_assist_pay_bill_$billId")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("pay_bill"), clickedActions.map { it.id })
        assertEquals(SmartAssistActionHelper.URL_UPI_PAY, clickedActions.first().url)
    }

    private fun createSampleTrainCard(reminderId: String): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = reminderId,
            reminderType = ReminderType.TRAVEL,
            title = "Shatabdi Express 12009 · Mumbai Central",
            subtitle = "IRCTC · PNR 8421904412 · Coach C4 Seat 21",
            scheduleSummary = "Today, 5:45 AM · Exact time",
            providerName = "IRCTC",
            referenceCode = "PNR 8421904412 · Coach C4 Seat 21",
            eventEpochMillis = 1_765_844_100_000L,
            smartAssistActions =
                SmartAssistActionHelper.deriveActions(
                    reminderType = ReminderType.TRAVEL,
                    title = "Shatabdi Express 12009 · Mumbai Central",
                    providerName = "IRCTC",
                    referenceCode = "PNR 8421904412",
                ),
        )

    private fun createSampleBillCard(reminderId: String): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = reminderId,
            reminderType = ReminderType.BILL,
            title = "BESCOM Electricity Bill",
            subtitle = "BESCOM · CA 123456789",
            scheduleSummary = "Tomorrow, 9:00 AM · Exact time",
            providerName = "BESCOM",
            amountPaise = 184_000L,
            referenceCode = "CA 123456789",
            eventEpochMillis = 1_765_942_200_000L,
            smartAssistActions =
                SmartAssistActionHelper.deriveActions(
                    reminderType = ReminderType.BILL,
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    referenceCode = "CA 123456789",
                ),
        )

    private fun buildViewModel(
        reminderDao: ReminderScheduleDao = database.reminderScheduleDao(),
        ledgerDao: ScheduledMessageLedgerDao = database.scheduledMessageLedgerDao(),
        passbookDao: PassbookDao = database.passbookDao(),
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        financeAuthSessionManager: FinanceAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
    ): RemindersViewModel {
        val exactAlarmCapability = createExactAlarmCapability()
        val (coordinator, radioDispatcher) =
            createScheduleStack(
                reminderDao = reminderDao,
                ledgerDao = ledgerDao,
                exactAlarmCapability = exactAlarmCapability,
            )
        val dispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = testDispatcher
                override val default: CoroutineDispatcher = testDispatcher
                override val main: CoroutineDispatcher = testDispatcher
            }
        return RemindersViewModel(
            reminderDao = reminderDao,
            ledgerDao = ledgerDao,
            passbookDao = passbookDao,
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuthSessionManager,
            contactsResolver = contactsResolver,
            dispatcherProvider = dispatcherProvider,
        )
    }

    private fun createExactAlarmCapability(): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
        }

    private fun createScheduleStack(
        reminderDao: ReminderScheduleDao,
        ledgerDao: ScheduledMessageLedgerDao,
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
                ledgerDaoProvider = Provider { ledgerDao },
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
                reminderDaoProvider = Provider { reminderDao },
                ledgerDaoProvider = Provider { ledgerDao },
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

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val wmClass = Class.forName("android.view.WindowManagerGlobal")
        val wmInstance = wmClass.getMethod("getInstance").invoke(null)
        val viewsField = wmClass.getDeclaredField("mViews").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val views = (viewsField.get(wmInstance) as List<View>).filter { it.width > 0 && it.height > 0 }
        val rootView = views.first()
        val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view ->
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            canvas.save()
            canvas.translate(location[0].toFloat(), location[1].toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        bitmap.recycle()
    }
}
