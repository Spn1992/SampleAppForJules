package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.CancellationException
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupMmsParticipantHydrationTest {
    private lateinit var context: Context
    private lateinit var smsProvider: EmptySmsProvider
    private lateinit var mmsProvider: GroupMmsFakeProvider
    private lateinit var mmsSmsProvider: GroupMmsSmsFakeProvider
    private var smsRoleHeld: Boolean = true
    private lateinit var repository: AndroidTelephonyThreadRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(EmptySmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(GroupMmsFakeProvider::class.java, "mms")
        mmsSmsProvider = Robolectric.setupContentProvider(GroupMmsSmsFakeProvider::class.java, "mms-sms")
        mmsProvider.reset()
        mmsSmsProvider.reset()
        smsRoleHeld = true

        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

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
    fun `batched addr hydration populates FROM TO CC BCC into participantAddresses while keeping primary sender`() =
        runBlocking {
            mmsProvider.addGroupMms(
                GroupMmsFakeProvider.FakeMms(
                    id = 501L,
                    threadId = 77L,
                    dateSeconds = 1_730_000_200L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses =
                        listOf(
                            MMS_ADDR_TYPE_FROM to "+14155550101",
                            MMS_ADDR_TYPE_TO to "+14155550102",
                            MMS_ADDR_TYPE_CC to "+14155550103",
                            MMS_ADDR_TYPE_BCC to "+14155550104",
                            MMS_ADDR_TYPE_TO to MMS_INSERT_ADDRESS_TOKEN,
                            MMS_ADDR_TYPE_TO to "(415) 555-0102",
                        ),
                    textBody = "Dinner at 7?",
                ),
            )

            val records = repository.loadMessagesForThread(threadId = 77L, fallbackAddress = "+14155550101")
            assertEquals(1, records.size)
            val mms = records.single()
            assertTrue(mms.isMms)
            assertEquals("+14155550101", mms.address)
            assertEquals(
                listOf("+14155550101", "+14155550102", "+14155550103", "+14155550104"),
                mms.participantAddresses,
            )
        }

    @Test
    fun `per-message addr fallback preserves all group participants when collection addr query fails`() =
        runBlocking {
            mmsProvider.throwOnCollectionAddr = true
            mmsProvider.addGroupMms(
                GroupMmsFakeProvider.FakeMms(
                    id = 502L,
                    threadId = 88L,
                    dateSeconds = 1_730_000_300L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses =
                        listOf(
                            MMS_ADDR_TYPE_FROM to "+14155550111",
                            MMS_ADDR_TYPE_TO to "+14155550112",
                            MMS_ADDR_TYPE_CC to "+14155550113",
                        ),
                    textBody = "Fallback path test",
                ),
            )

            val records = repository.loadMessagesForThread(threadId = 88L, fallbackAddress = "+14155550111")
            assertEquals(1, records.size)
            val mms = records.single()
            assertEquals("+14155550111", mms.address)
            assertEquals(
                listOf("+14155550111", "+14155550112", "+14155550113"),
                mms.participantAddresses,
            )
        }

    @Test
    fun `loadThreadParticipants resolves recipient_ids via simple conversations and canonical addresses`() =
        runBlocking {
            mmsSmsProvider.addConversation(threadId = 99L, recipientIds = "10 20 30")
            mmsSmsProvider.addCanonicalAddress(id = 10L, address = "+14155550201")
            mmsSmsProvider.addCanonicalAddress(id = 20L, address = "+14155550202")
            mmsSmsProvider.addCanonicalAddress(id = 30L, address = "+14155550203")

            val participants = repository.loadThreadParticipants(threadId = 99L)
            assertEquals(
                listOf("+14155550201", "+14155550202", "+14155550203"),
                participants,
            )
        }

    @Test
    fun `loadThreadParticipants falls back to hydrated MMS participantAddresses when canonical lookups are blocked`() =
        runBlocking {
            mmsSmsProvider.throwSecurityException = true
            mmsProvider.addGroupMms(
                GroupMmsFakeProvider.FakeMms(
                    id = 601L,
                    threadId = 105L,
                    dateSeconds = 1_730_000_400L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses =
                        listOf(
                            MMS_ADDR_TYPE_FROM to "+14155550301",
                            MMS_ADDR_TYPE_TO to "+14155550302",
                        ),
                    textBody = "Msg 1",
                ),
            )
            mmsProvider.addGroupMms(
                GroupMmsFakeProvider.FakeMms(
                    id = 602L,
                    threadId = 105L,
                    dateSeconds = 1_730_000_500L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses =
                        listOf(
                            MMS_ADDR_TYPE_FROM to "+14155550303",
                            MMS_ADDR_TYPE_TO to "+14155550301",
                            MMS_ADDR_TYPE_TO to "+14155550302",
                        ),
                    textBody = "Msg 2",
                ),
            )

            val participants = repository.loadThreadParticipants(threadId = 105L)
            assertEquals(
                listOf("+14155550301", "+14155550302", "+14155550303"),
                participants,
            )
        }

    @Test
    fun `loadThreadParticipants returns empty list when telephony access is not authorized`() =
        runBlocking {
            smsRoleHeld = false
            mmsSmsProvider.addConversation(threadId = 120L, recipientIds = "10 20")
            mmsSmsProvider.addCanonicalAddress(id = 10L, address = "+14155550401")
            mmsSmsProvider.addCanonicalAddress(id = 20L, address = "+14155550402")

            val participants = repository.loadThreadParticipants(threadId = 120L)
            assertTrue(participants.isEmpty())
        }

    @Test
    fun `loadThreadParticipants rethrows CancellationException when canonical address query cancels`() =
        runBlocking {
            mmsSmsProvider.addConversation(threadId = 130L, recipientIds = "10 20")
            mmsSmsProvider.throwCancellationOnCanonicalAddresses = true
            mmsProvider.addGroupMms(
                GroupMmsFakeProvider.FakeMms(
                    id = 603L,
                    threadId = 130L,
                    dateSeconds = 1_730_000_600L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses =
                        listOf(
                            MMS_ADDR_TYPE_FROM to "+14155550501",
                            MMS_ADDR_TYPE_TO to "+14155550502",
                        ),
                    textBody = "Should not fall back on cancel",
                ),
            )

            var caught: CancellationException? = null
            try {
                repository.loadThreadParticipants(threadId = 130L)
            } catch (e: CancellationException) {
                caught = e
            }
            assertEquals("Canonical address query cancelled", caught?.message)
        }

    @Test
    fun `filterOutSelfNumbers removes normalized self SIM numbers and deduplicates formatted recipients`() {
        val filtered =
            ActiveSimProvider.filterOutSelfNumbers(
                recipients =
                    listOf(
                        "+1 (415) 555-0199",
                        "+14155550101",
                        "415-555-0101",
                        "+91 98765 43210",
                        "9876543210",
                        "+14155550102",
                    ),
                selfNumbers = listOf("4155550199", "+919876543210"),
            )

        assertEquals(listOf("+14155550101", "+14155550102"), filtered)
    }

    class EmptySmsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(arrayOf(BaseColumns._ID))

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

    class GroupMmsFakeProvider : ContentProvider() {
        data class FakeMms(
            val id: Long,
            val threadId: Long,
            val dateSeconds: Long,
            val msgBox: Int,
            val addresses: List<Pair<Int, String>>,
            val textBody: String,
        )

        private val rows = mutableListOf<FakeMms>()
        var throwOnCollectionAddr: Boolean = false

        fun reset() {
            rows.clear()
            throwOnCollectionAddr = false
        }

        fun addGroupMms(mms: FakeMms) {
            rows += mms
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            val isCollectionAddr = segments.size == 1 && segments[0] == "addr"
            val isSingleAddr = segments.size == 2 && segments[1] == "addr"
            val isPartUri = (segments.size == 1 && segments[0] == "part") || (segments.size == 2 && segments[1] == "part")
            return when {
                isCollectionAddr -> queryCollectionAddrCursor()
                isSingleAddr -> querySingleAddrCursor(segments[0].toLongOrNull())
                isPartUri -> queryPartsCursor(if (segments.size == 2) segments[0].toLongOrNull() else null)
                else -> queryHeadersCursor()
            }
        }

        private fun queryCollectionAddrCursor(): Cursor {
            if (throwOnCollectionAddr) {
                throw UnsupportedOperationException("Collection addr URI unsupported on OEM")
            }
            val cursor =
                MatrixCursor(
                    arrayOf(
                        Telephony.Mms.Addr.MSG_ID,
                        Telephony.Mms.Addr.TYPE,
                        Telephony.Mms.Addr.ADDRESS,
                    ),
                )
            for (r in rows) {
                for ((type, addr) in r.addresses) {
                    cursor.addRow(arrayOf<Any?>(r.id, type, addr))
                }
            }
            return cursor
        }

        private fun querySingleAddrCursor(mmsId: Long?): Cursor {
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
            rows.firstOrNull { it.id == mmsId }?.addresses?.forEach { (type, addr) ->
                cursor.addRow(arrayOf<Any?>(type, addr))
            }
            return cursor
        }

        private fun queryPartsCursor(mmsId: Long?): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
                        BaseColumns._ID,
                        Telephony.Mms.Part.MSG_ID,
                        Telephony.Mms.Part.SEQ,
                        Telephony.Mms.Part.CONTENT_TYPE,
                        Telephony.Mms.Part.TEXT,
                        Telephony.Mms.Part.NAME,
                        Telephony.Mms.Part.FILENAME,
                        Telephony.Mms.Part.CONTENT_LOCATION,
                    ),
                )
            rows
                .filter { mmsId == null || it.id == mmsId }
                .forEach { r ->
                    cursor.addRow(arrayOf<Any?>(r.id * 10L, r.id, 0, "text/plain", r.textBody, null, null, null))
                }
            return cursor
        }

        private fun queryHeadersCursor(): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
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
                        Telephony.Mms.CONTENT_LOCATION,
                        Telephony.Mms.TRANSACTION_ID,
                    ),
                )
            for (r in rows) {
                cursor.addRow(
                    arrayOf<Any?>(r.id, r.threadId, r.dateSeconds, r.dateSeconds, 1, r.msgBox, 132, null, 1024L, 0, 1, null, null),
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

    class GroupMmsSmsFakeProvider : ContentProvider() {
        private val conversations = linkedMapOf<Long, String>()
        private val canonicalAddresses = linkedMapOf<Long, String>()
        var throwSecurityException: Boolean = false
        var throwCancellationOnCanonicalAddresses: Boolean = false

        fun reset() {
            conversations.clear()
            canonicalAddresses.clear()
            throwSecurityException = false
            throwCancellationOnCanonicalAddresses = false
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
            if (throwSecurityException) {
                throw SecurityException("Blocked on OEM device")
            }
            val segments = uri.pathSegments
            if (segments.firstOrNull() == "conversations") {
                val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.ThreadsColumns.RECIPIENT_IDS))
                val targetTid = selectionArgs?.firstOrNull()?.toLongOrNull()
                conversations.forEach { (tid, recIds) ->
                    if (targetTid == null || tid == targetTid) {
                        cursor.addRow(arrayOf<Any?>(tid, recIds))
                    }
                }
                return cursor
            }
            if (segments.firstOrNull() == "canonical-addresses") {
                if (throwCancellationOnCanonicalAddresses) {
                    throw CancellationException("Canonical address query cancelled")
                }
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
