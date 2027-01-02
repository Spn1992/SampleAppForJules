package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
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
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1438DispatcherRecurrenceAndVaultTriggerHelperTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var vaultAuth: VaultAuthSessionManager
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "wave_n1438_dispatcher_${UUID.randomUUID()}.db").apply { delete() }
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
        vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        dispatcher = TestFixtures.buildDispatcher(context, database, directBootIndexStore, vaultAuth)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun scheduleMessageAndMms_normalizeRecurrenceAndValidateEndConditions() =
        runTest {
            val now = 1_800_000_000_000L
            val due = now + 3_600_000L
            val smsUuid = "44444444-4444-4444-8444-444444444401"
            val mmsUuid = "44444444-4444-4444-8444-444444444402"

            val sms =
                dispatcher.scheduleMessage(
                    scheduleUuid = smsUuid.uppercase(),
                    conversationId = 10L,
                    recipientAddress = "+15550101001",
                    recipientDisplayName = "SMS User",
                    bodyText = "Recurring SMS",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    recurrenceRule = " freq=daily;interval=1 ",
                    recurrenceEndEpochMillis = due,
                    recurrenceMaxOccurrences = 0,
                )
            assertEquals(smsUuid, sms.message.scheduleUuid)
            assertEquals(ReminderRecurrenceCalculator.RULE_DAILY, sms.message.recurrenceRule)
            assertNull(sms.message.recurrenceEndEpochMillis)
            assertNull(sms.message.recurrenceMaxOccurrences)
            assertEquals(0, sms.message.recurrenceCompletedCount)

            val mms =
                dispatcher.scheduleMmsMessage(
                    scheduleUuid = mmsUuid.uppercase(),
                    conversationId = 11L,
                    recipientAddresses = listOf(" +15550101002 "),
                    recipientDisplayName = "MMS User",
                    bodyText = "Recurring MMS",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    recurrenceRule = " freq=weekly;interval=1 ",
                    recurrenceEndEpochMillis = due + 86_400_000L,
                    recurrenceMaxOccurrences = 3,
                )
            assertEquals(mmsUuid, mms.message.scheduleUuid)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, mms.message.recurrenceRule)
            assertEquals(due + 86_400_000L, mms.message.recurrenceEndEpochMillis)
            assertEquals(3, mms.message.recurrenceMaxOccurrences)
            assertEquals(0, mms.message.recurrenceCompletedCount)
        }

    @Test
    fun scheduleMmsMessage_validatesRecipientsBeforeUuidParsing() =
        runTest {
            val now = 1_800_000_000_000L
            val error =
                runCatching {
                    dispatcher.scheduleMmsMessage(
                        scheduleUuid = "not-a-valid-uuid",
                        conversationId = 12L,
                        recipientAddresses = listOf("   ", ""),
                        recipientDisplayName = "Empty",
                        bodyText = "Hello",
                        scheduledForEpochMillis = now + 3_600_000L,
                        nowEpochMillis = now,
                    )
                }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertEquals("At least one recipient is required to schedule MMS.", error?.message)
        }

    @Test
    fun scheduleMmsMessage_forVaultedConversationSuppressesDirectBootTrigger() =
        runTest {
            val now = 1_800_000_000_000L
            val due = now + 3_600_000L
            val mmsUuid = "44444444-4444-4444-8444-444444444403"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )

            val result =
                dispatcher.scheduleMmsMessage(
                    scheduleUuid = mmsUuid,
                    conversationId = 42L,
                    recipientAddresses = listOf("+15550100123"),
                    recipientDisplayName = "Vaulted MMS",
                    bodyText = "Private MMS",
                    mmsSubject = "Secret",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                )

            assertEquals(ScheduledMessageState.SCHEDULED.name, result.message.state)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
        }

    @Test
    fun updateScheduledMessage_onPausedScheduleKeepsPausedAndDoesNotArmTrigger() =
        runTest {
            val now = 1_800_000_000_000L
            val due = now + 3_600_000L
            val uuid = "44444444-4444-4444-8444-444444444404"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 20L,
                recipientAddress = "+15550102004",
                recipientDisplayName = "Paused Contact",
                bodyText = "Initial body",
                scheduledForEpochMillis = due,
                nowEpochMillis = now,
            )
            dispatcher.pauseScheduledMessage(uuid, nowEpochMillis = now + 1_000L)
            assertFalse(directBootIndexStore.readEntries().any { it.scheduleUuid == uuid })

            val updated =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = uuid,
                    scheduledForEpochMillis = due + 7_200_000L,
                    bodyText = "Edited while paused",
                    nowEpochMillis = now + 2_000L,
                )

            assertNotNull(updated)
            assertEquals(ScheduledMessageState.PAUSED.name, updated!!.message.state)
            assertEquals("Edited while paused", updated.message.bodyText)
            assertFalse(directBootIndexStore.readEntries().any { it.scheduleUuid == uuid })
        }

    @Test
    fun skipNextRecurringOccurrence_onPausedScheduleAdvancesTimeWithoutArmingTrigger() =
        runTest {
            val now = 1_800_000_000_000L
            val due = now + 3_600_000L
            val uuid = "44444444-4444-4444-8444-444444444405"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 21L,
                recipientAddress = "+15550102005",
                recipientDisplayName = "Paused Recurring",
                bodyText = "Daily check-in",
                scheduledForEpochMillis = due,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )
            dispatcher.pauseScheduledMessage(uuid, nowEpochMillis = now + 1_000L)

            val skipped = dispatcher.skipNextRecurringOccurrence(uuid, nowEpochMillis = now + 2_000L)

            assertNotNull(skipped)
            assertEquals(ScheduledMessageState.PAUSED.name, skipped!!.message.state)
            assertTrue(skipped.message.scheduledForEpochMillis > due)
            assertFalse(
                directBootIndexStore
                    .readEntries()
                    .any { it.itemType == DirectBootItemType.SCHEDULED_SMS && it.scheduleUuid == uuid },
            )
        }

    @Test
    fun skipAndResume_onVaultedRecurringScheduleSuppressDirectBootTrigger() =
        runTest {
            val now = 1_800_000_000_000L
            val due = now + 3_600_000L
            val uuid = "44444444-4444-4444-8444-444444444406"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 43L, normalizedAddressKey = "+15550100124", lockedAtMillis = now),
            )
            vaultAuth.unlockVaultWithBiometricSuccess()

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 43L,
                recipientAddress = "+15550100124",
                recipientDisplayName = "Vaulted Recurring",
                bodyText = "Private daily ping",
                scheduledForEpochMillis = due,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )
            assertTrue(directBootIndexStore.readEntries().isEmpty())

            val skipped = dispatcher.skipNextRecurringOccurrence(uuid, nowEpochMillis = now + 1_000L)
            assertNotNull(skipped)
            assertTrue(skipped!!.message.scheduledForEpochMillis > due)
            assertTrue(directBootIndexStore.readEntries().isEmpty())

            dispatcher.pauseScheduledMessage(uuid, nowEpochMillis = now + 2_000L)
            val resumed = dispatcher.resumeScheduledMessage(uuid, nowEpochMillis = now + 3_000L)
            assertNotNull(resumed)
            assertEquals(ScheduledMessageState.SCHEDULED.name, resumed!!.message.state)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
        }

    private object TestFixtures {
        fun buildDispatcher(
            context: Context,
            database: PrivateSmsDatabase,
            directBootIndexStore: DirectBootTriggerIndexStore,
            vaultAuthSessionManager: VaultAuthSessionManager,
        ): ScheduledSmsRadioDispatcher {
            val exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                }
            val notificationHelper = ScheduleNotificationHelper(context)
            lateinit var coordinator: DirectBootScheduleCoordinator
            val dispatcher =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport = createNoOpTransport(),
                    providerStore = TelephonySmsProviderStore(context, createNoOpInboxSorter()),
                    smsRoleController = createGrantedRoleController(context),
                    coordinatorProvider = Provider { coordinator },
                    ioDispatcher = Dispatchers.Unconfined,
                    vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
                    vaultAuthSessionManager = vaultAuthSessionManager,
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
                    reminderDaoProvider = Provider { database.reminderScheduleDao() },
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    radioDispatcherProvider = Provider { dispatcher },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            return dispatcher
        }

        private fun createGrantedRoleController(context: Context): SmsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }

        private fun createNoOpInboxSorter(): BackgroundInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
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
    }
}
