package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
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
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.manifest.MmsDownloadResultReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.QuickReplySendStatusReceiver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyReceiversAsyncOffloadTest {
    private lateinit var context: Context
    private lateinit var smsProvider: RecordingSlowProvider
    private lateinit var mmsProvider: RecordingSlowProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingSlowProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(RecordingSlowProvider::class.java, "mms")
        smsProvider.reset()
        mmsProvider.reset()
    }

    @After
    fun tearDown() {
        MmsTransferResultReceiver.testCoordinatorOverride = null
        MmsTransferResultReceiver.testDispatcherOverride = null
    }

    @Test
    fun `manifest receivers preserve zero-argument public constructors`() {
        assertNotNull(MmsTransferResultReceiver::class.java.getDeclaredConstructor().newInstance())
        assertNotNull(MmsDownloadResultReceiver::class.java.getDeclaredConstructor().newInstance())
        assertNotNull(QuickReplySendStatusReceiver::class.java.getDeclaredConstructor().newInstance())
    }

    @Test
    fun `MmsTransferResultReceiver offloads to IO, returns immediately under slow IO, and finishes PendingResult`() =
        runBlocking {
            val capturedThread = AtomicReference<Thread?>()
            val capturedResultCode = AtomicReference<Int?>()
            val coordinator =
                FakeMmsCoordinator(
                    onResult = { _, code ->
                        capturedThread.set(Thread.currentThread())
                        capturedResultCode.set(code)
                        Thread.sleep(SIMULATED_IO_DELAY_MS)
                    },
                )
            val receiver = MmsTransferResultReceiver().apply { this.coordinator = coordinator }
            val pendingResult = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, pendingResult)

            val intent =
                Intent(MmsTransferResultReceiver.ACTION_MMS_DOWNLOADED).apply {
                    putExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID, "tx-io-1")
                }

            val startNs = System.nanoTime()
            receiver.onReceive(context, intent)
            val mainThreadMs = (System.nanoTime() - startNs) / 1_000_000L

            assertTrue(
                "onReceive must return immediately without blocking main thread ($mainThreadMs ms)",
                mainThreadMs < MAX_MAIN_THREAD_MS,
            )
            val job = receiver.lastAsyncJob
            assertNotNull("Expected async job to be launched", job)
            job!!.join()

            assertOffMainThread(capturedThread.get())
            assertEquals(Activity.RESULT_OK, capturedResultCode.get())
            assertTrue("PendingResult.finish() must be called on normal completion", isPendingResultFinished(pendingResult))
        }

    @Test
    fun `MmsTransferResultReceiver finishes PendingResult on exception and skips goAsync on invalid intent`() =
        runBlocking {
            val coordinator = FakeMmsCoordinator(onResult = { _, _ -> throw IllegalStateException("Simulated IO failure") })
            val receiver = MmsTransferResultReceiver().apply { this.coordinator = coordinator }

            // Invalid action skips goAsync()
            val ignoredPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, ignoredPending)
            receiver.onReceive(context, Intent("com.example.UNRELATED_ACTION"))
            assertNull(receiver.lastAsyncJob)
            assertFalse(isPendingResultFinished(ignoredPending))

            // Thrown exception still invokes pendingResult.finish() in finally
            val failingPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, failingPending)
            val validIntent =
                Intent(MmsTransferResultReceiver.ACTION_MMS_SENT).apply {
                    putExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID, "tx-err-1")
                }
            receiver.onReceive(context, validIntent)
            receiver.lastAsyncJob!!.join()
            assertTrue("PendingResult.finish() must be called when handler throws", isPendingResultFinished(failingPending))
        }

    @Test
    fun `MmsDownloadResultReceiver offloads completion and retryable updates to IO and returns immediately under slow IO`() =
        runBlocking {
            val retrieveConfBytes =
                MmsPduCodec.encode(
                    RetrieveConfPdu(
                        transactionId = "dl-offload-42",
                        messageId = "msg-offload-42",
                        from = MmsAddress("+919820144510"),
                        to = listOf(MmsAddress("+919800000001")),
                        subject = MmsEncodedText("Offload MMS"),
                        dateEpochSeconds = 1_750_000_000L,
                        retrieveStatus = MmsRetrieveStatus.OK,
                        contentType =
                            WspContentType(
                                mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                                typeParam = WspContentTypeCodec.MIME_SMIL,
                                startParam = "<smil>",
                            ),
                        parts = SmilDocumentBuilder.assembleMultipartRelatedParts(textBody = "Offload body", attachments = emptyList()),
                    ),
                )
            val stagedFile = java.io.File(context.cacheDir, "dl-offload-42.pdu").apply { writeBytes(retrieveConfBytes) }
            val stagedUri = Uri.fromFile(stagedFile)
            mmsProvider.updateDelayMs = SIMULATED_IO_DELAY_MS
            val handler = createInboundMmsHandler(sorter = NoOpBackgroundInboxSorter())
            val receiver = MmsDownloadResultReceiver(persistenceHandlerOverride = handler)

            val okPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, okPending)
            val okIntent =
                Intent().apply {
                    putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, 42L)
                    putExtra(MmsDownloadResultReceiver.EXTRA_STAGING_URI, stagedUri.toString())
                }

            val startNs = System.nanoTime()
            receiver.onReceive(context, okIntent)
            val mainThreadMs = (System.nanoTime() - startNs) / 1_000_000L

            assertTrue("onReceive must return immediately ($mainThreadMs ms)", mainThreadMs < MAX_MAIN_THREAD_MS)
            receiver.lastAsyncJob!!.join()
            assertOffMainThread(mmsProvider.lastUpdateThread.get())
            assertEquals(
                TelephonyCustodyContract.MMS_MESSAGE_TYPE_RETRIEVE_CONF,
                mmsProvider.lastUpdatedValues.get()?.getAsInteger(Telephony.Mms.MESSAGE_TYPE),
            )
            assertTrue(isPendingResultFinished(okPending))

            mmsProvider.updateDelayMs = 0L
            val retryPending = createPendingResult(Activity.RESULT_CANCELED)
            attachPendingResult(receiver, retryPending)
            receiver.onReceive(context, Intent().putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, 42L))
            receiver.lastAsyncJob!!.join()
            assertOffMainThread(mmsProvider.lastUpdateThread.get())
            assertEquals(
                TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                mmsProvider.lastUpdatedValues.get()?.getAsInteger(Telephony.Mms.STATUS),
            )
            assertTrue(isPendingResultFinished(retryPending))
        }

    @Test
    fun `MmsDownloadResultReceiver finishes PendingResult on exception and skips goAsync on invalid intent`() =
        runBlocking {
            val throwingSorter = NoOpBackgroundInboxSorter(throwOnRefresh = true)
            val receiver = MmsDownloadResultReceiver(persistenceHandlerOverride = createInboundMmsHandler(sorter = throwingSorter))

            val invalidPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, invalidPending)
            receiver.onReceive(context, Intent().putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, -1L))
            assertNull(receiver.lastAsyncJob)
            assertFalse(isPendingResultFinished(invalidPending))

            val failingPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, failingPending)
            receiver.onReceive(context, Intent().putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, 7L))
            receiver.lastAsyncJob!!.join()
            assertTrue("PendingResult.finish() must be called when handler throws", isPendingResultFinished(failingPending))
        }

    @Test
    fun `QuickReplySendStatusReceiver offloads to IO, returns immediately under slow IO, and finishes PendingResult`() =
        runBlocking {
            smsProvider.updateDelayMs = SIMULATED_IO_DELAY_MS
            val guard = createGuard(roleHeld = true)
            val handler = createOutboundSmsHandler(notifications = NoOpNotificationDispatcher())
            val receiver = QuickReplySendStatusReceiver(accessGuardOverride = guard, outboundHandlerOverride = handler)

            val okPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, okPending)
            val intent =
                Intent().apply {
                    data = Uri.parse("content://sms/15")
                    putExtra(QuickReplySendStatusReceiver.EXTRA_RECIPIENT, "+919820144120")
                    putExtra(QuickReplySendStatusReceiver.EXTRA_PART_INDEX, 0)
                    putExtra(QuickReplySendStatusReceiver.EXTRA_TOTAL_PARTS, 1)
                }

            val startNs = System.nanoTime()
            receiver.onReceive(context, intent)
            val mainThreadMs = (System.nanoTime() - startNs) / 1_000_000L

            assertTrue("onReceive must return immediately ($mainThreadMs ms)", mainThreadMs < MAX_MAIN_THREAD_MS)
            receiver.lastAsyncJob!!.join()
            assertOffMainThread(smsProvider.lastUpdateThread.get())
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_SENT,
                smsProvider.lastUpdatedValues.get()?.getAsInteger(Telephony.Sms.TYPE),
            )
            assertTrue(isPendingResultFinished(okPending))
        }

    @Test
    fun `QuickReplySendStatusReceiver finishes PendingResult on exception and offloads unauthorized guard check`() =
        runBlocking {
            val handler = createOutboundSmsHandler(notifications = NoOpNotificationDispatcher(throwOnNotify = true))

            val unauthorizedReceiver =
                QuickReplySendStatusReceiver(
                    accessGuardOverride = createGuard(roleHeld = false),
                    outboundHandlerOverride = handler,
                )
            val blockedPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(unauthorizedReceiver, blockedPending)
            unauthorizedReceiver.onReceive(context, Intent().setData(Uri.parse("content://sms/16")))
            unauthorizedReceiver.lastAsyncJob!!.join()
            assertTrue("PendingResult.finish() must be called when unauthorized", isPendingResultFinished(blockedPending))
            assertNull("Unauthorized receiver must not write to SMS provider", smsProvider.lastUpdatedValues.get())

            val authorizedReceiver =
                QuickReplySendStatusReceiver(
                    accessGuardOverride = createGuard(roleHeld = true),
                    outboundHandlerOverride = handler,
                )
            val failingPending = createPendingResult(SmsManager.RESULT_ERROR_NO_SERVICE)
            attachPendingResult(authorizedReceiver, failingPending)
            val failedIntent =
                Intent().apply {
                    data = Uri.parse("content://sms/16")
                    putExtra(QuickReplySendStatusReceiver.EXTRA_RECIPIENT, "+919820144120")
                }
            authorizedReceiver.onReceive(context, failedIntent)
            authorizedReceiver.lastAsyncJob!!.join()
            assertTrue("PendingResult.finish() must be called when handler throws", isPendingResultFinished(failingPending))
        }

    private fun createInboundMmsHandler(sorter: BackgroundInboxSorter): InboundMmsPersistenceHandler =
        InboundMmsPersistenceHandler(
            context = context,
            smsTransportGateway = NoOpSmsTransportGateway(),
            mobileDataChecker =
                object : MobileDataAvailabilityChecker {
                    override fun isMobileDataAvailable(): Boolean = true
                },
            postPersistenceCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    backgroundInboxSorter = sorter,
                ),
        )

    private fun createOutboundSmsHandler(notifications: SmsNotificationDispatcher): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = NoOpSmsTransportGateway(),
            notificationDispatcher = notifications,
            backgroundInboxSorter = NoOpBackgroundInboxSorter(),
        )

    private fun createGuard(roleHeld: Boolean): TelephonyAccessGuard {
        val store =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = roleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            }
        return TelephonyAccessGuard(store, roleController)
    }

    private fun assertOffMainThread(thread: Thread?) {
        assertNotNull("Expected handler to execute and record its thread", thread)
        assertFalse(
            "Handler must not run on Android main thread (${Looper.getMainLooper().thread.name})",
            thread === Looper.getMainLooper().thread,
        )
    }

    private fun createPendingResult(resultCode: Int): BroadcastReceiver.PendingResult =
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

    private fun attachPendingResult(
        receiver: BroadcastReceiver,
        pendingResult: BroadcastReceiver.PendingResult,
    ) {
        ReflectionHelpers.setField(receiver, "mPendingResult", pendingResult)
    }

    private fun isPendingResultFinished(pendingResult: BroadcastReceiver.PendingResult): Boolean =
        Shadow.extract<ShadowBroadcastPendingResult>(pendingResult).future.isDone

    private class FakeMmsCoordinator(
        private val onResult: (transferId: String, resultCode: Int) -> Unit,
    ) : MmsTransportCoordinator {
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult = error("unused")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("unused")

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("unused")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("unused")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) {
            onResult(transferId, resultCode)
        }
    }

    private class NoOpSmsTransportGateway : SmsTransportGateway {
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

    private class NoOpNotificationDispatcher(
        private val throwOnNotify: Boolean = false,
    ) : SmsNotificationDispatcher {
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
        ) {
            if (throwOnNotify) {
                throw IllegalStateException("Simulated notification failure")
            }
        }
    }

    private class NoOpBackgroundInboxSorter(
        private val throwOnRefresh: Boolean = false,
    ) : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() {
            if (throwOnRefresh) {
                throw IllegalStateException("Simulated sorter refresh failure")
            }
        }
    }

    class RecordingSlowProvider : ContentProvider() {
        @Volatile
        var updateDelayMs: Long = 0L

        val lastUpdateThread = AtomicReference<Thread?>()
        val lastUpdatedValues = AtomicReference<ContentValues?>()

        fun reset() {
            updateDelayMs = 0L
            lastUpdateThread.set(null)
            lastUpdatedValues.set(null)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            val path = uri.path.orEmpty()
            val singleRowId =
                if (!path.endsWith("/addr") && !path.endsWith("/part")) {
                    runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
                } else {
                    null
                }
            if (singleRowId != null) {
                cursor.addRow(Array<Any?>(cols.size) { index -> if (cols[index] == BaseColumns._ID) singleRowId else null })
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = uri

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            lastUpdateThread.set(Thread.currentThread())
            lastUpdatedValues.set(values?.let { ContentValues(it) })
            val delay = updateDelayMs
            if (delay > 0L) {
                Thread.sleep(delay)
            }
            return 1
        }
    }

    companion object {
        private const val SIMULATED_IO_DELAY_MS = 150L
        private const val MAX_MAIN_THREAD_MS = 100L
    }
}
