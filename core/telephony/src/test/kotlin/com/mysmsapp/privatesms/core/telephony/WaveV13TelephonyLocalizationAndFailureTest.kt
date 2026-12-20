package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.PersistedSendTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveV13TelephonyLocalizationAndFailureTest {
    private lateinit var context: Context
    private lateinit var smsProvider: RecordingSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingSmsProvider::class.java, "sms")
    }

    @Test
    fun `MmsErrorMapper populates string resources and localizes all factory errors`() {
        val cases =
            listOf(
                MmsErrorMapper.payloadTooLarge(actualBytes = 1_536_000, maxCarrierBytes = 1_024_000),
                MmsErrorMapper.recipientLimitExceeded(recipientCount = 25, maxRecipients = 20),
                MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_NO_DATA_NETWORK),
                MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED),
                MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, httpStatusCode = 413),
                MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, httpStatusCode = 503),
                MmsErrorMapper.mapSendConfFailure(MmsResponseStatus.ERR_PERMANENT_CONTENT_NOT_ACCEPTED),
                MmsErrorMapper.mapSendConfFailure(MmsResponseStatus.ERR_TRANSIENT_FAILURE),
                MmsErrorMapper.mapRetrieveConfFailure(MmsRetrieveStatus.ERR_PERMANENT_MESSAGE_NOT_FOUND),
                MmsErrorMapper.mapRetrieveConfFailure(MmsRetrieveStatus.ERR_PERMANENT_SERVICE_DENIED),
                MmsErrorMapper.mapRetrieveConfFailure(MmsRetrieveStatus.ERR_TRANSIENT_FAILURE),
            )

        cases.forEach { state ->
            assertNotEquals("Expected titleResId for ${state.code}", 0, state.titleResId)
            assertNotEquals("Expected messageResId for ${state.code}", 0, state.messageResId)
            assertTrue("Expected fallback title for ${state.code}", state.title.isNotBlank())
            assertTrue("Expected fallback userMessage for ${state.code}", state.userMessage.isNotBlank())

            val localized = MmsErrorMapper.localize(context, state)
            assertTrue(localized.title.isNotBlank())
            assertTrue(localized.userMessage.isNotBlank())
            assertEquals(state.resolveTitle(context), localized.title)
            assertEquals(state.resolveMessage(context), localized.userMessage)
        }

        val payloadLocalized =
            MmsErrorMapper.localize(
                context,
                MmsErrorMapper.payloadTooLarge(actualBytes = 1_536_000, maxCarrierBytes = 1_024_000),
            )
        assertTrue(payloadLocalized.userMessage.contains("1500"))
        assertTrue(payloadLocalized.userMessage.contains("1000"))

        val recipientsLocalized =
            MmsErrorMapper.localize(
                context,
                MmsErrorMapper.recipientLimitExceeded(recipientCount = 25, maxRecipients = 20),
            )
        assertTrue(recipientsLocalized.userMessage.contains("25"))
        assertTrue(recipientsLocalized.userMessage.contains("20"))
    }

    @Test
    fun `SmsSendFailureMapper maps SmsManager codes and exceptions to typed reasons and localized messages`() {
        val noService = SmsSendFailureMapper.fromSmsManagerResult(SmsManager.RESULT_ERROR_NO_SERVICE)
        assertEquals(SmsSendFailureReason.NO_SERVICE, noService.reason)
        assertTrue(noService.suggestsAlternateSim)
        assertTrue(noService.resolveMessage(context).contains("signal", ignoreCase = true))

        val radioOff = SmsSendFailureMapper.fromSmsManagerResult(SmsManager.RESULT_ERROR_RADIO_OFF)
        assertEquals(SmsSendFailureReason.RADIO_OFF, radioOff.reason)
        assertFalse(radioOff.suggestsAlternateSim)
        assertTrue(radioOff.resolveMessage(context).contains("Airplane", ignoreCase = true))

        val rateLimit = SmsSendFailureMapper.fromSmsManagerResult(SmsManager.RESULT_ERROR_LIMIT_EXCEEDED, carrierErrorCode = 29)
        assertEquals(SmsSendFailureReason.RATE_LIMIT_EXCEEDED, rateLimit.reason)
        assertEquals(29, rateLimit.carrierErrorCode)
        assertTrue(rateLimit.suggestsAlternateSim)

        val shortCode = SmsSendFailureMapper.fromSmsManagerResult(SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED)
        assertEquals(SmsSendFailureReason.SHORT_CODE_RESTRICTED, shortCode.reason)
        assertFalse(shortCode.suggestsAlternateSim)

        val securityFailure = SmsSendFailureMapper.fromDispatchException(SecurityException("Not default SMS"))
        assertEquals(SmsSendFailureReason.PERMISSION_DENIED, securityFailure.reason)
        assertFalse(securityFailure.suggestsAlternateSim)

        assertNull(SmsSendFailureMapper.fromPersistedErrorCode(0))
        val restored = SmsSendFailureMapper.fromPersistedErrorCode(SmsManager.RESULT_ERROR_NO_SERVICE)
        assertNotNull(restored)
        assertEquals(SmsSendFailureReason.NO_SERVICE, restored?.reason)
    }

    @Test
    fun `SharedPreferencesOutboundSmsTrackerStore persists failure metadata and decodes legacy trackers`() {
        val store = SharedPreferencesOutboundSmsTrackerStore(context)
        store.clearAll()

        val trackerKey = "content://sms/42"
        val trackerState =
            PersistedSendTrackerState(
                totalParts = 2,
                succeededParts = setOf(0),
                failedParts = setOf(1),
                hasFailed = true,
                notifiedFailure = true,
                lastErrorCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                carrierErrorCode = 17,
                failureReason = SmsSendFailureReason.NO_SERVICE,
            )
        store.saveSendTracker(trackerKey, trackerState)

        val loadedTracker = store.loadAllSendTrackers()[trackerKey]
        assertNotNull(loadedTracker)
        assertEquals(SmsManager.RESULT_ERROR_NO_SERVICE, loadedTracker?.lastErrorCode)
        assertEquals(17, loadedTracker?.carrierErrorCode)
        assertEquals(SmsSendFailureReason.NO_SERVICE, loadedTracker?.failureReason)

        val failureDetails =
            SmsSendFailureDetails(
                reason = SmsSendFailureReason.NO_SERVICE,
                resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                carrierErrorCode = 17,
            )
        store.saveSendFailure(trackerKey, failureDetails)
        assertEquals(failureDetails, store.loadSendFailure(trackerKey))

        store.removeSendFailure(trackerKey)
        assertNull(store.loadSendFailure(trackerKey))

        // Verify legacy 5-field tracker string still decodes cleanly
        val prefs = context.getSharedPreferences(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("send_$trackerKey", "2|0||0|0").commit()
        val legacyLoaded = store.loadAllSendTrackers()[trackerKey]
        assertNotNull(legacyLoaded)
        assertEquals(2, legacyLoaded?.totalParts)
        assertEquals(setOf(0), legacyLoaded?.succeededParts)
        assertFalse(legacyLoaded?.hasFailed == true)
        assertEquals(0, legacyLoaded?.lastErrorCode)
        assertEquals(SmsSendFailureReason.NONE, legacyLoaded?.failureReason)
    }

    @Test
    fun `OutboundSmsCustodyHandler persists SMS error code and typed failure on radio error and clears on retry`() =
        runTest {
            val trackerStore = SharedPreferencesOutboundSmsTrackerStore(context).also { it.clearAll() }
            val providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = SuccessTransportGateway(),
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = providerStore,
                    trackerStore = trackerStore,
                )

            val dispatchResult =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15551234567"),
                    body = "Hello from Wave V13",
                    subId = 1,
                )
            assertTrue(dispatchResult is OutboundSmsResult.Sent)
            val smsUri = (dispatchResult as OutboundSmsResult.Sent).messageUris.first()

            handler.onSendStatusResultSuspend(
                smsUri = smsUri,
                recipient = "+15551234567",
                resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                totalParts = 1,
                partIndex = 0,
                carrierErrorCode = 38,
            )

            assertEquals(SmsManager.RESULT_ERROR_NO_SERVICE, providerStore.readSmsErrorCode(smsUri))
            val persistedFailure = handler.getRecordedSendFailure(smsUri)
            assertEquals(SmsSendFailureReason.NO_SERVICE, persistedFailure?.reason)
            assertEquals(38, persistedFailure?.carrierErrorCode)

            // Retry resets error_code and clears persisted failure on success
            val retryResult = handler.retryFailedSmsSuspend(smsUri)
            assertTrue(retryResult is OutboundSmsResult.Sent)
            assertEquals(0, providerStore.readSmsErrorCode(smsUri))

            handler.onSendStatusResultSuspend(
                smsUri = smsUri,
                recipient = "+15551234567",
                resultCode = Activity.RESULT_OK,
                totalParts = 1,
                partIndex = 0,
            )
            assertEquals(0, providerStore.readSmsErrorCode(smsUri))
            assertNull(handler.getRecordedSendFailure(smsUri))
        }

    @Test
    fun `OutboundSmsCustodyHandler records permission failure on immediate SecurityException`() =
        runTest {
            val trackerStore = SharedPreferencesOutboundSmsTrackerStore(context).also { it.clearAll() }
            val providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = ThrowingTransportGateway(SecurityException("Missing SEND_SMS")),
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = providerStore,
                    trackerStore = trackerStore,
                )

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15550001111"),
                    body = "Should fail immediately",
                    subId = 1,
                )
            assertTrue(result is OutboundSmsResult.Failed)
            val failed = result as OutboundSmsResult.Failed
            assertEquals(SmsSendFailureReason.PERMISSION_DENIED, failed.failureDetails?.reason)
            val failedUri = failed.failedUris.first()
            assertTrue(providerStore.readSmsErrorCode(failedUri) > 0)
            assertEquals(
                SmsSendFailureReason.PERMISSION_DENIED,
                handler.getRecordedSendFailure(failedUri)?.reason,
            )
        }

    private class SuccessTransportGateway : SmsTransportGateway {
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

    private class ThrowingTransportGateway(
        private val throwable: Throwable,
    ) : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ): Unit = throw throwable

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

    class RecordingSmsProvider : ContentProvider() {
        private var nextId = 1L
        private val rows = linkedMapOf<Long, ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val copy = ContentValues(values ?: ContentValues())
            copy.put(Telephony.Sms._ID, id)
            rows[id] = copy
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
            values?.let { existing.putAll(it) }
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection ?: arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.ERROR_CODE,
                )
            val cursor = MatrixCursor(cols)
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            val matching = if (id != null) listOfNotNull(rows[id]) else rows.values.toList()
            matching.forEach { row ->
                val values =
                    cols
                        .map { col ->
                            when (col) {
                                Telephony.Sms._ID -> row.getAsLong(Telephony.Sms._ID) ?: 0L
                                Telephony.Sms.TYPE -> row.getAsInteger(Telephony.Sms.TYPE) ?: 0
                                Telephony.Sms.ERROR_CODE -> row.getAsInteger(Telephony.Sms.ERROR_CODE) ?: 0
                                Telephony.Sms.THREAD_ID -> row.getAsLong(Telephony.Sms.THREAD_ID) ?: 1L
                                else -> row.get(col)
                            }
                        }.toTypedArray()
                cursor.addRow(values)
            }
            return cursor
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android.cursor.item/sms"
    }
}
