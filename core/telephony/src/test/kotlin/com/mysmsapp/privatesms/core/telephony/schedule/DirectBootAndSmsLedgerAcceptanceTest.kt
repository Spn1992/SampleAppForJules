package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.ExactAlarmDeliveryMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DirectBootAndSmsLedgerAcceptanceTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private lateinit var exactAlarmCapability: MutableExactAlarmCapability
    private lateinit var userUnlockedChecker: MutableUserUnlockedChecker
    private lateinit var fallbackWorkScheduler: RecordingFallbackWorkScheduler
    private lateinit var smsRadioTransport: RecordingSmsRadioTransport
    private lateinit var smsRoleController: MutableSmsRoleController
    private lateinit var inboxSorter: CountingBackgroundInboxSorter
    private lateinit var providerStore: TelephonySmsProviderStore
    private lateinit var smsProvider: RecordingSmsContentProvider

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
        )
        context = app
        smsProvider = Robolectric.setupContentProvider(RecordingSmsContentProvider::class.java, "sms")
        smsRoleController = MutableSmsRoleController(roleHeld = true, packageName = context.packageName)
        inboxSorter = CountingBackgroundInboxSorter()
        providerStore = TelephonySmsProviderStore(context, inboxSorter)
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "acceptance_privatesms.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        notificationHelper = ScheduleNotificationHelper(context)
        exactAlarmCapability = MutableExactAlarmCapability(allowed = true)
        userUnlockedChecker = MutableUserUnlockedChecker(unlocked = true)
        fallbackWorkScheduler = RecordingFallbackWorkScheduler()
        smsRadioTransport = RecordingSmsRadioTransport()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    /**
     * Acceptance Criterion 2:
     * Schedule an exact reminder and a scheduled SMS, revoke `SCHEDULE_EXACT_ALARM`, restart the
     * app / broadcast `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`, and verify pending
     * schedules convert to inexact + WorkManager fallback and emit `canScheduleExactAlarms == false`.
     */
    @Test
    fun `AC2 revoking SCHEDULE_EXACT_ALARM and restarting converts pending schedules to inexact and WorkManager fallback`() =
        runTest {
            val now = System.currentTimeMillis()
            val reminderScheduleId = "11111111-1111-4111-8111-111111111111"
            val smsScheduleUuid = "22222222-2222-4222-8222-222222222222"

            val radioDispatcher = createRadioDispatcher()
            val coordinator = createCoordinator(radioDispatcher)

            coordinator.scheduleReminder(
                scheduleId = reminderScheduleId,
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express 12009",
                providerName = "IRCTC",
                eventEpochMillis = now + 7_200_000L,
                triggerEpochMillis = now + 3_600_000L,
                referenceCode = "8421904412",
                nowEpochMillis = now,
            )
            radioDispatcher.scheduleMessage(
                scheduleUuid = smsScheduleUuid,
                conversationId = 7L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = "Reaching Mumbai Central at 7:45 AM.",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now + 5_400_000L,
                nowEpochMillis = now,
            )
            coordinator.reconcileAll(ReconcileReason.APP_STARTUP, nowEpochMillis = now)

            assertTrue(coordinator.canScheduleExactAlarms.value)
            assertEquals(ExactAlarmDeliveryMode.EXACT, coordinator.deliveryMode.value)
            assertTrue(database.reminderScheduleDao().getScheduleById(reminderScheduleId)!!.exactAlarmGranted)
            assertTrue(
                database
                    .scheduledMessageLedgerDao()
                    .getMessageWithParts(smsScheduleUuid)!!
                    .message.exactAlarmGranted,
            )
            assertTrue(
                "No WorkManager fallback job should be active while exact alarms are granted",
                fallbackWorkScheduler.scheduledDelaysByKey.isEmpty(),
            )

            // Revoke SCHEDULE_EXACT_ALARM in OS settings and simulate app restart + broadcast reconciliation
            exactAlarmCapability.allowed = false
            ShadowAlarmManager.setCanScheduleExactAlarms(false)

            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val restartedDispatcher = createRadioDispatcher(ioDispatcher = testDispatcher)
            val restartedCoordinator = createCoordinator(restartedDispatcher, ioDispatcher = testDispatcher)
            val lifecycleReceiver =
                ScheduleLifecycleReceiver(
                    coordinator = restartedCoordinator,
                    dispatcher = testDispatcher,
                )
            lifecycleReceiver.onReceive(
                context,
                Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED),
            )
            restartedCoordinator.reconcileAll(ReconcileReason.APP_STARTUP, nowEpochMillis = now + 10_000L)

            assertFalse(restartedCoordinator.canScheduleExactAlarms.value)
            assertEquals(ExactAlarmDeliveryMode.INEXACT_FALLBACK, restartedCoordinator.deliveryMode.value)
            assertFalse(database.reminderScheduleDao().getScheduleById(reminderScheduleId)!!.exactAlarmGranted)
            assertFalse(
                database
                    .scheduledMessageLedgerDao()
                    .getMessageWithParts(smsScheduleUuid)!!
                    .message.exactAlarmGranted,
            )

            val expectedReminderKey = "${DirectBootItemType.TRAVEL_REMINDER.name}:$reminderScheduleId"
            val expectedSmsKey = "${DirectBootItemType.SCHEDULED_SMS.name}:$smsScheduleUuid"
            assertTrue(expectedReminderKey in fallbackWorkScheduler.scheduledDelaysByKey)
            assertTrue(expectedSmsKey in fallbackWorkScheduler.scheduledDelaysByKey)

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertTrue(
                "Inexact AlarmManager fallback alarms must be armed",
                shadowOf(alarmManager).scheduledAlarms.size >= 2,
            )
        }

    /**
     * Acceptance Criterion 3:
     * Inspect device-protected storage before user unlock to confirm zero message bodies, phone
     * numbers, PNRs, or amounts exist on disk, verify a locked reboot (`LOCKED_BOOT_COMPLETED`)
     * posts a redacted pre-unlock alert without touching credential-encrypted DB, and verify
     * `ACTION_USER_UNLOCKED` hydrates full card details and dispatches queued due sends.
     */
    @Test
    fun `AC3 direct boot locked reboot posts zero-PII redacted notification and hydrates on ACTION_USER_UNLOCKED`() =
        runTest {
            val t0 = 1_765_600_000_000L
            val travelTrigger = t0 + 60_000L
            val smsTrigger = t0 + 90_000L
            val travelScheduleId = "33333333-3333-4333-8333-333333333333"
            val smsScheduleUuid = "44444444-4444-4444-8444-444444444444"

            val unlockedDispatcher = createRadioDispatcher()
            val unlockedCoordinator = createCoordinator(unlockedDispatcher)

            unlockedCoordinator.scheduleReminder(
                scheduleId = travelScheduleId,
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express 12009 · Coach C4",
                providerName = "IRCTC",
                eventEpochMillis = travelTrigger + 1_800_000L,
                triggerEpochMillis = travelTrigger,
                amountPaise = 184_000L,
                referenceCode = "8421904412",
                nowEpochMillis = t0,
            )
            unlockedDispatcher.scheduleMessage(
                scheduleUuid = smsScheduleUuid,
                conversationId = 19L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = "नमस्ते माँ, मैं सुबह ६ बजे स्टेशन पहुँच जाऊँगा।",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = smsTrigger,
                nowEpochMillis = t0,
            )

            // 1. Inspect every file inside device-protected storage for zero PII (raw bytes AND decrypted index)
            val dpFiles =
                directBootIndexStore
                    .storageDirectory()
                    .walkTopDown()
                    .filter { it.isFile }
                    .toList()
            assertTrue("Expected encrypted Direct Boot index and wrapped key files", dpFiles.size >= 2)
            val forbiddenPiiTokens =
                listOf(
                    "Shatabdi",
                    "12009",
                    "IRCTC",
                    "8421904412",
                    "1840",
                    "184000",
                    "9820144120",
                    "Maa",
                    "नमस्ते",
                    "Airtel",
                    "privatesms_encrypted.db",
                    "sqlcipher_master_key.enc",
                )
            for (file in dpFiles) {
                val rawUtf8 = String(file.readBytes(), StandardCharsets.UTF_8)
                val rawLatin1 = String(file.readBytes(), StandardCharsets.ISO_8859_1)
                for (pii in forbiddenPiiTokens) {
                    assertFalse("Device-protected file ${file.name} leaked '$pii'", rawUtf8.contains(pii))
                    assertFalse("Device-protected file ${file.name} leaked '$pii'", rawLatin1.contains(pii))
                }
            }
            val decryptedSerialized = directBootIndexStore.readEntries().toString()
            for (pii in forbiddenPiiTokens) {
                assertFalse("Decrypted Direct Boot entries leaked '$pii'", decryptedSerialized.contains(pii))
            }

            // 2. Simulate overnight reboot into Direct Boot (`isUserUnlocked = false`)
            //    Guard all credential-encrypted providers so ANY pre-unlock DB touch immediately fails the test!
            userUnlockedChecker.unlocked = false
            val lockedTestDispatcher = UnconfinedTestDispatcher(testScheduler)
            val lockedCoordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    userUnlockedChecker = userUnlockedChecker,
                    fallbackWorkScheduler = fallbackWorkScheduler,
                    reminderDaoProvider =
                        Provider {
                            throw IllegalStateException("Credential-encrypted ReminderScheduleDao accessed before user unlock!")
                        },
                    ledgerDaoProvider =
                        Provider {
                            throw IllegalStateException("Credential-encrypted ScheduledMessageLedgerDao accessed before user unlock!")
                        },
                    radioDispatcherProvider =
                        Provider {
                            throw IllegalStateException("Credential-encrypted ScheduledSmsRadioDispatcher accessed before user unlock!")
                        },
                    ioDispatcher = lockedTestDispatcher,
                )

            // Fire LOCKED_BOOT_COMPLETED before trigger time -> arms alarms from Tink index without opening DB
            lockedCoordinator.reconcileAll(ReconcileReason.LOCKED_BOOT_COMPLETED, nowEpochMillis = t0 + 10_000L)
            assertEquals(2, lockedCoordinator.armedDirectBootCount.value)

            // Advance clock past travelTrigger & smsTrigger while device is STILL LOCKED and fire triggers
            val triggerReceiver =
                ScheduleTriggerReceiver(
                    coordinator = lockedCoordinator,
                    dispatcher = lockedTestDispatcher,
                )
            triggerReceiver.onReceive(
                context,
                AlarmTriggerIntentFactory.createExplicitIntent(
                    context = context,
                    itemType = DirectBootItemType.TRAVEL_REMINDER,
                    scheduleUuid = travelScheduleId,
                ),
            )
            triggerReceiver.onReceive(
                context,
                AlarmTriggerIntentFactory.createExplicitIntent(
                    context = context,
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                    scheduleUuid = smsScheduleUuid,
                ),
            )

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            val preUnlockNotifications = shadowOf(notificationManager).allNotifications
            assertEquals(2, preUnlockNotifications.size)

            val preUnlockTravelNotif =
                preUnlockNotifications.first {
                    it.channelId == ScheduleNotificationHelper.CHANNEL_REMINDERS
                }
            assertEquals(Notification.VISIBILITY_PRIVATE, preUnlockTravelNotif.visibility)
            val preUnlockTitle = preUnlockTravelNotif.extras.getString(Notification.EXTRA_TITLE).orEmpty()
            val preUnlockText = preUnlockTravelNotif.extras.getString(Notification.EXTRA_TEXT).orEmpty()
            assertEquals("Travel reminder active", preUnlockTitle)
            assertFalse(preUnlockTitle.contains("Shatabdi"))
            assertFalse(preUnlockText.contains("8421904412"))
            assertEquals("Zero SMS may transmit before user unlock", 0, smsRadioTransport.totalTransmissions)

            // 3. User enters PIN/biometric -> ACTION_USER_UNLOCKED hydrates full reminder card & dispatches queued SMS
            userUnlockedChecker.unlocked = true
            val postUnlockDispatcher = createRadioDispatcher()
            val postUnlockCoordinator = createCoordinator(postUnlockDispatcher)
            postUnlockCoordinator.reconcileAll(
                reason = ReconcileReason.USER_UNLOCKED,
                nowEpochMillis = smsTrigger + 5_000L,
            )

            val hydratedSchedule = database.reminderScheduleDao().getScheduleById(travelScheduleId)!!
            assertNotNull(hydratedSchedule.firedAtEpochMillis)
            assertTrue(hydratedSchedule.firedInDirectBoot)

            val postUnlockTravelNotif =
                shadowOf(notificationManager).allNotifications.first {
                    it.channelId == ScheduleNotificationHelper.CHANNEL_REMINDERS
                }
            val hydratedTitle = postUnlockTravelNotif.extras.getString(Notification.EXTRA_TITLE).orEmpty()
            val hydratedText = postUnlockTravelNotif.extras.getString(Notification.EXTRA_TEXT).orEmpty()
            assertTrue(hydratedTitle.contains("Shatabdi Express 12009"))
            assertTrue(hydratedText.contains("Ref 8421904412"))
            // Lock-screen publicVersion remains redacted
            assertNotNull(postUnlockTravelNotif.publicVersion)
            assertFalse(
                postUnlockTravelNotif.publicVersion.extras
                    .getString(Notification.EXTRA_TITLE)
                    .orEmpty()
                    .contains("Shatabdi"),
            )

            // Queued scheduled SMS was hydrated and dispatched to radio upon unlock
            assertEquals(1, smsRadioTransport.totalTransmissions)
            val dispatchedSms = database.scheduledMessageLedgerDao().getMessageWithParts(smsScheduleUuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, dispatchedSms.message.state)
        }

    /**
     * Acceptance Criterion 4:
     * Kill the app process after a 3-part SMS is marked `DISPATCHED_TO_RADIO`, deliver `SmsManager`
     * sent `PendingIntent`s (using deterministic `(schedule_uuid, part_index)` request codes), and
     * confirm all completed segments update to `SENT` instead of flagging `NEEDS_ATTENTION`.
     */
    @Test
    fun `AC4 process death after 3-part SMS dispatched to radio updates segments to SENT on PendingIntent callbacks`() =
        runTest {
            val dispatchTime = 1_765_700_000_000L
            val scheduleUuid = "55555555-5555-4555-8555-555555555555"
            val threePartHindiBody = buildThreePartHindiBody()
            assertEquals(3, SmsSegmentSplitter.split(threePartHindiBody).size)

            val initialDispatcher = createRadioDispatcher()
            initialDispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 88L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = threePartHindiBody,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = dispatchTime,
                nowEpochMillis = dispatchTime - 60_000L,
            )
            initialDispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = dispatchTime)

            val midFlight = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, midFlight.message.state)
            assertEquals(3, midFlight.orderedParts.size)
            midFlight.orderedParts.forEachIndexed { index, part ->
                assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, part.state)
                assertEquals(
                    PendingIntentRequestCodes.forSmsSegment(scheduleUuid, index),
                    part.requestCode,
                )
            }
            assertEquals(
                3,
                midFlight.orderedParts
                    .map { it.requestCode }
                    .distinct()
                    .size,
            )
            val capturedPendingIntents = smsRadioTransport.lastMultipartPendingIntents
            assertEquals(3, capturedPendingIntents.size)

            // Simulate background process death & fresh startup reconciliation within grace window:
            // Create brand-new dispatcher + coordinator instances against the persisted Room DB.
            val postDeathDispatcher = createRadioDispatcher(ioDispatcher = UnconfinedTestDispatcher(testScheduler))
            val postDeathCoordinator = createCoordinator(postDeathDispatcher, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
            postDeathCoordinator.reconcileAll(
                reason = ReconcileReason.APP_STARTUP,
                nowEpochMillis = dispatchTime + 4_000L,
            )

            // Must remain SENDING (awaiting modem callbacks), NOT prematurely Needs Attention
            assertEquals(
                ScheduledMessageState.SENDING.name,
                database
                    .scheduledMessageLedgerDao()
                    .getMessageWithParts(scheduleUuid)!!
                    .message.state,
            )

            // Deliver the 3 PendingIntent radio callbacks to a fresh SmsSegmentSentReceiver instance
            for (partIndex in 0 until 3) {
                val pendingIntent = capturedPendingIntents[partIndex]
                val shadowPi = shadowOf(pendingIntent)
                // Verify deterministic requestCode matches what was passed into SmsManager
                assertEquals(
                    PendingIntentRequestCodes.forSmsSegment(scheduleUuid, partIndex),
                    shadowPi.requestCode,
                )
                assertTrue("Expected broadcast PendingIntent", shadowPi.isBroadcast)

                val receiver =
                    SmsSegmentSentReceiver(
                        radioDispatcher = postDeathDispatcher,
                        dispatcher = UnconfinedTestDispatcher(testScheduler),
                    )
                val deliveredIntent = Intent(shadowPi.savedIntent).setComponent(null)
                context.sendOrderedBroadcast(
                    deliveredIntent,
                    null,
                    receiver,
                    null,
                    Activity.RESULT_OK,
                    null,
                    null,
                )
                shadowOf(Looper.getMainLooper()).idle()
            }

            val completed = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, completed.message.state)
            assertNotEquals(ScheduledMessageState.NEEDS_ATTENTION.name, completed.message.state)
            completed.orderedParts.forEach { part ->
                assertEquals(ScheduledMessagePartState.SENT.name, part.state)
                assertEquals(Activity.RESULT_OK, part.radioResultCode)
            }
        }

    /**
     * Acceptance Criterion 5:
     * Simulate partial failure across a 3-part SMS (parts 1–2 `RESULT_OK`, part 3
     * `RESULT_ERROR_NO_SERVICE`), verify the message enters `NEEDS_ATTENTION`, trigger
     * `Retry Failed Parts`, and assert `SmsManager` transmits **only** part 3.
     */
    @Test
    fun `AC5 partial failure across 3-part SMS enters NEEDS_ATTENTION and retryFailedParts transmits only part 3`() =
        runTest {
            val now = 1_765_800_000_000L
            val scheduleUuid = "66666666-6666-4666-8666-666666666666"
            val threePartHindiBody = buildThreePartHindiBody()
            val expectedSegments = SmsSegmentSplitter.split(threePartHindiBody)
            assertEquals(3, expectedSegments.size)

            val dispatcher = createRadioDispatcher()
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 101L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = threePartHindiBody,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 30_000L,
            )
            dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now)
            assertEquals(1, smsRadioTransport.multipartCalls.size)
            assertEquals(0, smsRadioTransport.singlePartCalls.size)

            // Parts 0 and 1 succeed; part 2 fails with RESULT_ERROR_NO_SERVICE
            dispatcher.onSegmentRadioResult(
                scheduleUuid = scheduleUuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = now + 1_000L,
            )
            dispatcher.onSegmentRadioResult(
                scheduleUuid = scheduleUuid,
                partIndex = 1,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = now + 1_200L,
            )
            dispatcher.onSegmentRadioResult(
                scheduleUuid = scheduleUuid,
                partIndex = 2,
                resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                nowEpochMillis = now + 1_500L,
            )

            val afterPartialFailure = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, afterPartialFailure.message.state)
            assertEquals(ScheduledMessagePartState.SENT.name, afterPartialFailure.orderedParts[0].state)
            assertEquals(ScheduledMessagePartState.SENT.name, afterPartialFailure.orderedParts[1].state)
            assertEquals(ScheduledMessagePartState.FAILED.name, afterPartialFailure.orderedParts[2].state)
            assertEquals("No mobile service", afterPartialFailure.orderedParts[2].failureReason)

            // Clear radio call log, then trigger "Retry Failed Parts"
            smsRadioTransport.clearRecordedCalls()
            val retriedCount =
                dispatcher.retryFailedParts(
                    scheduleUuid = scheduleUuid,
                    nowEpochMillis = now + 30_000L,
                )

            assertEquals("Retry Failed Parts must dispatch strictly 1 failed segment", 1, retriedCount)
            assertEquals("Multipart send must NOT be invoked on single-segment retry", 0, smsRadioTransport.multipartCalls.size)
            assertEquals("Single-part send must be invoked strictly once for part 3", 1, smsRadioTransport.singlePartCalls.size)

            val retriedCall = smsRadioTransport.singlePartCalls.single()
            assertEquals("+919820144120", retriedCall.destinationAddress)
            assertEquals(
                "Only segment index 2 text may be transmitted on retry — parts 0 and 1 must never duplicate",
                expectedSegments[2].text,
                retriedCall.partText,
            )
            assertEquals(
                PendingIntentRequestCodes.forSmsSegment(scheduleUuid, 2),
                shadowOf(retriedCall.sentIntent).requestCode,
            )

            // Deliver RESULT_OK for retried part 2 -> whole message transitions to SENT
            dispatcher.onSegmentRadioResult(
                scheduleUuid = scheduleUuid,
                partIndex = 2,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = now + 31_000L,
            )
            val finalBundle = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, finalBundle.message.state)
            assertTrue(finalBundle.orderedParts.all { it.state == ScheduledMessagePartState.SENT.name })
        }

    @Test
    fun `scheduleMessage arms AlarmManager and FallbackWorkScheduler and cancelScheduledMessage cancels both`() =
        runTest {
            exactAlarmCapability.allowed = false
            val dispatcher = createRadioDispatcher()
            val now = 1_765_100_000_000L
            val triggerAt = now + 600_000L
            val scheduleUuid = "77777777-8888-4999-8aaa-bbbbbbbbbbbb"

            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 10L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = "Reached Mumbai safely",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = triggerAt,
                nowEpochMillis = now,
            )

            val alarmManager = context.getSystemService(AlarmManager::class.java)!!
            val shadowAlarmManager: ShadowAlarmManager = shadowOf(alarmManager)
            assertTrue(
                "Expected AlarmManager to have an armed scheduled SMS alarm",
                shadowAlarmManager.scheduledAlarms.isNotEmpty(),
            )
            val workKey = "${DirectBootItemType.SCHEDULED_SMS.name}:$scheduleUuid"
            assertTrue(
                "Expected FallbackWorkScheduler to be armed when exact alarms are unavailable",
                fallbackWorkScheduler.scheduledDelaysByKey.containsKey(workKey),
            )

            dispatcher.cancelScheduledMessage(scheduleUuid, nowEpochMillis = now + 1_000L)

            assertTrue(
                "Expected AlarmManager alarm to be cancelled",
                shadowAlarmManager.scheduledAlarms.isEmpty(),
            )
            assertFalse(
                "Expected FallbackWorkScheduler work to be cancelled",
                fallbackWorkScheduler.scheduledDelaysByKey.containsKey(workKey),
            )
            assertEquals(null, database.scheduledMessageLedgerDao().getWithParts(scheduleUuid))
        }

    @Test
    fun `dispatchDueMessage gates on ROLE_SMS and writes Outbox then transitions to SENT via TelephonySmsProviderStore`() =
        runTest {
            val dispatcher = createRadioDispatcher()
            val now = 1_765_200_000_000L
            val blockedUuid = "88888888-1111-4222-8333-444444444444"

            dispatcher.scheduleMessage(
                scheduleUuid = blockedUuid,
                conversationId = 11L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = "Blocked without ROLE_SMS",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 60_000L,
            )

            smsRoleController.roleHeld = false
            val blockedDispatched = dispatcher.dispatchDueMessage(blockedUuid, nowEpochMillis = now)
            assertFalse("Must refuse dispatch when ROLE_SMS is not held", blockedDispatched)
            assertEquals(0, smsRadioTransport.totalTransmissions)
            assertEquals(0, smsProvider.smsRows.size)

            // Restore ROLE_SMS and verify full Outbox -> Sent custody lifecycle
            smsRoleController.roleHeld = true
            val sentUuid = "99999999-1111-4222-8333-444444444444"
            dispatcher.scheduleMessage(
                scheduleUuid = sentUuid,
                conversationId = 12L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = "Reached Mumbai safely, will call after dinner.",
                subId = 2,
                simLabel = "Jio SIM 2",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 30_000L,
            )

            val dispatched = dispatcher.dispatchDueMessage(sentUuid, nowEpochMillis = now)
            assertTrue(dispatched)
            val afterDispatch = database.scheduledMessageLedgerDao().getWithParts(sentUuid)!!
            assertNotNull(afterDispatch.message.providerMessageUri)
            assertEquals(1, smsProvider.smsRows.size)
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                smsProvider.smsRows.values
                    .single()
                    .getAsInteger(Telephony.Sms.TYPE)
                    .toInt(),
            )
            assertTrue("Expected BackgroundInboxSorter refresh on Outbox write", inboxSorter.refreshCount >= 1)

            val refreshCountBeforeSent = inboxSorter.refreshCount
            dispatcher.onSegmentRadioResult(
                scheduleUuid = sentUuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = now + 2_000L,
            )
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_SENT,
                smsProvider.smsRows.values
                    .single()
                    .getAsInteger(Telephony.Sms.TYPE)
                    .toInt(),
            )
            assertTrue(
                "Expected BackgroundInboxSorter refresh on Sent transition",
                inboxSorter.refreshCount > refreshCountBeforeSent,
            )
        }

    @Test
    fun editingPartiallySentScheduledMessage_preservesSentSegments_andDispatchesOnlyUnsentParts() =
        runTest {
            val dispatcher = createRadioDispatcher()
            val now = 1_765_000_000_000L
            val scheduleUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            // 3-part Unicode (UCS-2) Hindi message (> 134 chars -> 3 parts of 67/67/remaining)
            val part1Text = "अ".repeat(67)
            val part2Text = "ब".repeat(67)
            val part3Original = "स".repeat(20)
            val part3Updated = "द".repeat(25)

            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 20L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = part1Text + part2Text + part3Original,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 60_000L,
            )

            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
            assertEquals(1, smsRadioTransport.multipartCalls.size)
            assertEquals(
                3,
                smsRadioTransport.multipartCalls
                    .single()
                    .parts.size,
            )

            // Parts 0 & 1 succeed; Part 2 fails
            dispatcher.onSegmentRadioResult(scheduleUuid, 0, Activity.RESULT_OK, now + 1_000L)
            dispatcher.onSegmentRadioResult(scheduleUuid, 1, Activity.RESULT_OK, now + 1_000L)
            dispatcher.onSegmentRadioResult(scheduleUuid, 2, SmsManager.RESULT_ERROR_NO_SERVICE, now + 1_000L)

            // Edit body and reschedule the partially sent message
            val rescheduledAt = now + 3_600_000L
            val updated =
                dispatcher.scheduleMessage(
                    scheduleUuid = scheduleUuid,
                    conversationId = 20L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Maa",
                    bodyText = part1Text + part2Text + part3Updated,
                    subId = 1,
                    simLabel = "Airtel SIM 1",
                    scheduledForEpochMillis = rescheduledAt,
                    nowEpochMillis = now + 2_000L,
                )

            assertEquals(ScheduledMessageState.SCHEDULED.name, updated.message.state)
            assertEquals(ScheduledMessagePartState.SENT.name, updated.orderedParts[0].state)
            assertEquals(ScheduledMessagePartState.SENT.name, updated.orderedParts[1].state)
            assertEquals(ScheduledMessagePartState.QUEUED.name, updated.orderedParts[2].state)

            // Dispatch at the new scheduled time -> ONLY Part 2 is transmitted as a single-part SMS!
            smsRadioTransport.clearRecordedCalls()
            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = rescheduledAt))
            assertEquals("Must not re-send multipart when only 1 part is unsent", 0, smsRadioTransport.multipartCalls.size)
            assertEquals(
                "Only the 1 unsent segment should be transmitted; SENT segments must never re-send",
                1,
                smsRadioTransport.singlePartCalls.size,
            )
            assertEquals(part3Updated, smsRadioTransport.singlePartCalls.single().partText)
        }

    @Test
    fun `interrupted in-flight scheduled SMS recovers on BOOT_COMPLETED and USER_UNLOCKED with failed outbox and alert`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val now = 1_750_000_000_000L
            val radioDispatcher = createRadioDispatcher(ioDispatcher = testDispatcher)
            val coordinator = createCoordinator(radioDispatcher, ioDispatcher = testDispatcher)
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!

            suspend fun seedInFlightSchedule(uuid: String): Long {
                radioDispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 90L,
                    recipientAddress = "+919820199999",
                    recipientDisplayName = "Aarav",
                    bodyText = "Scheduled before reboot",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = now,
                    nowEpochMillis = now,
                )
                assertTrue(radioDispatcher.dispatchDueMessage(uuid, nowEpochMillis = now))
                val inFlight = database.scheduledMessageLedgerDao().getMessageWithParts(uuid)!!
                assertEquals(ScheduledMessageState.SENDING.name, inFlight.message.state)
                val outboxUri = Uri.parse(requireNotNull(inFlight.message.providerMessageUri))
                val outboxId = ContentUris.parseId(outboxUri)
                assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, smsProvider.smsRows[outboxId]?.getAsInteger(Telephony.Sms.TYPE))
                return outboxId
            }

            // Case 1: BOOT_COMPLETED recovery
            val bootUuid = "91111111-1111-4111-8111-111111111111"
            val bootOutboxId = seedInFlightSchedule(bootUuid)
            notificationManager.cancelAll()
            coordinator.reconcileAll(ReconcileReason.BOOT_COMPLETED, nowEpochMillis = now + 5_000L)

            val bootRecovered = database.scheduledMessageLedgerDao().getMessageWithParts(bootUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, bootRecovered.message.state)
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_FAILED,
                smsProvider.smsRows[bootOutboxId]?.getAsInteger(Telephony.Sms.TYPE),
            )
            assertTrue(
                "Expected failure alert notification after BOOT_COMPLETED recovery",
                shadowOf(notificationManager).allNotifications.isNotEmpty(),
            )

            // Case 2: USER_UNLOCKED recovery
            val unlockUuid = "92222222-2222-4222-8222-222222222222"
            val unlockOutboxId = seedInFlightSchedule(unlockUuid)
            notificationManager.cancelAll()
            coordinator.reconcileAll(ReconcileReason.USER_UNLOCKED, nowEpochMillis = now + 10_000L)

            val unlockRecovered = database.scheduledMessageLedgerDao().getMessageWithParts(unlockUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, unlockRecovered.message.state)
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_FAILED,
                smsProvider.smsRows[unlockOutboxId]?.getAsInteger(Telephony.Sms.TYPE),
            )
            assertTrue(
                "Expected failure alert notification after USER_UNLOCKED recovery",
                shadowOf(notificationManager).allNotifications.isNotEmpty(),
            )

            // Case 3: Stale timeout recovery on APP_STARTUP
            val staleUuid = "93333333-3333-4333-8333-333333333333"
            val staleOutboxId = seedInFlightSchedule(staleUuid)
            notificationManager.cancelAll()
            coordinator.reconcileAll(
                ReconcileReason.APP_STARTUP,
                nowEpochMillis = now + DirectBootScheduleCoordinator.RADIO_CALLBACK_GRACE_WINDOW_MILLIS + 1_000L,
            )

            val staleRecovered = database.scheduledMessageLedgerDao().getMessageWithParts(staleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, staleRecovered.message.state)
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_FAILED,
                smsProvider.smsRows[staleOutboxId]?.getAsInteger(Telephony.Sms.TYPE),
            )
            assertTrue(
                "Expected failure alert notification after stale timeout recovery",
                shadowOf(notificationManager).allNotifications.isNotEmpty(),
            )
        }

    @Test
    fun `scheduled SMS dispatch and retry fail cleanly without radio transmit when stored SIM is no longer active`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val now = 1_750_000_000_000L
            val activeSims =
                object : ActiveSimProvider {
                    var sims: List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 1,
                                simSlotIndex = 0,
                                carrierName = "Airtel",
                                displayName = "SIM 1",
                                isDefaultSms = true,
                            ),
                            ActiveSimSlot(
                                subscriptionId = 3,
                                simSlotIndex = 1,
                                carrierName = "Jio",
                                displayName = "SIM 2",
                            ),
                        )

                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> = sims

                    override fun getDefaultSmsSubscriptionId(): Int = 1
                }
            val radioDispatcher = createRadioDispatcher(ioDispatcher = testDispatcher, activeSimProvider = activeSims)
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!

            // Ambiguous dual-SIM with removed SIM subId=2 -> fails cleanly without radio transmission
            val dispatchUuid = "94444444-4444-4444-8444-444444444444"
            radioDispatcher.scheduleMessage(
                scheduleUuid = dispatchUuid,
                conversationId = 91L,
                recipientAddress = "+919820188888",
                recipientDisplayName = "Dev",
                bodyText = "SIM 2 message",
                subId = 2,
                simLabel = "SIM 2",
                scheduledForEpochMillis = now,
                nowEpochMillis = now,
            )
            notificationManager.cancelAll()
            smsRadioTransport.clearRecordedCalls()

            assertFalse(radioDispatcher.dispatchDueMessage(dispatchUuid, nowEpochMillis = now))
            assertEquals(0, smsRadioTransport.totalTransmissions)
            val failedDispatch = database.scheduledMessageLedgerDao().getMessageWithParts(dispatchUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, failedDispatch.message.state)
            assertEquals(ScheduledSmsRadioDispatcher.FAILURE_REASON_INACTIVE_SIM, failedDispatch.orderedParts.single().failureReason)
            assertTrue(shadowOf(notificationManager).allNotifications.isNotEmpty())

            // Retry with zero active SIMs -> fails cleanly without radio transmission
            activeSims.sims = emptyList()
            notificationManager.cancelAll()
            smsRadioTransport.clearRecordedCalls()
            assertEquals(0, radioDispatcher.retryFailedParts(dispatchUuid, nowEpochMillis = now + 5_000L))
            assertEquals(0, smsRadioTransport.totalTransmissions)
            val failedRetry = database.scheduledMessageLedgerDao().getMessageWithParts(dispatchUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, failedRetry.message.state)
            assertEquals(ScheduledSmsRadioDispatcher.FAILURE_REASON_INACTIVE_SIM, failedRetry.orderedParts.single().failureReason)
            assertTrue(shadowOf(notificationManager).allNotifications.isNotEmpty())
        }

    @Test
    fun `scheduled SMS dispatch and retry fall back to sole active default SIM when stored subId is stale`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val now = 1_750_100_000_000L
            val singleDefaultSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 10,
                                simSlotIndex = 0,
                                carrierName = "Airtel",
                                displayName = "SIM 1",
                                isDefaultSms = true,
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 10
                }
            val radioDispatcher = createRadioDispatcher(ioDispatcher = testDispatcher, activeSimProvider = singleDefaultSimProvider)

            val scheduleUuid = "95555555-5555-4555-8555-555555555555"
            radioDispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 92L,
                recipientAddress = "+919820199999",
                recipientDisplayName = "Neha",
                bodyText = "Restored backup message",
                subId = 2,
                simLabel = "SIM 2",
                scheduledForEpochMillis = now,
                nowEpochMillis = now,
            )
            smsRadioTransport.clearRecordedCalls()

            assertTrue(radioDispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
            assertEquals(1, smsRadioTransport.singlePartCalls.size)
            assertEquals(10, smsRadioTransport.singlePartCalls.single().subId)
            val dispatched = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            val outboxId = ContentUris.parseId(Uri.parse(dispatched.message.providerMessageUri!!))
            assertEquals(10, smsProvider.smsRows[outboxId]?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID))

            // Simulate radio send failure then retry -> retry also uses unambiguous fallback subId=10
            radioDispatcher.onSegmentRadioResult(
                scheduleUuid = scheduleUuid,
                partIndex = 0,
                resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                nowEpochMillis = now + 2_000L,
            )
            smsRadioTransport.clearRecordedCalls()
            assertEquals(1, radioDispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = now + 5_000L))
            assertEquals(1, smsRadioTransport.singlePartCalls.size)
            assertEquals(10, smsRadioTransport.singlePartCalls.single().subId)
            assertEquals(10, smsProvider.smsRows[outboxId]?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID))
        }

    @Test
    fun `scheduled SMS dispatch fails with inactive SIM when sole active SIM does not match default SMS subscription`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val now = 1_750_200_000_000L
            val nonDefaultSingleSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 10,
                                simSlotIndex = 0,
                                carrierName = "Airtel",
                                displayName = "SIM 1",
                                isDefaultSms = false,
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID
                }
            val radioDispatcher = createRadioDispatcher(ioDispatcher = testDispatcher, activeSimProvider = nonDefaultSingleSimProvider)

            val scheduleUuid = "96666666-6666-4666-8666-666666666666"
            radioDispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 93L,
                recipientAddress = "+919820177777",
                recipientDisplayName = "Rohan",
                bodyText = "Ambiguous default SIM message",
                subId = 2,
                simLabel = "SIM 2",
                scheduledForEpochMillis = now,
                nowEpochMillis = now,
            )
            smsRadioTransport.clearRecordedCalls()

            assertFalse(radioDispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
            assertEquals(0, smsRadioTransport.totalTransmissions)
            val failed = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, failed.message.state)
            assertEquals(ScheduledSmsRadioDispatcher.FAILURE_REASON_INACTIVE_SIM, failed.orderedParts.single().failureReason)
        }

    @Test
    fun `concurrent multipart radio callbacks serialize under message lock and fire SENT outcome once`() =
        runTest {
            val executor = Executors.newFixedThreadPool(4)
            val multiThreadDispatcher = executor.asCoroutineDispatcher()
            try {
                val now = 1_765_800_000_000L
                val scheduleUuid = "77777777-7777-4777-8777-777777777777"
                val dispatcher = createRadioDispatcher(ioDispatcher = multiThreadDispatcher)
                dispatcher.scheduleMessage(
                    scheduleUuid = scheduleUuid,
                    conversationId = 201L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Maa",
                    bodyText = buildThreePartHindiBody(),
                    subId = 1,
                    simLabel = "Airtel SIM 1",
                    scheduledForEpochMillis = now,
                    nowEpochMillis = now - 30_000L,
                )
                assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
                val refreshesBeforeCallbacks = inboxSorter.refreshCount

                val results =
                    listOf(0, 1, 2, 0, 2)
                        .map { partIndex ->
                            async(multiThreadDispatcher) {
                                dispatcher.onSegmentRadioResult(
                                    scheduleUuid = scheduleUuid,
                                    partIndex = partIndex,
                                    resultCode = Activity.RESULT_OK,
                                    nowEpochMillis = now + 1_000L + partIndex,
                                )
                            }
                        }.awaitAll()

                assertTrue(results.contains(ScheduledMessageState.SENT))
                val finalBundle = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
                assertEquals(ScheduledMessageState.SENT.name, finalBundle.message.state)
                assertTrue(finalBundle.orderedParts.all { it.state == ScheduledMessagePartState.SENT.name })
                assertEquals(
                    "Provider SENT refresh must fire strictly once across concurrent callbacks",
                    refreshesBeforeCallbacks + 1,
                    inboxSorter.refreshCount,
                )
            } finally {
                multiThreadDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `late non-OK radio broadcast on SENT part does not downgrade part or allow duplicate retry`() =
        runTest {
            val now = 1_765_800_000_000L
            val scheduleUuid = "88888888-8888-4888-8888-888888888888"
            val dispatcher = createRadioDispatcher()
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 202L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = buildThreePartHindiBody(),
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 30_000L,
            )
            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))

            // Parts 0 and 1 succeed, part 2 fails
            dispatcher.onSegmentRadioResult(scheduleUuid, 0, Activity.RESULT_OK, now + 100L)
            dispatcher.onSegmentRadioResult(scheduleUuid, 1, Activity.RESULT_OK, now + 200L)
            dispatcher.onSegmentRadioResult(scheduleUuid, 2, SmsManager.RESULT_ERROR_NO_SERVICE, now + 300L)

            // Late stale error broadcast arrives for already-SENT part 0
            val stateAfterLateError =
                dispatcher.onSegmentRadioResult(
                    scheduleUuid = scheduleUuid,
                    partIndex = 0,
                    resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    nowEpochMillis = now + 400L,
                )
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION, stateAfterLateError)

            val afterLateError = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            val part0 = afterLateError.orderedParts[0]
            assertEquals(ScheduledMessagePartState.SENT.name, part0.state)
            assertEquals(Activity.RESULT_OK, part0.radioResultCode)
            assertEquals(null, part0.failureReason)

            // Retry must transmit ONLY part 2, never re-sending already-SENT part 0
            smsRadioTransport.clearRecordedCalls()
            val retried = dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = now + 500L)
            assertEquals(1, retried)
            assertEquals(1, smsRadioTransport.singlePartCalls.size)
        }

    @Test
    fun `radio callback racing with cancel exits cleanly without deadlock`() =
        runTest {
            val executor = Executors.newFixedThreadPool(4)
            val multiThreadDispatcher = executor.asCoroutineDispatcher()
            try {
                val now = 1_765_800_000_000L
                val dispatcher = createRadioDispatcher(ioDispatcher = multiThreadDispatcher)
                val cancelUuid = "99999999-9999-4999-8999-999999999999"
                dispatcher.scheduleMessage(
                    scheduleUuid = cancelUuid,
                    conversationId = 203L,
                    recipientAddress = "+919820144121",
                    recipientDisplayName = "Rohan",
                    bodyText = "Cancel race message",
                    scheduledForEpochMillis = now,
                    nowEpochMillis = now - 30_000L,
                )
                assertTrue(dispatcher.dispatchDueMessage(cancelUuid, nowEpochMillis = now))
                val cancelDeferred =
                    async(multiThreadDispatcher) {
                        dispatcher.cancelScheduledMessage(cancelUuid, nowEpochMillis = now + 50L)
                    }
                val callbackDeferred =
                    async(multiThreadDispatcher) {
                        dispatcher.onSegmentRadioResult(cancelUuid, 0, Activity.RESULT_OK, now + 60L)
                    }
                cancelDeferred.await()
                callbackDeferred.await()
                assertEquals(null, database.scheduledMessageLedgerDao().getMessageWithParts(cancelUuid))
            } finally {
                multiThreadDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `late error callback racing with retry serializes cleanly without duplicate send`() =
        runTest {
            val executor = Executors.newFixedThreadPool(4)
            val multiThreadDispatcher = executor.asCoroutineDispatcher()
            try {
                val now = 1_765_800_000_000L
                val dispatcher = createRadioDispatcher(ioDispatcher = multiThreadDispatcher)
                val retryUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
                dispatcher.scheduleMessage(
                    scheduleUuid = retryUuid,
                    conversationId = 204L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Maa",
                    bodyText = buildThreePartHindiBody(),
                    scheduledForEpochMillis = now,
                    nowEpochMillis = now - 30_000L,
                )
                assertTrue(dispatcher.dispatchDueMessage(retryUuid, nowEpochMillis = now))
                dispatcher.onSegmentRadioResult(retryUuid, 0, Activity.RESULT_OK, now + 100L)
                dispatcher.onSegmentRadioResult(retryUuid, 1, Activity.RESULT_OK, now + 200L)
                dispatcher.onSegmentRadioResult(retryUuid, 2, SmsManager.RESULT_ERROR_NO_SERVICE, now + 300L)
                smsRadioTransport.clearRecordedCalls()

                val retryCall =
                    async(multiThreadDispatcher) {
                        dispatcher.retryFailedParts(retryUuid, nowEpochMillis = now + 400L)
                    }
                val lateErrorCall =
                    async(multiThreadDispatcher) {
                        dispatcher.onSegmentRadioResult(
                            scheduleUuid = retryUuid,
                            partIndex = 0,
                            resultCode = SmsManager.RESULT_ERROR_RADIO_OFF,
                            nowEpochMillis = now + 400L,
                        )
                    }
                assertEquals(1, retryCall.await())
                lateErrorCall.await()
                val afterRace = database.scheduledMessageLedgerDao().getMessageWithParts(retryUuid)!!
                assertEquals(ScheduledMessagePartState.SENT.name, afterRace.orderedParts[0].state)
                assertEquals(1, smsRadioTransport.singlePartCalls.size)
            } finally {
                multiThreadDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `full-message multipart retry after dispatch failure dispatches via sendMultipart with delivery intents`() =
        runTest {
            val now = 1_765_810_000_000L
            val scheduleUuid = "bbbbbbbb-1111-4111-8111-111111111111"
            val threePartBody = buildThreePartHindiBody()
            val expectedSegments = SmsSegmentSplitter.split(threePartBody)
            assertEquals(3, expectedSegments.size)

            val dispatcher =
                createRadioDispatcher(
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = true),
                )
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 301L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = threePartBody,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 30_000L,
            )
            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
            expectedSegments.indices.forEach { partIndex ->
                dispatcher.onSegmentRadioResult(
                    scheduleUuid = scheduleUuid,
                    partIndex = partIndex,
                    resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                    nowEpochMillis = now + 1_000L + partIndex * 100L,
                )
            }

            smsRadioTransport.clearRecordedCalls()
            val retriedCount = dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = now + 30_000L)

            assertEquals(3, retriedCount)
            assertEquals(1, smsRadioTransport.multipartCalls.size)
            assertEquals(0, smsRadioTransport.singlePartCalls.size)
            val call = smsRadioTransport.multipartCalls.single()
            assertEquals(expectedSegments.map { it.text }, call.parts)
            assertEquals(
                expectedSegments.indices.map { PendingIntentRequestCodes.forSmsSegment(scheduleUuid, it) },
                call.sentIntents.map { shadowOf(it).requestCode },
            )
            val deliveryIntents = requireNotNull(call.deliveryIntents)
            assertEquals(3, deliveryIntents.size)
            deliveryIntents.forEachIndexed { retryIndex, pendingIntent ->
                val savedIntent = shadowOf(requireNotNull(pendingIntent)).savedIntent
                assertEquals(retryIndex, savedIntent.getIntExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, -1))
                assertEquals(3, savedIntent.getIntExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, -1))
            }

            expectedSegments.indices.forEach { partIndex ->
                dispatcher.onSegmentRadioResult(scheduleUuid, partIndex, Activity.RESULT_OK, now + 31_000L + partIndex)
            }
            val finalBundle = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, finalBundle.message.state)
            assertTrue(finalBundle.orderedParts.all { it.state == ScheduledMessagePartState.SENT.name })
        }

    @Test
    fun `restored past-due multipart retry dispatches via sendMultipart with null deliveryIntents when disabled`() =
        runTest {
            val now = 1_765_820_000_000L
            val scheduleUuid = "bbbbbbbb-2222-4222-8222-222222222222"
            val threePartBody = buildThreePartHindiBody()
            val expectedSegments = SmsSegmentSplitter.split(threePartBody)
            assertEquals(3, expectedSegments.size)

            val dispatcher = createRadioDispatcher()
            val coordinator = createCoordinator(dispatcher)
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 302L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = threePartBody,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now - 60_000L,
                nowEpochMillis = now - 120_000L,
            )

            coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED, nowEpochMillis = now)
            val held = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, held.message.state)
            assertTrue(held.orderedParts.all { it.state == ScheduledMessagePartState.FAILED.name })

            smsRadioTransport.clearRecordedCalls()
            val retriedCount = dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = now + 5_000L)

            assertEquals(3, retriedCount)
            assertEquals(1, smsRadioTransport.multipartCalls.size)
            assertEquals(0, smsRadioTransport.singlePartCalls.size)
            val call = smsRadioTransport.multipartCalls.single()
            assertEquals(expectedSegments.map { it.text }, call.parts)
            assertEquals(
                expectedSegments.indices.map { PendingIntentRequestCodes.forSmsSegment(scheduleUuid, it) },
                call.sentIntents.map { shadowOf(it).requestCode },
            )
            assertNull(call.deliveryIntents)
        }

    @Test
    fun `immediate sendMultipart failure on full-message retry rolls back all parts to FAILED and returns 0`() =
        runTest {
            val now = 1_765_830_000_000L
            val scheduleUuid = "bbbbbbbb-3333-4333-8333-333333333333"
            val threePartBody = buildThreePartHindiBody()
            val expectedSegments = SmsSegmentSplitter.split(threePartBody)
            assertEquals(3, expectedSegments.size)

            val dispatcher = createRadioDispatcher()
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 303L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = threePartBody,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 30_000L,
            )
            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
            expectedSegments.indices.forEach { partIndex ->
                dispatcher.onSegmentRadioResult(
                    scheduleUuid = scheduleUuid,
                    partIndex = partIndex,
                    resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                    nowEpochMillis = now + 1_000L + partIndex * 100L,
                )
            }

            smsRadioTransport.clearRecordedCalls()
            smsRadioTransport.nextMultipartFailure = IllegalStateException("radio transport unavailable")
            val retriedCount = dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = now + 10_000L)

            assertEquals(0, retriedCount)
            assertEquals(0, smsRadioTransport.multipartCalls.size)
            assertEquals(0, smsRadioTransport.singlePartCalls.size)
            val rolledBack = database.scheduledMessageLedgerDao().getMessageWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, rolledBack.message.state)
            rolledBack.orderedParts.forEach { part ->
                assertEquals(ScheduledMessagePartState.FAILED.name, part.state)
                assertEquals(SmsManager.RESULT_ERROR_GENERIC_FAILURE, part.radioResultCode)
                assertNotNull(part.failureReason)
            }
        }

    @Test
    fun `partial failure with multiple non-contiguous failed segments retries via sendSinglePart without concatenation`() =
        runTest {
            val now = 1_765_840_000_000L
            val scheduleUuid = "bbbbbbbb-4444-4444-8444-444444444444"
            val threePartBody = buildThreePartHindiBody()
            val expectedSegments = SmsSegmentSplitter.split(threePartBody)
            assertEquals(3, expectedSegments.size)

            val dispatcher =
                createRadioDispatcher(
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = true),
                )
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 304L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = threePartBody,
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now,
                nowEpochMillis = now - 30_000L,
            )
            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = now))
            dispatcher.onSegmentRadioResult(scheduleUuid, 0, SmsManager.RESULT_ERROR_NO_SERVICE, now + 100L)
            dispatcher.onSegmentRadioResult(scheduleUuid, 1, Activity.RESULT_OK, now + 200L)
            dispatcher.onSegmentRadioResult(scheduleUuid, 2, SmsManager.RESULT_ERROR_NO_SERVICE, now + 300L)

            smsRadioTransport.clearRecordedCalls()
            val retriedCount = dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = now + 5_000L)

            assertEquals(2, retriedCount)
            assertEquals(0, smsRadioTransport.multipartCalls.size)
            assertEquals(2, smsRadioTransport.singlePartCalls.size)
            assertEquals(listOf(expectedSegments[0].text, expectedSegments[2].text), smsRadioTransport.singlePartCalls.map { it.partText })
            assertEquals(
                listOf(
                    PendingIntentRequestCodes.forSmsSegment(scheduleUuid, 0),
                    PendingIntentRequestCodes.forSmsSegment(scheduleUuid, 2),
                ),
                smsRadioTransport.singlePartCalls.map { shadowOf(it.sentIntent).requestCode },
            )
            smsRadioTransport.singlePartCalls.forEachIndexed { retryIndex, call ->
                val savedIntent = shadowOf(requireNotNull(call.deliveryIntent)).savedIntent
                assertEquals(retryIndex, savedIntent.getIntExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, -1))
                assertEquals(2, savedIntent.getIntExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, -1))
            }
        }

    private fun createRadioDispatcher(
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        activeSimProvider: ActiveSimProvider? = null,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
    ): ScheduledSmsRadioDispatcher {
        lateinit var dispatcher: ScheduledSmsRadioDispatcher
        lateinit var coordinator: DirectBootScheduleCoordinator
        dispatcher =
            if (activeSimProvider != null) {
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport = smsRadioTransport,
                    providerStore = providerStore,
                    smsRoleController = smsRoleController,
                    coordinatorProvider = Provider { coordinator },
                    preferenceReader = preferenceReader,
                    activeSimProvider = activeSimProvider,
                    ioDispatcher = ioDispatcher,
                )
            } else {
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport = smsRadioTransport,
                    providerStore = providerStore,
                    smsRoleController = smsRoleController,
                    coordinatorProvider = Provider { coordinator },
                    preferenceReader = preferenceReader,
                    ioDispatcher = ioDispatcher,
                )
            }
        coordinator = createCoordinator(dispatcher, ioDispatcher = ioDispatcher)
        return dispatcher
    }

    private fun createCoordinator(
        radioDispatcher: ScheduledSmsRadioDispatcher,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = fallbackWorkScheduler,
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { radioDispatcher },
            ioDispatcher = ioDispatcher,
        )

    private fun buildThreePartHindiBody(): String =
        // UCS-2 multi-part threshold is >70 chars (67 chars per segment -> 160 chars = 3 segments: 67 + 67 + 26)
        "नमस्ते माँ, मैं सुबह ६ बजे शताब्दी एक्सप्रेस से मुंबई सेंट्रल पहुँच रहा हूँ। " +
            "कृपया चिंता मत करना, स्टेशन पहुँचते ही मैं तुरंत फोन करूँगा और घर आ जाऊँगा। प्रणाम!"

    private class MutableExactAlarmCapability(
        var allowed: Boolean,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = allowed

        override fun createRequestExactAlarmIntent(): Intent = Intent()
    }

    private class MutableUserUnlockedChecker(
        var unlocked: Boolean,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean = unlocked
    }

    private class MutableSmsRoleController(
        var roleHeld: Boolean,
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class CountingBackgroundInboxSorter : BackgroundInboxSorter {
        var refreshCount: Int = 0
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() {
            refreshCount++
        }

        override fun refreshInboxIfAuthorized() {
            refreshCount++
        }
    }

    private class RecordingFallbackWorkScheduler : FallbackWorkScheduler {
        val scheduledDelaysByKey = linkedMapOf<String, Long>()

        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) {
            scheduledDelaysByKey[uniqueKey] = delayMillis
        }

        override fun cancelInexactFallbackWork(uniqueKey: String) {
            scheduledDelaysByKey.remove(uniqueKey)
        }
    }

    private class RecordingSmsRadioTransport : SmsRadioTransport {
        data class MultipartCall(
            val subId: Int?,
            val destinationAddress: String,
            val parts: List<String>,
            val sentIntents: List<PendingIntent>,
            val deliveryIntents: List<PendingIntent?>? = null,
        )

        data class SinglePartCall(
            val subId: Int?,
            val destinationAddress: String,
            val partText: String,
            val sentIntent: PendingIntent,
            val deliveryIntent: PendingIntent? = null,
        )

        val multipartCalls = mutableListOf<MultipartCall>()
        val singlePartCalls = mutableListOf<SinglePartCall>()
        var lastMultipartPendingIntents: List<PendingIntent> = emptyList()
        var nextMultipartFailure: Throwable? = null

        val totalTransmissions: Int
            get() = multipartCalls.size + singlePartCalls.size

        fun clearRecordedCalls() {
            multipartCalls.clear()
            singlePartCalls.clear()
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
        ) {
            sendMultipart(
                subId = subId,
                recipientAddress = recipientAddress,
                parts = parts,
                sentIntents = sentIntents,
                deliveryIntents = null,
            )
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
            deliveryIntents: List<PendingIntent?>?,
        ) {
            nextMultipartFailure?.let { failure ->
                nextMultipartFailure = null
                throw failure
            }
            lastMultipartPendingIntents = sentIntents.toList()
            multipartCalls +=
                MultipartCall(
                    subId = subId,
                    destinationAddress = recipientAddress,
                    parts = parts.toList(),
                    sentIntents = sentIntents.toList(),
                    deliveryIntents = deliveryIntents?.toList(),
                )
        }

        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
        ) {
            sendSinglePart(
                subId = subId,
                recipientAddress = recipientAddress,
                text = text,
                sentIntent = sentIntent,
                deliveryIntent = null,
            )
        }

        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
            deliveryIntent: PendingIntent?,
        ) {
            singlePartCalls += SinglePartCall(subId, recipientAddress, text, sentIntent, deliveryIntent)
        }
    }

    class RecordingSmsContentProvider : ContentProvider() {
        private var nextId = 1L
        val smsRows = LinkedHashMap<Long, ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val row =
                ContentValues(values ?: ContentValues()).apply {
                    put(Telephony.Sms._ID, id)
                }
            smsRows[id] = row
            return ContentUris.withAppendedId(uri, id)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = smsRows[id] ?: return 0
            values?.let { existing.putAll(it) }
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(Telephony.Sms._ID))

        override fun getType(uri: Uri): String? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
