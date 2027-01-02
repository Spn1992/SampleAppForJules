package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("LongMethod")
class SchedulerActionsHierarchyAndUndoTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var radioDispatcher: ScheduledSmsRadioDispatcher
    private lateinit var exactAlarmCapability: ExactAlarmCapability
    private lateinit var fakeClockMillis: AtomicLong

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        appContext = ApplicationProvider.getApplicationContext()
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        fakeClockMillis = AtomicLong(System.currentTimeMillis())
        dbFile = File(appContext.cacheDir, "scheduler_undo_hierarchy_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()

        exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
            }

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )

        radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = appContext,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createNoOpTransport(),
                providerStore = TelephonySmsProviderStore(appContext, createNoOpInboxSorter()),
                smsRoleController = createGrantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
                vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = appContext,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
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
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        Dispatchers.resetMain()
    }

    @Test
    fun actionSheetMainContent_groupsPrimaryManagementAndDestructiveSectionsWithoutDismissButton() {
        val now = fakeClockMillis.get()
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "grouped-sheet-1",
                recipientTitle = "Rohan Sharma",
                scheduleSubtitle = "Tomorrow, 8:30 AM",
                bodyText = "Weekly standup reminder",
                scheduledForEpochMillis = now + 3_600_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                isPaused = false,
                isPending = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSendNow = {},
                    onSkipNext = {},
                    onTogglePause = { _, _ -> },
                    onDuplicate = { _, _, _, _, _, _, _, _, _, _, _ -> },
                    onSaveEdit = { _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRIMARY_ACTIONS_SECTION).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.MANAGEMENT_ACTIONS_SECTION).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DESTRUCTIVE_DIVIDER).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DESTRUCTIVE_ACTIONS_SECTION).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DISMISS_BUTTON).assertDoesNotExist()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val screenshotFile = File("/tmp/scheduler_action_sheet_grouped.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Grouped action sheet screenshot must be non-empty", screenshotFile.length() > 1024)
    }

    @Test
    fun editSheet_gatesCustomControlsBehindCustomPreset_collapsesDefaultOptions_andPinsStickyFooter() {
        val now = fakeClockMillis.get()
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2"),
            )
        val defaultTarget =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "edit-disclosure-default",
                recipientTitle = "Aarav",
                scheduleSubtitle = "Today, 11:00 AM",
                bodyText = "Lunch today?",
                scheduledForEpochMillis = now + 3_600_000L,
                subId = null,
                recurrenceRule = null,
            )
        var capturedDraft by mutableStateOf<SchedulerActionSheetDraftState?>(
            SchedulerActionSheetDraftState.fromTarget(
                target = defaultTarget,
                openDirectlyInEditMode = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = defaultTarget,
                    availableSims = sims,
                    openDirectlyInEditMode = true,
                    clockMillis = { now },
                    draftState = capturedDraft,
                    onDraftStateChange = { capturedDraft = it },
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // Custom date/time delta controls hidden until Custom preset is selected
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PICK_DATE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.ADJUST_PLUS_15M).assertDoesNotExist()

        // Options disclosure starts collapsed with concise summary
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.OPTIONS_DISCLOSURE_TOGGLE)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.OPTIONS_DISCLOSURE_SUMMARY, useUnmergedTree = true)
            .assertTextContains("Default SIM", substring = true)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW).assertDoesNotExist()

        // Sticky footer is pinned and displayed without scrolling
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_STICKY_FOOTER).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.TIME_PREVIEW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).assertIsDisplayed()

        // Selecting Custom reveals date/time and delta controls
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_CUSTOM).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PICK_DATE_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.ADJUST_PLUS_15M).performScrollTo().assertIsDisplayed()

        // Expanding options disclosure reveals SIM & repeat rows and persists isOptionsExpanded in draft state
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.OPTIONS_DISCLOSURE_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW).performScrollTo().assertIsDisplayed()
        assertEquals(true, capturedDraft?.isOptionsExpanded)
    }

    @Test
    fun viewModelUndoFlows_supportPauseResumeSkipCancelAndExcludeSendNow() =
        runTest(testDispatcher) {
            val now = fakeClockMillis.get()
            val recurringUuid = "11111111-1111-4111-8111-111111111101"
            val initialDue = now + 3_600_000L
            radioDispatcher.scheduleMessage(
                scheduleUuid = recurringUuid,
                conversationId = 10L,
                recipientAddress = "+15550101010",
                recipientDisplayName = "Dev Team",
                bodyText = "Daily check-in",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = initialDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )

            val viewModel = buildViewModel()
            val emittedEvents = mutableListOf<SchedulerUiEvent>()
            val collectorJob =
                launch(testDispatcher) {
                    viewModel.uiEvents.collect { emittedEvents += it }
                }

            // 1. Pause -> Undo restores active state
            viewModel.onTogglePauseScheduledMessage(recurringUuid, pause = true)
            val pauseEvent = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            assertTrue(pauseEvent.undoAction is SchedulerUndoAction.TogglePause)
            assertEquals(
                ScheduledMessageState.PAUSED.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.state,
            )

            viewModel.onUndoAction(pauseEvent.undoAction!!)
            assertEquals(
                ScheduledMessageState.SCHEDULED.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.state,
            )

            // 2. Skip next -> Undo while previous time is still in the future restores initialDue
            viewModel.onSkipNextOccurrence(recurringUuid)
            val skipEvent = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            assertTrue(skipEvent.undoAction is SchedulerUndoAction.RestoreSkippedOccurrence)
            val skippedDue =
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.scheduledForEpochMillis
            assertTrue("Expected skipped due time > initialDue", (skippedDue ?: 0L) > initialDue)

            viewModel.onUndoAction(skipEvent.undoAction!!)
            assertEquals(
                initialDue,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.scheduledForEpochMillis,
            )

            // 3. Skip next -> clock advances past previous due time -> Undo shows elapsed-time status and keeps new time
            viewModel.onSkipNextOccurrence(recurringUuid)
            val skipEvent2 = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            val afterSecondSkipDue =
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.scheduledForEpochMillis
            fakeClockMillis.set(initialDue + 60_000L)

            viewModel.onUndoAction(skipEvent2.undoAction!!)
            assertEquals(
                afterSecondSkipDue,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.scheduledForEpochMillis,
            )
            val elapsedEvent = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            assertEquals(SchedulerStatusMessage.SkipUndoTimeElapsed, elapsedEvent.message)
            assertNull(elapsedEvent.undoAction)

            // 4. Cancel -> hidden immediately, DB intact during grace window, Undo restores item
            viewModel.onCancelScheduledMessage(recurringUuid)
            val cancelEvent = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            assertTrue(cancelEvent.undoAction is SchedulerUndoAction.Cancel)
            assertFalse(
                "Cancelled item must be hidden from UI immediately",
                viewModel.uiState.value.scheduledItems
                    .any { it.scheduleUuid == recurringUuid },
            )
            assertNotNull(
                "DB row must remain during deferred-commit grace window",
                database.scheduledMessageLedgerDao().getWithParts(recurringUuid),
            )

            viewModel.onUndoAction(cancelEvent.undoAction!!)
            assertNotNull(database.scheduledMessageLedgerDao().getWithParts(recurringUuid))

            // 5. Cancel -> snackbar dismiss commits permanent deletion
            viewModel.onCancelScheduledMessage(recurringUuid)
            val cancelEvent2 = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            viewModel.onSnackbarDismissed(cancelEvent2.undoAction!!)
            assertNull(
                "DB row must be permanently deleted once snackbar dismisses",
                database.scheduledMessageLedgerDao().getWithParts(recurringUuid),
            )

            // 6. Send now emits snackbar with NO undo action
            val sendNowUuid = "22222222-2222-4222-8222-222222222202"
            radioDispatcher.scheduleMessage(
                scheduleUuid = sendNowUuid,
                conversationId = 11L,
                recipientAddress = "+15550101011",
                recipientDisplayName = "Maya",
                bodyText = "Sending now",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = fakeClockMillis.get() + 3_600_000L,
                nowEpochMillis = fakeClockMillis.get(),
            )
            viewModel.onSendScheduledMessageNow(sendNowUuid)
            val sendNowEvent = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            assertNull("Send now must NOT expose an undo action", sendNowEvent.undoAction)

            collectorJob.cancel()
        }

    @Test
    fun securityLockTransition_dismissesSnackbars_flushesPendingCancel_andInvalidatesUndoTokens() =
        runTest(testDispatcher) {
            val now = fakeClockMillis.get()
            val vaultedUuid = "33333333-3333-4333-8333-333333333303"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550104242",
                    lockedAtMillis = now,
                ),
            )
            radioDispatcher.scheduleMessage(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipientAddress = "+15550104242",
                recipientDisplayName = "Vault Contact",
                bodyText = "Secret message",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            val vaultAuthSessionManager = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            vaultAuthSessionManager.configureVaultPin("1234".toCharArray())
            assertTrue(vaultAuthSessionManager.unlockVaultWithPin("1234".toCharArray()))
            val viewModel = buildViewModel(vaultAuthSessionManager = vaultAuthSessionManager)
            val emittedEvents = mutableListOf<SchedulerUiEvent>()
            val collectorJob =
                launch(testDispatcher) {
                    viewModel.uiEvents.collect { emittedEvents += it }
                }

            // Start deferred cancel while vault is unlocked
            viewModel.onCancelScheduledMessage(vaultedUuid)
            val cancelEvent = emittedEvents.filterIsInstance<SchedulerUiEvent.ShowSnackbar>().last()
            val cancelToken = cancelEvent.undoAction as SchedulerUndoAction.Cancel
            assertNotNull(database.scheduledMessageLedgerDao().getWithParts(vaultedUuid))

            // Lock vault -> automatically triggers security lock transition via VaultAuthSessionManager observer
            vaultAuthSessionManager.lockVaultSession()

            assertTrue(
                "Lock transition must emit DismissActiveSnackbar",
                emittedEvents.last() is SchedulerUiEvent.DismissActiveSnackbar,
            )
            assertNull(
                "Lock transition must flush pending cancel immediately to DB",
                database.scheduledMessageLedgerDao().getWithParts(vaultedUuid),
            )

            // Re-running stale undo token after lock must be rejected fail-closed
            val eventCountBeforeStaleUndo = emittedEvents.size
            viewModel.onUndoAction(cancelToken)
            assertEquals(eventCountBeforeStaleUndo, emittedEvents.size)
            assertNull(database.scheduledMessageLedgerDao().getWithParts(vaultedUuid))

            collectorJob.cancel()
        }

    @Test
    fun onCleared_flushesPendingCancellationSoItemDoesNotResurrect() =
        runTest(testDispatcher) {
            val now = fakeClockMillis.get()
            val uuid = "44444444-4444-4444-8444-444444444404"
            radioDispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 20L,
                recipientAddress = "+15550102020",
                recipientDisplayName = "Priya",
                bodyText = "Flush me on cleared",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            val viewModel = buildViewModel()
            val collectorJob =
                launch(testDispatcher) {
                    viewModel.uiEvents.collect {}
                }

            viewModel.onCancelScheduledMessage(uuid)
            assertNotNull(database.scheduledMessageLedgerDao().getWithParts(uuid))

            // Invoke ViewModel.onCleared() via reflection as Android ViewModelStore does
            val onClearedMethod = viewModel.javaClass.getDeclaredMethod("onCleared")
            onClearedMethod.isAccessible = true
            onClearedMethod.invoke(viewModel)

            assertNull(
                "Pending cancel must be committed when ViewModel is cleared",
                database.scheduledMessageLedgerDao().getWithParts(uuid),
            )
            collectorJob.cancel()
        }

    private fun buildViewModel(vaultAuthSessionManager: VaultAuthSessionManager = VaultAuthSessionManager()): SchedulerViewModel {
        val dispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = testDispatcher
                override val io: CoroutineDispatcher = testDispatcher
                override val default: CoroutineDispatcher = testDispatcher
            }
        val vaultMembershipResolver =
            VaultMembershipResolver(
                vaultTrashDao = database.vaultTrashDao(),
                appMetadataDao = database.appMetadataDao(),
            )
        return SchedulerViewModel(
            ledgerDao = database.scheduledMessageLedgerDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            appContext = appContext,
            dispatcherProvider = dispatchers,
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultTrashDao = database.vaultTrashDao(),
            vaultMembershipResolver = vaultMembershipResolver,
            savedStateHandle = SavedStateHandle(),
            nowEpochMillisProvider = { fakeClockMillis.get() },
        )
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
            override val packageName: String = appContext.packageName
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

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val views = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
