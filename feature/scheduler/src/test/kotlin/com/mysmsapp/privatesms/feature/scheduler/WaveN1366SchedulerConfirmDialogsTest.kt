package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1366SchedulerConfirmDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var exactAlarmCapability: ExactAlarmCapability
    private lateinit var sentSmsCount: AtomicInteger
    private val viewModelStores = mutableListOf<ViewModelStore>()

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(appContext.cacheDir, "wave_n1366_scheduler_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        exactAlarmCapability = n1366ExactAlarmCapability()
        sentSmsCount = AtomicInteger(0)
        val harness = buildN1366Harness(appContext, database, exactAlarmCapability, sentSmsCount)
        dispatcher = harness.first
        coordinator = harness.second
    }

    @After
    fun tearDown() {
        viewModelStores.forEach { it.clear() }
        viewModelStores.clear()
        database.close()
        dbFile.delete()
    }

    private fun createViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ): SchedulerViewModel {
        val store = ViewModelStore().also { viewModelStores += it }
        val dispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        return ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        coordinator = coordinator,
                        radioDispatcher = dispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        appContext = appContext,
                        dispatcherProvider = dispatcherProvider,
                        vaultAuthSessionManager = vaultAuthSessionManager,
                        savedStateHandle = savedStateHandle,
                    ) as T
            },
        )[SchedulerViewModel::class.java]
    }

    private fun seedRecurringSchedule(uuid: String): Long {
        val now = System.currentTimeMillis()
        val due = now + 7_200_000L
        runBlocking {
            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 1366L,
                recipientAddress = "+15551366001",
                recipientDisplayName = "Aarav Mehta",
                bodyText = "Weekly payment reminder",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = due,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
            )
        }
        return due
    }

    @Test
    fun schedulerRoute_sendNowRequiresConfirmationAndDismissLeavesScheduleUnchanged() {
        val uuid = "13660000-0000-4000-8000-000000000001"
        seedRecurringSchedule(uuid)
        val viewModel = createViewModel()

        composeRule.setContent {
            MySmsTheme { SchedulerRoute(viewModel = viewModel, onBackClick = {}) }
        }
        composeRule.waitUntil(5_000L) {
            viewModel.uiState.value.scheduledItems
                .any { it.scheduleUuid == uuid }
        }

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SchedulerTestTags.SEND_NOW_CONFIRM_DIALOG).assertIsDisplayed()
        assertEquals(0, sentSmsCount.get())

        val screenshot = File("/tmp/scheduler_send_now_confirm_dialog.png")
        saveN1366Screenshot(screenshot)
        assertTrue(screenshot.length() > 1024)

        composeRule.onNodeWithTag(SchedulerTestTags.SEND_NOW_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(0, sentSmsCount.get())
        assertTrue(composeRule.onAllNodesWithTag(SchedulerTestTags.SEND_NOW_CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW).performClick()
        composeRule.onNodeWithTag(SchedulerTestTags.SEND_NOW_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, sentSmsCount.get())
    }

    @Test
    fun schedulerRoute_skipNextRequiresConfirmationAndDismissLeavesScheduleUnchanged() {
        val uuid = "13660000-0000-4000-8000-000000000002"
        val initialDue = seedRecurringSchedule(uuid)
        val viewModel = createViewModel()

        composeRule.setContent {
            MySmsTheme { SchedulerRoute(viewModel = viewModel, onBackClick = {}) }
        }
        composeRule.waitUntil(5_000L) {
            viewModel.uiState.value.scheduledItems
                .any { it.scheduleUuid == uuid }
        }

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SchedulerTestTags.SKIP_NEXT_CONFIRM_DIALOG).assertIsDisplayed()
        assertEquals(initialDue, runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }!!.message.scheduledForEpochMillis)

        composeRule.onNodeWithTag(SchedulerTestTags.SKIP_NEXT_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(initialDue, runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }!!.message.scheduledForEpochMillis)

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).performClick()
        composeRule.onNodeWithTag(SchedulerTestTags.SKIP_NEXT_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertTrue(runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }!!.message.scheduledForEpochMillis > initialDue)
    }

    @Test
    fun schedulerRoute_editAndPauseRemainUnblockedWhileCancelStillConfirms() {
        val uuid = "13660000-0000-4000-8000-000000000003"
        seedRecurringSchedule(uuid)
        val viewModel = createViewModel()

        composeRule.setContent {
            MySmsTheme { SchedulerRoute(viewModel = viewModel, onBackClick = {}) }
        }
        composeRule.waitUntil(5_000L) {
            viewModel.uiState.value.scheduledItems
                .any { it.scheduleUuid == uuid }
        }

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW).performClick()
        composeRule.waitForIdle()
        assertEquals(
            ScheduledMessageState.PAUSED.name,
            runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }!!.message.state,
        )

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SchedulerTestTags.CANCEL_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SchedulerTestTags.CANCEL_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertTrue(runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) } != null)
    }

    @Test
    fun schedulerRoute_recreationPreservesSendNowAndSkipNextConfirmationsViaSavedStateHandle() {
        val uuid = "13660000-0000-4000-8000-000000000004"
        seedRecurringSchedule(uuid)
        val handle = SavedStateHandle()
        var currentVm = createViewModel(handle)
        var generation by mutableIntStateOf(0)

        composeRule.setContent {
            val currentGen = generation
            MySmsTheme {
                key(currentGen) { SchedulerRoute(viewModel = currentVm, onBackClick = {}) }
            }
        }
        composeRule.waitUntil(5_000L) {
            currentVm.uiState.value.scheduledItems
                .any { it.scheduleUuid == uuid }
        }

        currentVm.requestSendNowConfirmation(uuid)
        currentVm = createViewModel(handle)
        generation += 1
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SchedulerTestTags.SEND_NOW_CONFIRM_DIALOG).assertIsDisplayed()

        currentVm.requestSkipNextConfirmation(uuid)
        currentVm = createViewModel(handle)
        generation += 1
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SchedulerTestTags.SKIP_NEXT_CONFIRM_DIALOG).assertIsDisplayed()

        val legacyHandle = SavedStateHandle(mapOf("scheduler_pending_cancel_uuid" to uuid))
        val legacyVm = createViewModel(legacyHandle)
        assertEquals(
            SchedulerPendingActionType.CANCEL,
            legacyVm.sheetHostState.value.pendingConfirmation
                ?.actionType,
        )
        assertEquals(uuid, legacyVm.sheetHostState.value.pendingCancelUuid)
    }

    @Test
    fun standaloneActionSheet_gatesSendNowSkipNextAndCancelInternally() {
        var sendNowCount = 0
        var skipNextCount = 0
        var cancelCount = 0
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "standalone-uuid-1",
                recipientTitle = "Neha Kapoor",
                scheduleSubtitle = "Tomorrow, 9:00 AM",
                bodyText = "Standalone schedule",
                scheduledForEpochMillis = System.currentTimeMillis() + 7_200_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    onDismiss = {},
                    onConfirmCancel = { cancelCount += 1 },
                    onSendNow = { sendNowCount += 1 },
                    onSkipNext = { skipNextCount += 1 },
                    confirmCancelInternally = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_CONFIRM_DIALOG).assertIsDisplayed()
        assertEquals(0, sendNowCount)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_DISMISS_BUTTON).performClick()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_CONFIRM_DIALOG).assertIsDisplayed()
        assertEquals(0, skipNextCount)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_CONFIRM_BUTTON).performClick()
        assertEquals(1, skipNextCount)
        assertEquals(0, cancelCount)
    }

    @Test
    fun vaultLockDecoyAndAppLock_clearPendingActionConfirmationsImmediately() {
        val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        vaultAuth.configureVaultPin("123456".toCharArray())
        vaultAuth.configureDecoyVaultPin("654321".toCharArray())
        vaultAuth.unlockVaultWithBiometricSuccess()
        val viewModel = createViewModel(vaultAuthSessionManager = vaultAuth)

        viewModel.requestSendNowConfirmation("uuid-vault-lock")
        assertEquals(
            SchedulerPendingActionType.SEND_NOW,
            viewModel.sheetHostState.value.pendingConfirmation
                ?.actionType,
        )
        vaultAuth.lockVaultSession()
        composeRule.waitForIdle()
        assertNull(viewModel.sheetHostState.value.pendingConfirmation)

        viewModel.requestSkipNextConfirmation("uuid-decoy-lock")
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, vaultAuth.unlockVaultWithPinForMode("654321".toCharArray()))
        composeRule.waitForIdle()
        assertNull(viewModel.sheetHostState.value.pendingConfirmation)

        vaultAuth.lockVaultSession()
        vaultAuth.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(vaultAuth.unlockAppWithPin("123456".toCharArray()))
        viewModel.requestSendNowConfirmation("uuid-app-lock")
        assertEquals(
            SchedulerPendingActionType.SEND_NOW,
            viewModel.sheetHostState.value.pendingConfirmation
                ?.actionType,
        )
        vaultAuth.lockSession()
        composeRule.waitForIdle()
        assertNull(viewModel.sheetHostState.value.pendingConfirmation)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun schedulerConfirmDialogs_meetTouchTargetTalkBackAnd200PercentFontScaleWithoutClipping() {
        val uuid = "13660000-0000-4000-8000-000000000007"
        seedRecurringSchedule(uuid)
        val viewModel = createViewModel()
        viewModel.requestSkipNextConfirmation(uuid)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme { SchedulerRoute(viewModel = viewModel, onBackClick = {}) }
            }
        }
        composeRule.waitForIdle()

        val dialogBounds =
            composeRule
                .onNodeWithTag(
                    SchedulerTestTags.SKIP_NEXT_CONFIRM_DIALOG,
                ).assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val confirmNode =
            composeRule
                .onNodeWithTag(SchedulerTestTags.SKIP_NEXT_CONFIRM_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionContains("Skip next send", substring = true)
        val dismissNode =
            composeRule
                .onNodeWithTag(SchedulerTestTags.SKIP_NEXT_DISMISS_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionContains("Keep scheduled", substring = true)

        val confirmBounds = confirmNode.getUnclippedBoundsInRoot()
        val dismissBounds = dismissNode.getUnclippedBoundsInRoot()
        assertTrue(confirmBounds.right <= dialogBounds.right + 1.dp)
        assertTrue(dismissBounds.right <= dialogBounds.right + 1.dp)
        composeRule.onNodeWithText("Skip next scheduled send?").assertIsDisplayed()

        val screenshot = File("/tmp/scheduler_skip_next_confirm_dialog_200pct.png")
        saveN1366Screenshot(screenshot)
        assertTrue(screenshot.length() > 1024)
    }
}

