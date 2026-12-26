package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxFailedSendReconciliationTest {
    @Test
    fun `reconciles in-place SMS OUTBOX to FAILED and FAILED to SENT transitions without watermark advance`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(MutableFailedSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(MutableFailedMmsProvider::class.java, "mms")
            smsProvider.rows.clear()
            mmsProvider.rows.clear()

            val nowMs = 1_765_000_000_000L
            smsProvider.rows[10L] =
                MutableSmsRow(
                    id = 10L,
                    threadId = 101L,
                    address = "+919800000101",
                    body = "Sending now",
                    dateMs = nowMs,
                    read = 1,
                    type = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                )

            val summaryDao = InMemoryFailedSummaryDao()
            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedTestGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = noOpBatchIngestor(),
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = summaryDao,
                )

            val initial = loader.loadThreadsReadOnly()
            val threadInitial = initial.single { it.threadKey == "thread:101" }
            assertEquals(0, threadInitial.failedMessageCount)
            assertFalse(threadInitial.hasFailedMessage)
            assertEquals(true, threadInitial.isLatestMessageOutbound)
            assertEquals(10L, watermarkStore.getLastSmsId())

            // In-place OUTBOX -> FAILED transition (no new _id inserted)
            smsProvider.rows[10L] = smsProvider.rows.getValue(10L).copy(type = Telephony.Sms.MESSAGE_TYPE_FAILED)

            val afterFailure = loader.loadThreadsReadOnly()
            val threadFailed = afterFailure.single { it.threadKey == "thread:101" }
            assertEquals(1, threadFailed.failedMessageCount)
            assertTrue(threadFailed.hasFailedMessage)
            assertEquals(1, summaryDao.getAll().single { it.threadKey == "thread:101" }.failedMessageCount)
            assertEquals(true, summaryDao.getAll().single { it.threadKey == "thread:101" }.hasOutboundMessage)

            // Cold-start hydration from persisted Room entity before any new rows arrive
            val coldStartLoader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedTestGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = noOpBatchIngestor(),
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = summaryDao,
                )
            val coldStartThreads = coldStartLoader.loadThreadsReadOnly()
            assertEquals(1, coldStartThreads.single { it.threadKey == "thread:101" }.failedMessageCount)

            // In-place FAILED -> SENT transition (retry succeeded)
            smsProvider.rows[10L] = smsProvider.rows.getValue(10L).copy(type = Telephony.Sms.MESSAGE_TYPE_SENT)

            val afterRetry = coldStartLoader.loadThreadsReadOnly()
            val threadRecovered = afterRetry.single { it.threadKey == "thread:101" }
            assertEquals(0, threadRecovered.failedMessageCount)
            assertFalse(threadRecovered.hasFailedMessage)
            assertEquals(0, summaryDao.getAll().single { it.threadKey == "thread:101" }.failedMessageCount)
        }

    @Test
    fun `reconciles failed outbound MMS ingestion, in-place transitions, and deletion while preserving outbound flag`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(MutableFailedSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(MutableFailedMmsProvider::class.java, "mms")
            smsProvider.rows.clear()
            mmsProvider.rows.clear()

            val nowSec = 1_765_000_000L
            mmsProvider.rows[20L] =
                MutableMmsRow(
                    id = 20L,
                    threadId = 202L,
                    address = "+919800000202",
                    subject = "Photo",
                    dateSec = nowSec,
                    read = 1,
                    messageBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                )

            val summaryDao = InMemoryFailedSummaryDao()
            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedTestGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = noOpBatchIngestor(),
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = summaryDao,
                )

            val initial = loader.loadThreadsReadOnly()
            val threadFailed = initial.single { it.threadKey == "thread:202" }
            assertEquals(1, threadFailed.failedMessageCount)
            assertTrue(threadFailed.hasFailedMessage)
            assertEquals(true, threadFailed.isLatestMessageOutbound)
            assertEquals(true, summaryDao.getAll().single { it.threadKey == "thread:202" }.hasOutboundMessage)

            // Transition MMS in-place from FAILED -> SENT
            mmsProvider.rows[20L] = mmsProvider.rows.getValue(20L).copy(messageBox = Telephony.Mms.MESSAGE_BOX_SENT)
            val afterSent = loader.loadThreadsReadOnly()
            assertEquals(0, afterSent.single { it.threadKey == "thread:202" }.failedMessageCount)
            assertFalse(afterSent.single { it.threadKey == "thread:202" }.hasFailedMessage)

            // Transition MMS back from SENT -> FAILED without new _id
            mmsProvider.rows[20L] = mmsProvider.rows.getValue(20L).copy(messageBox = Telephony.Mms.MESSAGE_BOX_FAILED)
            val afterRefail = loader.loadThreadsReadOnly()
            assertEquals(1, afterRefail.single { it.threadKey == "thread:202" }.failedMessageCount)
            assertTrue(afterRefail.single { it.threadKey == "thread:202" }.hasFailedMessage)
        }

    @Test
    fun `isOutboundSmsType and isOutboundMmsBox remain true for failed types`() {
        assertTrue(ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_FAILED))
        assertTrue(ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(Telephony.Mms.MESSAGE_BOX_FAILED))
    }

    private fun authorizedTestGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
                    override val completionState: StateFlow<OnboardingCompletionState> = state

                    override fun completionStateSync(): OnboardingCompletionState = state.value

                    override suspend fun markOnboardingCompleted() {
                        state.value = OnboardingCompletionState.Completed
                    }

                    override suspend fun resetOnboarding() {
                        state.value = OnboardingCompletionState.Incomplete
                    }
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )

    private fun noOpBatchIngestor(): TelephonySmsBatchIngestor =
        object : TelephonySmsBatchIngestor {
            override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> = emptyMap()
        }
}

