package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThreadParticipantsBatchTest {
    private lateinit var context: Context
    private lateinit var mmsSmsProvider: BatchMmsSmsFakeProvider
    private lateinit var repository: AndroidTelephonyThreadRepository
    private var smsRoleHeld = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsRoleHeld = true
        mmsSmsProvider = Robolectric.setupContentProvider(BatchMmsSmsFakeProvider::class.java, "mms-sms")
        mmsSmsProvider.reset()

        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = smsRoleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
            }
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        repository =
            AndroidTelephonyThreadRepository(
                context = context,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                backgroundInboxSorter = sorter,
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @Test
    fun `loadThreadParticipantsBatch resolves 40 canonical threads in at most 2 ContentResolver queries`() =
        runBlocking {
            val threadIds = seedCanonicalThreads(count = 40)

            val result = repository.loadThreadParticipantsBatch(threadIds)

            assertEquals(40, result.size)
            assertEquals(listOf("+15550000001", "+15551000001"), result[1L])
            assertEquals(listOf("+15550000040", "+15551000040"), result[40L])
            assertEquals(1, mmsSmsProvider.conversationsQueries.get())
            assertEquals(1, mmsSmsProvider.canonicalAddressQueries.get())
        }

    @Test
    fun `loadThreadParticipantsBatch falls back to per-thread lookup when batched IN query fails`() =
        runBlocking {
            val threadIds = seedCanonicalThreads(count = 5)
            mmsSmsProvider.failBatchedConversationsQuery = true

            val result = repository.loadThreadParticipantsBatch(threadIds)

            assertEquals(5, result.size)
            assertEquals(listOf("+15550000001", "+15551000001"), result[1L])
            assertEquals(listOf("+15550000005", "+15551000005"), result[5L])
        }

    @Test
    fun `loadThreadParticipantsBatch returns empty map when telephony access is unauthorized`() =
        runBlocking {
            smsRoleHeld = false
            val threadIds = seedCanonicalThreads(count = 3)

            val result = repository.loadThreadParticipantsBatch(threadIds)

            assertTrue(result.isEmpty())
            assertEquals(0, mmsSmsProvider.conversationsQueries.get())
        }

    @Test
    fun `benchmark 40 canonical threads before serial vs after batched participant resolution`() =
        runBlocking {
            val threadIds = seedCanonicalThreads(count = 40)
            mmsSmsProvider.simulatedQueryDelayMs = 1L

            mmsSmsProvider.resetCounters()
            val serialStartNs = System.nanoTime()
            val serialResult = threadIds.associateWith { repository.loadThreadParticipants(it) }
            val serialElapsedMs = (System.nanoTime() - serialStartNs) / 1_000_000L
            val serialQueries =
                mmsSmsProvider.conversationsQueries.get() + mmsSmsProvider.canonicalAddressQueries.get()

            mmsSmsProvider.resetCounters()
            val batchStartNs = System.nanoTime()
            val batchResult = repository.loadThreadParticipantsBatch(threadIds)
            val batchElapsedMs = (System.nanoTime() - batchStartNs) / 1_000_000L
            val batchQueries =
                mmsSmsProvider.conversationsQueries.get() + mmsSmsProvider.canonicalAddressQueries.get()

            assertEquals(serialResult, batchResult)
            assertEquals(80, serialQueries)
            assertEquals(2, batchQueries)
            assertTrue(
                "Expected batch (${batchElapsedMs}ms) to be faster than serial (${serialElapsedMs}ms)",
                batchElapsedMs < serialElapsedMs,
            )
        }

    private fun seedCanonicalThreads(count: Int): List<Long> {
        val threadIds = ArrayList<Long>(count)
        for (i in 1..count) {
            val tid = i.toLong()
            val firstRecipientId = i * 2L - 1L
            val secondRecipientId = i * 2L
            mmsSmsProvider.addConversation(tid, "$firstRecipientId $secondRecipientId")
            mmsSmsProvider.addCanonicalAddress(firstRecipientId, "+1555000${i.toString().padStart(4, '0')}")
            mmsSmsProvider.addCanonicalAddress(secondRecipientId, "+1555100${i.toString().padStart(4, '0')}")
            threadIds += tid
        }
        return threadIds
    }

    class BatchMmsSmsFakeProvider : ContentProvider() {
        private val conversations = linkedMapOf<Long, String>()
        private val canonicalAddresses = linkedMapOf<Long, String>()
        val conversationsQueries = AtomicInteger(0)
        val canonicalAddressQueries = AtomicInteger(0)
        var failBatchedConversationsQuery: Boolean = false
        var simulatedQueryDelayMs: Long = 0L

        fun reset() {
            conversations.clear()
            canonicalAddresses.clear()
            failBatchedConversationsQuery = false
            simulatedQueryDelayMs = 0L
            resetCounters()
        }

        fun resetCounters() {
            conversationsQueries.set(0)
            canonicalAddressQueries.set(0)
        }

        fun addConversation(
            threadId: Long,
            recipientIds: String,
        ) {
            conversations[threadId] = recipientIds
        }

        fun addCanonicalAddress(
            id: Long,
            address: String,
        ) {
            canonicalAddresses[id] = address
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            if (simulatedQueryDelayMs > 0L) {
                Thread.sleep(simulatedQueryDelayMs)
            }
            val segments = uri.pathSegments
            if (segments.firstOrNull() == "conversations") {
                conversationsQueries.incrementAndGet()
                if (failBatchedConversationsQuery && selection?.contains("IN (", ignoreCase = true) == true) {
                    throw SecurityException("Batched IN query unsupported on OEM provider")
                }
                val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.ThreadsColumns.RECIPIENT_IDS))
                val targetIds = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet()
                conversations.forEach { (tid, recIds) ->
                    if (targetIds == null || tid in targetIds) {
                        cursor.addRow(arrayOf<Any?>(tid, recIds))
                    }
                }
                return cursor
            }
            if (segments.firstOrNull() == "canonical-addresses") {
                canonicalAddressQueries.incrementAndGet()
                val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.CanonicalAddressesColumns.ADDRESS))
                val targetIds = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet()
                canonicalAddresses.forEach { (id, addr) ->
                    if (targetIds == null || id in targetIds) {
                        cursor.addRow(arrayOf<Any?>(id, addr))
                    }
                }
                return cursor
            }
            return MatrixCursor(arrayOf(BaseColumns._ID))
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
}
