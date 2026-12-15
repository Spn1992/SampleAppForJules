package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduledSmsRadioDispatcherEditTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "edit_schedule_test.db").apply { delete() }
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
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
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
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val providerStore = TelephonySmsProviderStore(context, inboxSorter)
        val smsRadioTransport =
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

        lateinit var coordinator: DirectBootScheduleCoordinator
        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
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
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `updateScheduledMessage updates SCHEDULED time, text, SIM, parts, and DirectBootTriggerIndexStore without duplicates`() =
        runTest {
            val now = 1_750_000_000_000L
            val originalTime = now + 3_600_000L
            val updatedTime = now + 7_200_000L
            val uuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 10L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Rohan Sharma",
                bodyText = "Short original text",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = originalTime,
                nowEpochMillis = now,
            )

            val updatedBody = "A".repeat(200)
            val updated =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = uuid,
                    scheduledForEpochMillis = updatedTime,
                    bodyText = updatedBody,
                    subId = 2,
                    updateSubId = true,
                    simLabel = "Jio SIM 2",
                    nowEpochMillis = now,
                )

            assertNotNull(updated)
            val dao = database.scheduledMessageLedgerDao()
            assertEquals(1, dao.getAllWithParts().size)

            val stored = dao.getWithParts(uuid)
            assertNotNull(stored)
            assertEquals(updatedTime, stored?.message?.scheduledForEpochMillis)
            assertEquals(updatedBody, stored?.message?.bodyText)
            assertEquals(2, stored?.message?.subId)
            assertEquals("Jio SIM 2", stored?.message?.simLabel)

            val parts = stored!!.orderedParts
            assertEquals(2, parts.size)
            assertTrue(parts.all { it.state == ScheduledMessagePartState.QUEUED.name })

            val triggerEntry = directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == uuid }
            assertNotNull(triggerEntry)
            assertEquals(updatedTime, triggerEntry?.triggerEpochMillis)
        }

    @Test
    fun `updateScheduledMessage rejects past timestamps without modifying stored entry`() =
        runTest {
            val now = 1_750_000_000_000L
            val originalTime = now + 3_600_000L
            val uuid = "bbbbbbbb-bbbb-4ccc-8ddd-eeeeeeeeeeee"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 11L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Rohan Sharma",
                bodyText = "Keep me unchanged",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = originalTime,
                nowEpochMillis = now,
            )

            val result =
                runCatching {
                    dispatcher.updateScheduledMessage(
                        scheduleUuid = uuid,
                        scheduledForEpochMillis = now - 60_000L,
                        bodyText = "Should fail",
                        nowEpochMillis = now,
                    )
                }
            assertTrue("Past timestamp must be rejected", result.isFailure)
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)

            val stored = database.scheduledMessageLedgerDao().getWithParts(uuid)?.message
            assertEquals(originalTime, stored?.scheduledForEpochMillis)
            assertEquals("Keep me unchanged", stored?.bodyText)
        }

    @Test
    @Suppress("LongMethod")
    fun `updateScheduledMessage on NEEDS_ATTENTION preserves SENT parts and never re-queues them`() =
        runTest {
            val now = 1_750_000_000_000L
            val originalTime = now + 3_600_000L
            val rescheduledTime = now + 9_000_000L
            val uuid = "cccccccc-bbbb-4ccc-8ddd-eeeeeeeeeeee"

            val dao = database.scheduledMessageLedgerDao()
            val hindiThreePart =
                "नमस्ते माँ, मैं सुबह ६ बजे शताब्दी एक्सप्रेस से मुंबई सेंट्रल पहुँच रहा हूँ। " +
                    "कृपया चिंता मत करना, स्टेशन पहुँचते ही मैं तुरंत फोन करूँगा और घर आ जाऊँगा। प्रणाम!"

            val scheduled =
                dispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 12L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Maa",
                    bodyText = hindiThreePart,
                    subId = 1,
                    simLabel = "Airtel SIM 1",
                    scheduledForEpochMillis = originalTime,
                    nowEpochMillis = now,
                )

            val initialParts = scheduled.orderedParts
            assertEquals(3, initialParts.size)
            val sentAt = now - 5_000L
            val modifiedParts =
                listOf(
                    initialParts[0].copy(
                        state = ScheduledMessagePartState.SENT.name,
                        completedAtEpochMillis = sentAt,
                        attemptCount = 1,
                    ),
                    initialParts[1].copy(
                        state = ScheduledMessagePartState.SENT.name,
                        completedAtEpochMillis = sentAt,
                        attemptCount = 1,
                    ),
                    initialParts[2].copy(
                        state = ScheduledMessagePartState.FAILED.name,
                        failureReason = "No mobile service",
                        attemptCount = 1,
                    ),
                )
            dao.insertScheduledMessageWithParts(
                scheduled.message.copy(
                    state = ScheduledMessageState.NEEDS_ATTENTION.name,
                    updatedAtEpochMillis = now,
                ),
                modifiedParts,
            )

            val updated =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = uuid,
                    scheduledForEpochMillis = rescheduledTime,
                    bodyText = "Attempted text edit that must be ignored when SENT parts exist",
                    subId = 2,
                    updateSubId = true,
                    simLabel = "Jio SIM 2",
                    nowEpochMillis = now,
                )
            assertNotNull(updated)

            val afterEdit = dao.getWithParts(uuid)!!
            assertEquals(rescheduledTime, afterEdit.message.scheduledForEpochMillis)
            assertEquals(2, afterEdit.message.subId)
            assertEquals(
                "Body text must stay immutable once any part is SENT",
                hindiThreePart,
                afterEdit.message.bodyText,
            )

            val partsAfterEdit = afterEdit.orderedParts
            assertEquals(3, partsAfterEdit.size)
            assertEquals(ScheduledMessagePartState.SENT.name, partsAfterEdit[0].state)
            assertEquals(sentAt, partsAfterEdit[0].completedAtEpochMillis)
            assertEquals(ScheduledMessagePartState.SENT.name, partsAfterEdit[1].state)
            assertEquals(sentAt, partsAfterEdit[1].completedAtEpochMillis)
            assertEquals(ScheduledMessagePartState.QUEUED.name, partsAfterEdit[2].state)

            val triggerEntry = directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == uuid }
            assertNotNull(triggerEntry)
            assertEquals(rescheduledTime, triggerEntry?.triggerEpochMillis)
        }
}