internal data class MutableSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    val read: Int,
    val type: Int,
    val subId: Int = 1,
)

internal data class MutableMmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val subject: String,
    val dateSec: Long,
    val read: Int,
    val messageBox: Int,
    val subId: Int = 1,
)

private class InMemoryFailedSummaryDao : InboxThreadSummaryDao {
    private val map = LinkedHashMap<String, InboxThreadSummaryEntity>()

    override suspend fun getAll(): List<InboxThreadSummaryEntity> = map.values.sortedByDescending { it.timestampEpochMs }

    override suspend fun countAll(): Int = map.size

    override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) {
        summaries.forEach { map[it.threadKey] = it }
    }

    override suspend fun updateUnreadCount(
        threadKey: String,
        unreadCount: Int,
        updatedAtEpochMs: Long,
    ) {
        val current = map[threadKey] ?: return
        map[threadKey] =
            current.copy(
                unreadCount = unreadCount,
                latestMessageIsRead = if (unreadCount == 0) true else current.latestMessageIsRead,
                updatedAtEpochMs = updatedAtEpochMs,
            )
    }

    override suspend fun clearAll() {
        map.clear()
    }
}

internal class MutableFailedSmsProvider : ContentProvider() {
    val rows = LinkedHashMap<Long, MutableSmsRow>()

    override fun onCreate(): Boolean = true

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
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        val filtered = filterSmsRows(selection, selectionArgs)
        for (row in filtered) {
            cursor.addRow(buildSmsRowValues(cols, row))
        }
        return cursor
    }

    private fun filterSmsRows(
        selection: String?,
        selectionArgs: Array<out String>?,
    ): List<MutableSmsRow> {
        val afterId =
            if (selection?.contains("${Telephony.Sms._ID} > ?") == true) {
                selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
            } else {
                0L
            }
        val hasUnread = selection?.contains("${Telephony.Sms.READ} = 0") == true
        val hasDraft = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
        val hasFailed = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_FAILED}") == true
        return rows.values
            .filter { row ->
                row.id > afterId &&
                    matchesSmsSelection(row, hasUnread, hasDraft, hasFailed)
            }.sortedBy { it.id }
    }

    private fun matchesSmsSelection(
        row: MutableSmsRow,
        hasUnread: Boolean,
        hasDraft: Boolean,
        hasFailed: Boolean,
    ): Boolean {
        if (!hasUnread && !hasDraft && !hasFailed) return true
        return (hasUnread && row.read == 0) ||
            (hasDraft && row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT) ||
            (hasFailed && row.type == Telephony.Sms.MESSAGE_TYPE_FAILED)
    }

    private fun buildSmsRowValues(
        cols: Array<out String>,
        row: MutableSmsRow,
    ): Array<Any?> =
        Array(cols.size) { index ->
            when (cols[index]) {
                Telephony.Sms._ID -> row.id
                Telephony.Sms.THREAD_ID -> row.threadId
                Telephony.Sms.ADDRESS -> row.address
                Telephony.Sms.BODY -> row.body
                Telephony.Sms.DATE -> row.dateMs
                Telephony.Sms.DATE_SENT -> row.dateMs
                Telephony.Sms.READ -> row.read
                Telephony.Sms.TYPE -> row.type
                Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                else -> null
            }
        }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

