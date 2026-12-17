package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduledSmsDeliveryReportToggleTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var smsProvider: StatusTrackingSmsProvider
    private lateinit var providerStore: TelephonySmsProviderStore
    private lateinit var smsRoleController: SmsRoleController
    private lateinit var transport: CapturingRadioTransport

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_SMS,
        )
        context = app
        smsProvider = Robolectric.setupContentProvider(StatusTrackingSmsProvider::class.java, "sms")
        smsProvider.clear()
        providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter())
        smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }

        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "scheduled_delivery_toggle_test.db").apply { delete() }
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
        transport = CapturingRadioTransport()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `dispatchDueMessage single-part writes STATUS_NONE and null deliveryIntent when toggle disabled`() =
        runTest {
            val now = 1_750_000_000_000L
            val uuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 1L,
                recipientAddress = "+919820100001",
                recipientDisplayName = "Aarav",
                bodyText = "Scheduled single part disabled",
                subId = 1,
                scheduledForEpochMillis = now + 60_000L,
                nowEpochMillis = now,
            )

            assertTrue(dispatcher.dispatchDueMessage(uuid, nowEpochMillis = now + 60_000L))

            val row = smsProvider.rows.values.single()
            assertEquals(Telephony.Sms.STATUS_NONE, row.status)
            assertEquals(1, transport.singlePartCalls.size)
            assertNull(transport.singlePartCalls.single().deliveryIntent)
        }

    @Test
    fun `dispatchDueMessage single-part writes STATUS_PENDING, wires SmsDeliveryStatusReceiver, and transitions to STATUS_COMPLETE`() =
        runTest {
            setDeliveryReportsEnabled(true)
            val now = 1_750_000_000_000L
            val uuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 2L,
                recipientAddress = "+919820100002",
                recipientDisplayName = "Diya",
                bodyText = "Scheduled single part enabled",
                subId = 1,
                scheduledForEpochMillis = now + 60_000L,
                nowEpochMillis = now,
            )

            assertTrue(dispatcher.dispatchDueMessage(uuid, nowEpochMillis = now + 60_000L))

            val smsId = smsProvider.rows.keys.single()
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[smsId]?.status)

            val call = transport.singlePartCalls.single()
            val deliveryPendingIntent = call.deliveryIntent
            assertNotNull(deliveryPendingIntent)
            val sentShadow = shadowOf(call.sentIntent)
            val deliveryShadow = shadowOf(deliveryPendingIntent!!)
            assertNotEquals(sentShadow.requestCode, deliveryShadow.requestCode)
            assertEquals(SmsDeliveryStatusReceiver::class.java.name, deliveryShadow.savedIntent.component?.className)
            assertEquals(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, smsId), deliveryShadow.savedIntent.data)

            val outboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = NoOpGateway(),
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = providerStore,
                    smsRoleController = smsRoleController,
                )
            val receiver =
                SmsDeliveryStatusReceiver(
                    accessGuardOverride = accessGuard(),
                    outboundHandlerOverride = outboundHandler,
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            deliverBroadcast(receiver, deliveryShadow.savedIntent, Activity.RESULT_OK)
            assertEquals(Telephony.Sms.STATUS_COMPLETE, smsProvider.rows[smsId]?.status)
        }

    @Test
    fun `dispatchDueMessage multipart and retryFailedParts omit delivery intents when disabled`() =
        runTest {
            val now = 1_750_000_000_000L
            val longBody = "A".repeat(200)
            val disabledUuid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))
            dispatcher.scheduleMessage(
                scheduleUuid = disabledUuid,
                conversationId = 3L,
                recipientAddress = "+919820100003",
                recipientDisplayName = "Kabir",
                bodyText = longBody,
                subId = 1,
                scheduledForEpochMillis = now + 60_000L,
                nowEpochMillis = now,
            )
            assertTrue(dispatcher.dispatchDueMessage(disabledUuid, nowEpochMillis = now + 60_000L))
            val disabledSmsId = smsProvider.rows.keys.single()
            assertEquals(Telephony.Sms.STATUS_NONE, smsProvider.rows[disabledSmsId]?.status)
            assertEquals(1, transport.multipartCalls.size)
            assertNull(transport.multipartCalls.single().deliveryIntents)

            dispatcher.onSegmentRadioResult(disabledUuid, 0, Activity.RESULT_OK, now + 61_000L)
            dispatcher.onSegmentRadioResult(disabledUuid, 1, SmsManager.RESULT_ERROR_GENERIC_FAILURE, now + 62_000L)
            assertEquals(1, dispatcher.retryFailedParts(disabledUuid, now + 63_000L))
            assertEquals(Telephony.Sms.STATUS_NONE, smsProvider.rows[disabledSmsId]?.status)
            assertNull(transport.singlePartCalls.last().deliveryIntent)
        }

    @Test
    fun `dispatchDueMessage multipart and retryFailedParts attach delivery intents when enabled`() =
        runTest {
            val now = 1_750_000_000_000L
            val longBody = "A".repeat(200)
            setDeliveryReportsEnabled(true)
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            val enabledUuid = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
            dispatcher.scheduleMessage(
                scheduleUuid = enabledUuid,
                conversationId = 4L,
                recipientAddress = "+919820100004",
                recipientDisplayName = "Meera",
                bodyText = longBody,
                subId = 1,
                scheduledForEpochMillis = now + 60_000L,
                nowEpochMillis = now,
            )
            assertTrue(dispatcher.dispatchDueMessage(enabledUuid, nowEpochMillis = now + 60_000L))
            val enabledSmsId = smsProvider.rows.keys.single()
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[enabledSmsId]?.status)
            val multipartDeliveryIntents = transport.multipartCalls.single().deliveryIntents
            assertNotNull(multipartDeliveryIntents)
            assertEquals(2, multipartDeliveryIntents!!.size)
            assertEquals(
                SmsDeliveryStatusReceiver::class.java.name,
                shadowOf(multipartDeliveryIntents[0]!!).savedIntent.component?.className,
            )

            dispatcher.onSegmentRadioResult(enabledUuid, 0, Activity.RESULT_OK, now + 61_000L)
            dispatcher.onSegmentRadioResult(enabledUuid, 1, SmsManager.RESULT_ERROR_GENERIC_FAILURE, now + 62_000L)
            assertEquals(1, dispatcher.retryFailedParts(enabledUuid, now + 63_000L))
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[enabledSmsId]?.status)

            val retryDeliveryPi = transport.singlePartCalls.single().deliveryIntent
            assertNotNull(retryDeliveryPi)
            val retryIntent = shadowOf(retryDeliveryPi!!).savedIntent
            assertEquals(0, retryIntent.getIntExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, -1))
            assertEquals(1, retryIntent.getIntExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, -1))

            val outboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = NoOpGateway(),
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = providerStore,
                    smsRoleController = smsRoleController,
                )
            val receiver =
                SmsDeliveryStatusReceiver(
                    accessGuardOverride = accessGuard(),
                    outboundHandlerOverride = outboundHandler,
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            deliverBroadcast(receiver, retryIntent, SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            assertEquals(Telephony.Sms.STATUS_FAILED, smsProvider.rows[enabledSmsId]?.status)
        }

    private suspend fun setDeliveryReportsEnabled(enabled: Boolean) {
        database.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED,
                metadataValue = enabled.toString(),
                createdAtEpochMillis = 1000L,
                updatedAtEpochMillis = 1000L,
            ),
        )
    }

    private fun createDispatcher(ioDispatcher: kotlinx.coroutines.CoroutineDispatcher): ScheduledSmsRadioDispatcher {
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = transport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = ioDispatcher,
                preferenceReader =
                    TelephonyMetadataPreferenceReader(
                        context = context,
                        appMetadataDao = database.appMetadataDao(),
                    ),
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                notificationHelper = ScheduleNotificationHelper(context),
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = ioDispatcher,
            )
        return dispatcher
    }

    private fun accessGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit

                    override suspend fun resetOnboarding() = Unit
                },
            smsRoleController = smsRoleController,
        )

    private fun deliverBroadcast(
        receiver: SmsDeliveryStatusReceiver,
        intent: Intent,
        resultCode: Int,
    ) {
        val pendingResult =
            ReflectionHelpers.callConstructor(
                BroadcastReceiver.PendingResult::class.java,
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, resultCode),
                ReflectionHelpers.ClassParameter.from(String::class.java, null),
                ReflectionHelpers.ClassParameter.from(Bundle::class.java, null),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ReflectionHelpers.ClassParameter.from(IBinder::class.java, null),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            )
        ReflectionHelpers.setField(receiver, "mPendingResult", pendingResult)
        receiver.onReceive(context, intent)
        runBlocking { receiver.lastAsyncJob?.join() }
    }

    private data class SinglePartCall(
        val sentIntent: PendingIntent,
        val deliveryIntent: PendingIntent?,
    )

    private data class MultipartCall(
        val parts: List<String>,
        val sentIntents: List<PendingIntent>,
        val deliveryIntents: List<PendingIntent?>?,
    )

    private class CapturingRadioTransport : SmsRadioTransport {
        val singlePartCalls = mutableListOf<SinglePartCall>()
        val multipartCalls = mutableListOf<MultipartCall>()

        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
        ) {
            singlePartCalls += SinglePartCall(sentIntent = sentIntent, deliveryIntent = null)
        }

        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
            deliveryIntent: PendingIntent?,
        ) {
            singlePartCalls += SinglePartCall(sentIntent = sentIntent, deliveryIntent = deliveryIntent)
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
        ) {
            multipartCalls += MultipartCall(parts = parts, sentIntents = sentIntents, deliveryIntents = null)
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
            deliveryIntents: List<PendingIntent?>?,
        ) {
            multipartCalls +=
                MultipartCall(
                    parts = parts,
                    sentIntents = sentIntents,
                    deliveryIntents = deliveryIntents,
                )
        }
    }

    private class NoOpGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class NoOpNotificationDispatcher : SmsNotificationDispatcher {
        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    data class TrackedSmsRow(
        val id: Long,
        val type: Int,
        val status: Int,
    )

    class StatusTrackingSmsProvider : ContentProvider() {
        val rows = LinkedHashMap<Long, TrackedSmsRow>()
        private var nextId = 100L

        fun clear() {
            rows.clear()
            nextId = 100L
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            rows[id] =
                TrackedSmsRow(
                    id = id,
                    type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                    status = values?.getAsInteger(Telephony.Sms.STATUS) ?: Telephony.Sms.STATUS_NONE,
                )
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = rows[id] ?: return 0
            rows[id] =
                existing.copy(
                    type = values?.getAsInteger(Telephony.Sms.TYPE) ?: existing.type,
                    status = values?.getAsInteger(Telephony.Sms.STATUS) ?: existing.status,
                )
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: emptyArray())

        override fun getType(uri: Uri): String? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