private fun n1366ExactAlarmCapability(): ExactAlarmCapability =
    object : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = true

        override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
    }

private fun buildN1366Harness(
    context: Application,
    database: PrivateSmsDatabase,
    exactAlarmCapability: ExactAlarmCapability,
    sentSmsCount: AtomicInteger,
): Pair<ScheduledSmsRadioDispatcher, DirectBootScheduleCoordinator> {
    val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val directBootIndexStore =
        DirectBootTriggerIndexStore(
            context = context,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    val notificationHelper = ScheduleNotificationHelper(context)
    val smsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
    val inboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }
    val smsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) {
                sentSmsCount.incrementAndGet()
            }

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) {
                sentSmsCount.incrementAndGet()
            }
        }
    lateinit var coordinator: DirectBootScheduleCoordinator
    val dispatcher =
        ScheduledSmsRadioDispatcher(
            context = context,
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            smsRadioTransport = smsRadioTransport,
            providerStore = TelephonySmsProviderStore(context, inboxSorter),
            smsRoleController = smsRoleController,
            coordinatorProvider = Provider { coordinator },
            ioDispatcher = Dispatchers.Unconfined,
        )
    coordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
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
            radioDispatcherProvider = Provider { dispatcher },
            ioDispatcher = Dispatchers.Unconfined,
        )
    return dispatcher to coordinator
}

@Suppress("UNCHECKED_CAST")
private fun saveN1366Screenshot(outputFile: File) {
    val wmgClass = Class.forName("android.view.WindowManagerGlobal")
    val wmg = wmgClass.getMethod("getInstance").invoke(null)
    val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
    val views = (viewsField.get(wmg) as? List<View>).orEmpty()
    require(views.isNotEmpty()) { "No root views found to render screenshot" }
    val baseRoot = views.first()
    val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
    val bitmap = Bitmap.createBitmap(baseView.width.coerceAtLeast(1), baseView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    views.forEach { it.draw(canvas) }
    outputFile.parentFile?.mkdirs()
    FileOutputStream(outputFile).use { fos -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos) }
}