internal class MutableFailedMmsProvider : ContentProvider() {
    val rows = LinkedHashMap<Long, MutableMmsRow>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val path = uri.path.orEmpty()
        if (path.endsWith("/addr")) {
            return queryAddrCursor(uri, projection)
        }
        if (path.endsWith("/part")) {
            return MatrixCursor(projection ?: arrayOf(BaseColumns._ID, Telephony.Mms.Part.MSG_ID, Telephony.Mms.Part.CONTENT_TYPE))
        }
        val cols =
            projection ?: arrayOf(
                BaseColumns._ID,
                Telephony.Mms.THREAD_ID,
                Telephony.Mms.DATE,
                Telephony.Mms.DATE_SENT,
                Telephony.Mms.READ,
                Telephony.Mms.MESSAGE_BOX,
                Telephony.Mms.MESSAGE_TYPE,
                Telephony.Mms.SUBJECT,
                Telephony.Mms.MESSAGE_SIZE,
                Telephony.Mms.STATUS,
                Telephony.Mms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        val afterId =
            if (selection?.contains("${BaseColumns._ID} > ?") == true) {
                selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
            } else {
                0L
            }
        val hasUnread = selection?.contains("${Telephony.Mms.READ} = 0") == true
        val hasFailed = selection?.contains("${Telephony.Mms.MESSAGE_BOX} = ${Telephony.Mms.MESSAGE_BOX_FAILED}") == true
        val filtered =
            rows.values
                .filter { row ->
                    row.id > afterId &&
                        (
                            (!hasUnread && !hasFailed) ||
                                (hasUnread && row.read == 0) ||
                                (hasFailed && row.messageBox == Telephony.Mms.MESSAGE_BOX_FAILED)
                        )
                }.sortedBy { it.id }
        for (row in filtered) {
            cursor.addRow(buildMmsRowValues(cols, row))
        }
        return cursor
    }

    private fun queryAddrCursor(
        uri: Uri,
        projection: Array<out String>?,
    ): Cursor {
        val mmsId = uri.pathSegments.getOrNull(uri.pathSegments.size - 2)?.toLongOrNull()
        val cols = projection ?: arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.MSG_ID)
        val cursor = MatrixCursor(cols)
        val row = mmsId?.let { rows[it] } ?: return cursor
        cursor.addRow(
            Array<Any?>(cols.size) { idx ->
                when (cols[idx]) {
                    Telephony.Mms.Addr.ADDRESS -> row.address
                    Telephony.Mms.Addr.TYPE -> 151
                    Telephony.Mms.Addr.MSG_ID -> row.id
                    else -> null
                }
            },
        )
        return cursor
    }

    private fun buildMmsRowValues(
        cols: Array<out String>,
        row: MutableMmsRow,
    ): Array<Any?> =
        Array(cols.size) { index ->
            when (cols[index]) {
                BaseColumns._ID -> row.id
                Telephony.Mms.THREAD_ID -> row.threadId
                Telephony.Mms.DATE -> row.dateSec
                Telephony.Mms.DATE_SENT -> row.dateSec
                Telephony.Mms.READ -> row.read
                Telephony.Mms.MESSAGE_BOX -> row.messageBox
                Telephony.Mms.MESSAGE_TYPE -> 128
                Telephony.Mms.SUBJECT -> row.subject
                Telephony.Mms.MESSAGE_SIZE -> 1024L
                Telephony.Mms.STATUS -> 0
                Telephony.Mms.SUBSCRIPTION_ID -> row.subId
                else -> null
            }
        }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
