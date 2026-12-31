package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1247EditBeforeRetrySmsCustodyTest {
    private lateinit var context: Context
    private lateinit var smsProvider: EditRetrySmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(EditRetrySmsProvider::class.java, "sms")
    }

    @Test
    fun `retryFailedSmsSuspend with bodyOverride updates provider row atomically in place and dispatches edited body`() =
        runBlocking {
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val failedUri =
                store.insertFailedRow(
                    recipient = "+15551234567",
                    body = "Original typo body",
                    subId = 1,
                    timestampEpochMs = 1_797_000_000_000L,
                )!!
            val rowId = ContentUris.parseId(failedUri)
            val transport = RecordingSmsTransportGateway()
            val handler = createHandler(store, transport)

            val result =
                handler.retryFailedSmsSuspend(
                    smsUri = failedUri,
                    bodyOverride = "Corrected SMS body",
                    timestampEpochMs = 1_797_000_010_000L,
                )

            assertTrue("Expected Sent result but got $result", result is OutboundSmsResult.Sent)
            assertEquals(listOf(failedUri), (result as OutboundSmsResult.Sent).messageUris)
            assertEquals("Row count must stay 1 (in-place update, no duplicates)", 1, smsProvider.rowCount())
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, smsProvider.rowType(rowId))
            assertEquals("Corrected SMS body", smsProvider.rowBody(rowId))
            assertEquals(1, transport.dispatchedMessages.size)
            assertEquals("+15551234567" to "Corrected SMS body", transport.dispatchedMessages.single())
        }

    @Test
    fun `retryFailedSmsSuspend with blank bodyOverride rejects without mutating provider row or dispatching`() =
        runBlocking {
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val failedUri =
                store.insertFailedRow(
                    recipient = "+15551234567",
                    body = "Keep my original text",
                    subId = 1,
                    timestampEpochMs = 1_797_000_000_000L,
                )!!
            val rowId = ContentUris.parseId(failedUri)
            val transport = RecordingSmsTransportGateway()
            val handler = createHandler(store, transport)

            val result =
                handler.retryFailedSmsSuspend(
                    smsUri = failedUri,
                    bodyOverride = "   \n\t  ",
                    timestampEpochMs = 1_797_000_010_000L,
                )

            assertTrue("Blank bodyOverride must fail", result is OutboundSmsResult.Failed)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, smsProvider.rowType(rowId))
            assertEquals("Keep my original text", smsProvider.rowBody(rowId))
            assertTrue("SmsTransportGateway must not be invoked", transport.dispatchedMessages.isEmpty())
        }

    @Test
    fun `retryFailedSmsSuspend with bodyOverride aborts without mutating body when row is no longer failed`() =
        runBlocking {
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val smsUri =
                store.insertFailedRow(
                    recipient = "+15551234567",
                    body = "Already retried concurrently",
                    subId = 1,
                    timestampEpochMs = 1_797_000_000_000L,
                )!!
            val rowId = ContentUris.parseId(smsUri)
            smsProvider.setRowType(rowId, Telephony.Sms.MESSAGE_TYPE_OUTBOX)

            val transport = RecordingSmsTransportGateway()
            val handler = createHandler(store, transport)

            val result =
                handler.retryFailedSmsSuspend(
                    smsUri = smsUri,
                    bodyOverride = "Stale edit",
                    timestampEpochMs = 1_797_000_010_000L,
                )

            assertTrue("Non-failed row must not be claimed", result is OutboundSmsResult.Failed)
            assertEquals("Already retried concurrently", smsProvider.rowBody(rowId))
            assertTrue(transport.dispatchedMessages.isEmpty())
        }

    private fun createHandler(
        store: TelephonySmsProviderStore,
        transport: RecordingSmsTransportGateway,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = transport,
            notificationDispatcher = NoOpNotificationDispatcher(),
            providerStore = store,
            preferenceReader = TelephonyMetadataPreferenceReader(context, null),
            activeSimProvider = SingleActiveSimProvider(subId = 1),
            smsRoleController = HeldRoleController(),
        )

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        val dispatchedMessages = CopyOnWriteArrayList<Pair<String, String>>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            dispatchedMessages += destinationAddress to body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class HeldRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class SingleActiveSimProvider(
        private val subId: Int,
    ) : ActiveSimProvider {
        override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(subId, 0, "SIM 1", "TestCarrier", isDefaultSms = true))

        override fun getDefaultSmsSubscriptionId(): Int = subId

        override fun hasReadPhoneStatePermission(): Boolean = true
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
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

    class EditRetrySmsProvider : ContentProvider() {
        private val lock = Any()
        private val nextId = AtomicLong(1L)
        private val rows = mutableMapOf<Long, ContentValues>()

        fun rowCount(): Int = synchronized(lock) { rows.size }

        fun rowType(id: Long): Int? = synchronized(lock) { rows[id]?.getAsInteger(Telephony.Sms.TYPE) }

        fun rowBody(id: Long): String? = synchronized(lock) { rows[id]?.getAsString(Telephony.Sms.BODY) }

        fun setRowType(
            id: Long,
            type: Int,
        ) {
            synchronized(lock) {
                rows[id]?.put(Telephony.Sms.TYPE, type)
            }
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId.getAndIncrement()
            synchronized(lock) {
                rows[id] = ContentValues(values ?: ContentValues())
            }
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection
                    ?: arrayOf(
                        BaseColumns._ID,
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.SUBSCRIPTION_ID,
                        Telephony.Sms.TYPE,
                    )
            val cursor = MatrixCursor(cols)
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            synchronized(lock) {
                val matched =
                    if (id != null && id > 0L) {
                        listOfNotNull(rows[id]?.let { id to it })
                    } else {
                        rows.entries.map { it.key to it.value }
                    }
                for ((rowId, cv) in matched) {
                    cursor.addRow(
                        Array<Any?>(cols.size) { index ->
                            when (val col = cols[index]) {
                                BaseColumns._ID -> rowId
                                else -> cv.get(col)
                            }
                        },
                    )
                }
            }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            synchronized(lock) {
                val existing = rows[id] ?: return 0
                if (selection != null) {
                    val expectedType = selectionArgs?.firstOrNull()?.toIntOrNull()
                    val currentType = existing.getAsInteger(Telephony.Sms.TYPE)
                    if (selection.contains(Telephony.Sms.TYPE) && currentType != expectedType) {
                        return 0
                    }
                }
                if (values != null) {
                    existing.putAll(values)
                }
                return 1
            }
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }
}
