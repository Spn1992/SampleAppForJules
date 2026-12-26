package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyThreadRepositoryFailedMessagesTest {
    private lateinit var context: Context
    private lateinit var smsProvider: FailedQueryFakeSmsProvider
    private lateinit var mmsProvider: FailedQueryFakeMmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(FailedQueryFakeSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(FailedQueryFakeMmsProvider::class.java, "mms")
    }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        roleHeld: Boolean = true,
    ): AndroidTelephonyThreadRepository {
        val onboardingStore =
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

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState =
                    MutableStateFlow<com.mysmsapp.privatesms.core.model.InboxSortingState>(
                        com.mysmsapp.privatesms.core.model.InboxSortingState
                            .UpToDate(0),
                    )

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )
    }

    @Test
    fun `loadFailedMessagesForThread returns all failed SMS and MMS beyond 50-message page ordered newest first`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)
            val threadId = 77L
            val baseMs = 1_766_000_000_000L
            seedMixedThreadWithOlderFailures(threadId = threadId, baseMs = baseMs)

            val failed = repo.loadFailedMessagesForThread(threadId = threadId, fallbackAddress = "+919876543210")

            assertEquals(listOf("sms:401", "mms:20", "sms:10"), failed.map { it.stableMessageId })
            assertEquals(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 401L).toString(), failed[0].providerUriString)
            assertEquals(ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 20L).toString(), failed[1].providerUriString)
            assertTrue(failed[1].isMms)
            assertEquals(false, failed[0].isMms)
            assertEquals(false, failed[2].isMms)
        }

    private fun seedMixedThreadWithOlderFailures(
        threadId: Long,
        baseMs: Long,
    ) {
        smsProvider.addRow(10L, threadId, "+919876543210", baseMs + 1_000L, Telephony.Sms.MESSAGE_TYPE_FAILED)
        mmsProvider.addMmsRow(20L, threadId, (baseMs + 2_000L) / 1_000L, Telephony.Mms.MESSAGE_BOX_FAILED, "+919876543210")
        for (i in 1..60) {
            smsProvider.addRow(100L + i, threadId, "+919876543210", baseMs + 10_000L + i * 1_000L, Telephony.Sms.MESSAGE_TYPE_SENT)
        }
        smsProvider.addRow(201L, threadId, "+919876543210", baseMs + 90_000L, Telephony.Sms.MESSAGE_TYPE_DRAFT)
        smsProvider.addRow(202L, threadId, "+919876543210", baseMs + 91_000L, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
        smsProvider.addRow(301L, 88L, "+919876543210", baseMs + 95_000L, Telephony.Sms.MESSAGE_TYPE_FAILED)
        smsProvider.addRow(401L, threadId, "+919876543210", baseMs + 100_000L, Telephony.Sms.MESSAGE_TYPE_FAILED)
    }

    @Test
    fun `loadFailedMessagesForThread returns empty when telephony access guard denies access`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher, roleHeld = false)
            smsProvider.addRow(
                id = 1L,
                threadId = 12L,
                address = "+919876543210",
                dateMs = 1_766_000_000_000L,
                type = Telephony.Sms.MESSAGE_TYPE_FAILED,
            )

            val failed = repo.loadFailedMessagesForThread(threadId = 12L, fallbackAddress = "+919876543210")

            assertTrue(failed.isEmpty())
        }

    @Test
    fun `loadFailedMessagesForThread falls back to normalized address matching when threadId is unassigned`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            smsProvider.addRow(
                id = 11L,
                threadId = 0L,
                address = "+91 98765-43210",
                dateMs = 1_766_000_010_000L,
                type = Telephony.Sms.MESSAGE_TYPE_FAILED,
            )
            mmsProvider.addMmsRow(
                id = 12L,
                threadId = 0L,
                dateSeconds = 1_766_000_020L,
                msgBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                recipientAddress = "+919876543210",
            )
            mmsProvider.addMmsRow(
                id = 13L,
                threadId = 0L,
                dateSeconds = 1_766_000_030L,
                msgBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                recipientAddress = "+911111111111",
            )

            val failed = repo.loadFailedMessagesForThread(threadId = -1L, fallbackAddress = "+919876543210")

            assertEquals(listOf("mms:12", "sms:11"), failed.map { it.stableMessageId })
        }
}

internal class FailedQueryFakeSmsProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val threadId: Long,
        val address: String,
        val dateMs: Long,
        val type: Int,
    )

    private val rows = mutableListOf<Row>()

    fun addRow(
        id: Long,
        threadId: Long,
        address: String,
        dateMs: Long,
        type: Int,
    ) {
        rows += Row(id = id, threadId = threadId, address = address, dateMs = dateMs, type = type)
    }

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
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            cursor.addRow(
                cols
                    .map<String, Any?> { col ->
                        when (col) {
                            Telephony.Sms._ID -> row.id
                            Telephony.Sms.THREAD_ID -> row.threadId
                            Telephony.Sms.ADDRESS -> row.address
                            Telephony.Sms.DATE -> row.dateMs
                            Telephony.Sms.DATE_SENT -> row.dateMs
                            Telephony.Sms.TYPE -> row.type
                            else -> null
                        }
                    }.toTypedArray(),
            )
        }
        return cursor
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

internal class FailedQueryFakeMmsProvider : ContentProvider() {
    data class MmsRow(
        val id: Long,
        val threadId: Long,
        val dateSeconds: Long,
        val msgBox: Int,
        val recipientAddress: String,
    )

    private val rows = mutableListOf<MmsRow>()

    fun addMmsRow(
        id: Long,
        threadId: Long,
        dateSeconds: Long,
        msgBox: Int,
        recipientAddress: String,
    ) {
        rows +=
            MmsRow(
                id = id,
                threadId = threadId,
                dateSeconds = dateSeconds,
                msgBox = msgBox,
                recipientAddress = recipientAddress,
            )
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        if (uri.path.orEmpty().endsWith("/addr")) {
            queryAddrRows(uri, projection)
        } else {
            queryHeaderRows(projection)
        }

    private fun queryAddrRows(
        uri: Uri,
        projection: Array<out String>?,
    ): Cursor {
        val cols = projection ?: arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE)
        val cursor = MatrixCursor(cols)
        val singleMmsId = uri.pathSegments.getOrNull(0)?.toLongOrNull()
        val targetRows = if (singleMmsId != null) rows.filter { it.id == singleMmsId } else rows
        for (row in targetRows) {
            val values =
                mapOf<String, Any?>(
                    Telephony.Mms.Addr.MSG_ID to row.id,
                    Telephony.Mms.Addr.ADDRESS to row.recipientAddress,
                    Telephony.Mms.Addr.TYPE to 151,
                )
            cursor.addRow(cols.map { values[it] }.toTypedArray())
        }
        return cursor
    }

    private fun queryHeaderRows(projection: Array<out String>?): Cursor {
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
                Telephony.Mms.DELIVERY_REPORT,
                Telephony.Mms.SUBSCRIPTION_ID,
                Telephony.Mms.CONTENT_LOCATION,
                Telephony.Mms.TRANSACTION_ID,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            val values =
                mapOf<String, Any?>(
                    BaseColumns._ID to row.id,
                    Telephony.Mms.THREAD_ID to row.threadId,
                    Telephony.Mms.DATE to row.dateSeconds,
                    Telephony.Mms.DATE_SENT to row.dateSeconds,
                    Telephony.Mms.READ to 1,
                    Telephony.Mms.MESSAGE_BOX to row.msgBox,
                    Telephony.Mms.MESSAGE_TYPE to 128,
                    Telephony.Mms.MESSAGE_SIZE to 0L,
                    Telephony.Mms.STATUS to 0,
                    Telephony.Mms.DELIVERY_REPORT to 0,
                    Telephony.Mms.SUBSCRIPTION_ID to -1,
                )
            cursor.addRow(cols.map { values[it] }.toTypedArray())
        }
        return cursor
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
