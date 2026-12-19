package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneOffset
import java.util.Locale
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveR2SchedulerLocalizationTest {
    @Test
    fun formatScheduledDateTime_usesDefaultLocaleDynamically() {
        val originalLocale = Locale.getDefault()
        try {
            val epochMillis = 1_736_947_800_000L // Jan 15, 2025 13:30 UTC
            Locale.setDefault(Locale.US)
            val usDateTime = TelephonyTimeFormatters.formatDateTime(epochMillis, zoneId = ZoneOffset.UTC)
            val usTimeOnly = TelephonyTimeFormatters.formatTimeOnly(epochMillis, zoneId = ZoneOffset.UTC)

            Locale.setDefault(Locale.FRANCE)
            val frDateTime = TelephonyTimeFormatters.formatDateTime(epochMillis, zoneId = ZoneOffset.UTC)

            assertEquals("Jan 15, 1:30 PM", usDateTime)
            assertEquals("1:30 PM", usTimeOnly)
            assertNotEquals("Scheduled date-time formatter must respect Locale.getDefault()", usDateTime, frDateTime)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun schedulerContentDescriptionPairFormat_formatsLocalizedPair() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val formatted =
            context.getString(
                R.string.scheduler_content_description_pair_format,
                context.getString(R.string.scheduler_sheet_edit_title),
                context.getString(R.string.scheduler_sheet_edit_subtitle),
            )
        assertEquals(
            "Edit message & time. Update text or reschedule without duplicating sent parts",
            formatted,
        )
    }

    @Test
    fun schedulerViewModel_onEditScheduledMessage_transliteratesWhenSimpleCharactersEnabled() =
        runBlocking {
            val harness = createSchedulerEditHarness()
            try {
                val now = 1_750_000_000_000L
                val uuid = "77777777-7777-4777-8777-777777777777"
                harness.database.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED,
                        metadataValue = "true",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                harness.dispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 20L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Rohan",
                    bodyText = "Initial scheduled text",
                    scheduledForEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                )

                val editedRaw = "G".repeat(66) + "😊…"
                harness.viewModel.onEditScheduledMessage(
                    scheduleUuid = uuid,
                    scheduledForEpochMillis = now + 7_200_000L,
                    bodyText = editedRaw,
                    nowEpochMillis = now,
                )
                shadowOf(Looper.getMainLooper()).idle()

                val stored = harness.database.scheduledMessageLedgerDao().getWithParts(uuid)
                assertNotNull(stored)
                val expectedBody = "G".repeat(66) + "😊..."
                assertEquals(expectedBody, stored!!.message.bodyText)
                assertEquals(2, stored.orderedParts.size)
                assertTrue(stored.orderedParts.all { stored.slicePartText(it).length <= 67 })
            } finally {
                harness.close()
            }
        }

    private data class SchedulerEditHarness(
        val database: PrivateSmsDatabase,
        val dbFile: File,
        val dispatcher: ScheduledSmsRadioDispatcher,
        val viewModel: SchedulerViewModel,
    ) {
        fun close() {
            database.close()
            dbFile.delete()
        }
    }

    private fun createSchedulerEditHarness(): SchedulerEditHarness {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }
        val dbFile = File(context.cacheDir, "scheduler_vm_transliterate_test.db").apply { delete() }
        val database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        val directBootIndexStore = createTestDirectBootIndexStore(context)
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = fakeRadioTransport(),
                providerStore = TelephonySmsProviderStore(context, fakeInboxSorter()),
                smsRoleController = fakeSmsRoleController(context),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                preferenceReader =
                    TelephonyMetadataPreferenceReader(
                        context = context,
                        appMetadataDao = database.appMetadataDao(),
                    ),
            )
        coordinator = createCoordinator(context, directBootIndexStore, exactAlarmCapability, database, dispatcher)
        val viewModel =
            SchedulerViewModel(
                ledgerDao = database.scheduledMessageLedgerDao(),
                coordinator = coordinator,
                radioDispatcher = dispatcher,
                exactAlarmCapability = exactAlarmCapability,
                appContext = context,
                dispatcherProvider =
                    object : DispatcherProvider {
                        override val io: CoroutineDispatcher = Dispatchers.Unconfined
                        override val default: CoroutineDispatcher = Dispatchers.Unconfined
                        override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                    },
            )
        return SchedulerEditHarness(database, dbFile, dispatcher, viewModel)
    }

    private fun createTestDirectBootIndexStore(context: Context): DirectBootTriggerIndexStore {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return DirectBootTriggerIndexStore(
            context = context,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    }

    private fun createCoordinator(
        context: Context,
        directBootIndexStore: DirectBootTriggerIndexStore,
        exactAlarmCapability: ExactAlarmCapability,
        database: PrivateSmsDatabase,
        dispatcher: ScheduledSmsRadioDispatcher,
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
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
            radioDispatcherProvider = Provider { dispatcher },
            ioDispatcher = Dispatchers.Unconfined,
        )

    private fun fakeSmsRoleController(context: Context): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun fakeInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    private fun fakeRadioTransport(): SmsRadioTransport =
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
