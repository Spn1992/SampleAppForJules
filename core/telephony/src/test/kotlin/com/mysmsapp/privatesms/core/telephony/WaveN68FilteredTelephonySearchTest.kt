package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN68FilteredTelephonySearchTest {
    private lateinit var context: Context
    private lateinit var smsProvider: RecordingSmsSearchContentProvider
    private lateinit var mmsProvider: RecordingMmsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingSmsSearchContentProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(RecordingMmsContentProvider::class.java, "mms")
    }

    @Test
    fun `searchSmsMatchesForThread uses parameterized BODY LIKE ESCAPE minimal projection and bounded text-only MMS queries`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            smsProvider.addRow(
                id = 10L,
                threadId = 42L,
                address = "+15550001111",
                body = "Discount 50%_off\\promo applied",
                dateMs = 1_765_000_010_000L,
            )
            smsProvider.addRow(
                id = 11L,
                threadId = 42L,
                address = "+15550001111",
                body = "Discount 5000Xoff promo (must not match escaped wildcards)",
                dateMs = 1_765_000_011_000L,
            )
            smsProvider.addRow(
                id = 12L,
                threadId = 99L,
                address = "+15550002222",
                body = "Discount 50%_off\\promo in another thread",
                dateMs = 1_765_000_012_000L,
            )

            val page =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    fallbackAddress = "+15550001111",
                    query = "50%_off\\promo",
                    limit = 50,
                )

            assertEquals(listOf("sms:10"), page.matches.map { it.stableMessageId })
            assertFalse(page.hasMoreOlder)
            assertNull(page.nextCursor)
            assertEquals(1, mmsProvider.headerQueries.size)
            assertTrue(
                "Expected bounded MMS header query LIMIT 51, got: ${mmsProvider.headerQueries.single().sortOrder}",
                mmsProvider.headerQueries
                    .single()
                    .sortOrder
                    ?.contains("LIMIT 51") == true,
            )
            assertTrue(mmsProvider.partQueries.isEmpty())
            assertEquals(0, mmsProvider.binaryStreamOpenCount)
            assertEquals(1, smsProvider.recordedQueries.size)

            val recorded = smsProvider.recordedQueries.single()
            assertEquals(
                listOf(Telephony.Sms._ID, Telephony.Sms.DATE, Telephony.Sms.BODY),
                recorded.projection.toList(),
            )
            assertTrue(
                "Expected BODY LIKE ? ESCAPE '\\' selection, got: ${recorded.selection}",
                recorded.selection.contains("${Telephony.Sms.BODY} LIKE ? ESCAPE '\\'"),
            )
            assertTrue(
                "Expected escaped LIKE pattern in selectionArgs, got: ${recorded.selectionArgs.toList()}",
                recorded.selectionArgs.contains("%50\\%\\_off\\\\promo%"),
            )
        }

    @Test
    fun `searchSmsMatchesForThread respects keyset cursor pagination and access guard`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            smsProvider.addRow(
                id = 1L,
                threadId = 42L,
                address = "+15550001111",
                body = "Invoice January",
                dateMs = 1_765_000_001_000L,
            )
            smsProvider.addRow(
                id = 2L,
                threadId = 42L,
                address = "+15550001111",
                body = "Invoice February",
                dateMs = 1_765_000_002_000L,
            )
            smsProvider.addRow(
                id = 3L,
                threadId = 42L,
                address = "+15550001111",
                body = "Invoice March",
                dateMs = 1_765_000_003_000L,
            )

            // Guard blocks unauthorized access completely
            val unauthorizedRepo = createRepository(dispatcher, roleHeld = false)
            val blockedPage =
                unauthorizedRepo.searchSmsMatchesForThread(
                    threadId = 42L,
                    query = "Invoice",
                    limit = 10,
                )
            assertTrue(blockedPage.matches.isEmpty())
            assertEquals(0, smsProvider.recordedQueries.size)
            assertEquals(0, mmsProvider.queryCount)

            // Authorized paginated search
            val repo = createRepository(dispatcher, roleHeld = true)
            val page1 =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    query = "Invoice",
                    limit = 2,
                )
            assertEquals(listOf("sms:3", "sms:2"), page1.matches.map { it.stableMessageId })
            assertTrue(page1.hasMoreOlder)
            assertNotNull(page1.nextCursor)

            val page2 =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    query = "Invoice",
                    beforeCursor = page1.nextCursor,
                    limit = 2,
                )
            assertEquals(listOf("sms:1"), page2.matches.map { it.stableMessageId })
            assertFalse(page2.hasMoreOlder)
            assertNull(page2.nextCursor)
            assertEquals(2, mmsProvider.headerQueries.size)
            assertTrue(mmsProvider.partQueries.isEmpty())
            assertEquals(0, mmsProvider.binaryStreamOpenCount)
        }

    @Test
    fun `searchSmsMatchesForThread finds MMS subject and text plain captions without reading binary attachments`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)
            seedMmsSubjectAndCaptionFixture()

            val page =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    fallbackAddress = "+15550001111",
                    query = "receipt",
                    limit = 20,
                )

            assertEquals(listOf("mms:101", "mms:100"), page.matches.map { it.stableMessageId })
            assertFalse(page.hasMoreOlder)
            assertNull(page.nextCursor)
            assertEquals(1, mmsProvider.partQueries.size)
            val partQuery = mmsProvider.partQueries.single()
            assertTrue(
                "Expected text/plain filter on MMS part query, got: ${partQuery.selection}",
                partQuery.selection.contains("${Telephony.Mms.Part.CONTENT_TYPE} = ?"),
            )
            assertTrue(partQuery.selectionArgs.contains("text/plain"))
            assertFalse(
                "Expected subject-matched MMS 100 to skip part query",
                partQuery.selectionArgs.contains("100"),
            )
            assertFalse(
                "Expected minimal text-only part projection without _data",
                partQuery.projection.contains(Telephony.Mms.Part._DATA),
            )
            assertEquals(0, mmsProvider.binaryStreamOpenCount)
        }

    @Test
    fun `searchSmsMatchesForThread merges mixed SMS and MMS matches in descending keyset order with zero duplicates`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)
            seedMixedSmsAndMmsPaginationFixture()

            val collected = ArrayList<String>()
            var cursor: ThreadMessageCursor? = null
            var pages = 0
            while (pages < 10) {
                pages++
                val page =
                    repo.searchSmsMatchesForThread(
                        threadId = 42L,
                        fallbackAddress = "+15550001111",
                        query = "Invoice",
                        beforeCursor = cursor,
                        limit = 2,
                    )
                collected += page.matches.map { it.stableMessageId }
                if (!page.hasMoreOlder || page.nextCursor == null) {
                    assertFalse(page.hasMoreOlder)
                    assertNull(page.nextCursor)
                    break
                }
                val next = requireNotNull(page.nextCursor)
                if (cursor != null) {
                    assertTrue(cursor.isStrictlyAfter(next.timestampEpochMs, next.providerId, next.isMms))
                }
                cursor = next
            }

            assertEquals(listOf("sms:30", "mms:20", "sms:20", "mms:10", "sms:5"), collected)
            assertEquals(collected.distinct(), collected)
            assertTrue("Expected clean termination in fewer than 10 pages", pages < 10)
            assertEquals(0, mmsProvider.binaryStreamOpenCount)
        }

    @Suppress("LongMethod")
    @Test
    fun `searchSmsMatchesForThread supports blank query and hydrates MMS participant addresses`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)
            val alice = "+15551110001"
            val bob = "+15552220002"

            smsProvider.addRow(
                id = 10L,
                threadId = 42L,
                address = alice,
                body = "SMS from Alice",
                dateMs = 1_765_000_010_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            smsProvider.addRow(
                id = 11L,
                threadId = 42L,
                address = alice,
                body = "Outbound SMS from me",
                dateMs = 1_765_000_011_000L,
                type = Telephony.Sms.MESSAGE_TYPE_SENT,
            )
            mmsProvider.addHeader(id = 200L, threadId = 42L, dateSeconds = 1_765_000_020L, subject = "Group receipt")
            mmsProvider.addAddr(msgId = 200L, address = bob, type = 137)
            mmsProvider.addHeader(id = 201L, threadId = 42L, dateSeconds = 1_765_000_021L, subject = null)
            mmsProvider.addPart(partId = 201L, msgId = 201L, contentType = "text/plain", text = "Photo caption from Alice")
            mmsProvider.addAddr(msgId = 201L, address = alice, type = 137)

            val blankPage =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    fallbackAddress = alice,
                    query = "   ",
                    limit = 20,
                )

            assertEquals(listOf("mms:201", "mms:200", "sms:11", "sms:10"), blankPage.matches.map { it.stableMessageId })
            val byId = blankPage.matches.associateBy { it.stableMessageId }
            assertEquals(alice, byId.getValue("mms:201").address)
            assertEquals("Photo caption from Alice", byId.getValue("mms:201").body)
            assertEquals(bob, byId.getValue("mms:200").address)
            assertEquals("Group receipt", byId.getValue("mms:200").body)
            assertTrue(byId.getValue("sms:11").isOutbound)
            assertFalse(byId.getValue("sms:10").isOutbound)
            assertEquals(alice, byId.getValue("sms:10").address)
            assertFalse(
                "Expected blank query SMS selection to omit BODY LIKE clause",
                smsProvider.recordedQueries
                    .single()
                    .selection
                    .contains("${Telephony.Sms.BODY} LIKE"),
            )

            // Keyword MMS match also hydrates participant address
            val keywordPage =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    fallbackAddress = alice,
                    query = "receipt",
                    limit = 20,
                )
            assertEquals(listOf("mms:200"), keywordPage.matches.map { it.stableMessageId })
            assertEquals(bob, keywordPage.matches.single().address)
            assertEquals(0, mmsProvider.binaryStreamOpenCount)
        }

    private fun seedMmsSubjectAndCaptionFixture() {
        mmsProvider.addHeader(id = 100L, threadId = 42L, dateSeconds = 1_765_000_100L, subject = "Annual Receipt Summary")
        mmsProvider.addHeader(id = 101L, threadId = 42L, dateSeconds = 1_765_000_101L, subject = null)
        mmsProvider.addPart(partId = 1L, msgId = 101L, contentType = "image/jpeg", text = null)
        mmsProvider.addPart(partId = 2L, msgId = 101L, contentType = "text/plain", text = "Here is the receipt photo")
        mmsProvider.addHeader(id = 102L, threadId = 42L, dateSeconds = 1_765_000_102L, subject = "Weekend plans")
        mmsProvider.addPart(partId = 3L, msgId = 102L, contentType = "text/plain", text = "See you Saturday")
        mmsProvider.addHeader(id = 103L, threadId = 99L, dateSeconds = 1_765_000_103L, subject = "Receipt in another thread")
        mmsProvider.addHeader(
            id = 104L,
            threadId = 42L,
            dateSeconds = 1_765_000_104L,
            subject = "Draft receipt",
            msgBox = Telephony.Mms.MESSAGE_BOX_DRAFTS,
        )
    }

    private fun seedMixedSmsAndMmsPaginationFixture() {
        mmsProvider.addHeader(id = 50L, threadId = 42L, dateSeconds = 1_765_000_050L, subject = "Noise 1")
        mmsProvider.addHeader(id = 40L, threadId = 42L, dateSeconds = 1_765_000_040L, subject = "Noise 2")
        smsProvider.addRow(id = 30L, threadId = 42L, address = "+15550001111", body = "Invoice 30", dateMs = 1_765_000_030_000L)
        mmsProvider.addHeader(id = 20L, threadId = 42L, dateSeconds = 1_765_000_020L, subject = null)
        mmsProvider.addPart(partId = 20L, msgId = 20L, contentType = "text/plain", text = "Invoice 20 MMS")
        smsProvider.addRow(id = 20L, threadId = 42L, address = "+15550001111", body = "Invoice 20 SMS", dateMs = 1_765_000_020_000L)
        mmsProvider.addHeader(id = 10L, threadId = 42L, dateSeconds = 1_765_000_010L, subject = "Invoice 10")
        smsProvider.addRow(id = 5L, threadId = 42L, address = "+15550001111", body = "Invoice 5", dateMs = 1_765_000_005_000L)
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
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = roleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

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

    data class RecordedSmsQuery(
        val projection: Array<String>,
        val selection: String,
        val selectionArgs: Array<String>,
        val sortOrder: String?,
    )

    class RecordingSmsSearchContentProvider : ContentProvider() {
        private data class SmsRow(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val dateMs: Long,
            val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )

        private val rows = mutableListOf<SmsRow>()
        val recordedQueries = mutableListOf<RecordedSmsQuery>()

        @Suppress("LongParameterList")
        fun addRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
            type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        ) {
            rows += SmsRow(id = id, threadId = threadId, address = address, body = body, dateMs = dateMs, type = type)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection?.map { it }?.toTypedArray() ?: AndroidTelephonyThreadRepository.SMS_SEARCH_MINIMAL_PROJECTION
            val sel = selection.orEmpty()
            val args = selectionArgs?.map { it }?.toTypedArray() ?: emptyArray()
            recordedQueries += RecordedSmsQuery(cols, sel, args, sortOrder)

            val threadIdArg = parseThreadIdArg(sel, args)
            val likePattern = args.firstOrNull { it.startsWith("%") && it.endsWith("%") }
            val filtered =
                rows
                    .filter { row -> matchesRow(row, threadIdArg, likePattern) }
                    .sortedWith(compareByDescending<SmsRow> { it.dateMs }.thenByDescending { it.id })

            val cursor = MatrixCursor(cols)
            for (row in filtered) {
                cursor.addRow(cols.map { col -> readColumnValue(row, col) })
            }
            return cursor
        }

        private fun parseThreadIdArg(
            selection: String,
            args: Array<String>,
        ): Long? =
            if (selection.contains("${Telephony.Sms.THREAD_ID} = ?") && args.isNotEmpty()) {
                args[0].toLongOrNull()
            } else {
                null
            }

        private fun matchesRow(
            row: SmsRow,
            threadIdArg: Long?,
            likePattern: String?,
        ): Boolean =
            (threadIdArg == null || row.threadId == threadIdArg) &&
                row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT &&
                (likePattern == null || matchesEscapedLike(row.body, likePattern))

        private fun readColumnValue(
            row: SmsRow,
            col: String,
        ): Any? =
            when (col) {
                Telephony.Sms._ID -> row.id
                Telephony.Sms.THREAD_ID -> row.threadId
                Telephony.Sms.ADDRESS -> row.address
                Telephony.Sms.BODY -> row.body
                Telephony.Sms.DATE -> row.dateMs
                Telephony.Sms.TYPE -> row.type
                else -> null
            }

        private fun matchesEscapedLike(
            text: String,
            pattern: String,
        ): Boolean {
            val regexBuilder = StringBuilder("^")
            var idx = 0
            while (idx < pattern.length) {
                val ch = pattern[idx]
                when {
                    ch == '\\' && idx + 1 < pattern.length -> {
                        regexBuilder.append(Regex.escape(pattern[idx + 1].toString()))
                        idx += 2
                    }
                    ch == '%' -> {
                        regexBuilder.append(".*")
                        idx++
                    }
                    ch == '_' -> {
                        regexBuilder.append(".")
                        idx++
                    }
                    else -> {
                        regexBuilder.append(Regex.escape(ch.toString()))
                        idx++
                    }
                }
            }
            regexBuilder.append("$")
            return Regex(regexBuilder.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matches(text)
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

    data class RecordedMmsQuery(
        val uri: Uri,
        val projection: Array<String>,
        val selection: String,
        val selectionArgs: Array<String>,
        val sortOrder: String?,
    )

    class RecordingMmsContentProvider : ContentProvider() {
        private data class MmsHeaderRow(
            val id: Long,
            val threadId: Long,
            val dateSeconds: Long,
            val subject: String?,
            val msgBox: Int,
        )

        private data class MmsPartRow(
            val partId: Long,
            val msgId: Long,
            val seq: Int,
            val contentType: String,
            val text: String?,
        )

        private data class MmsAddrRow(
            val msgId: Long,
            val address: String,
            val type: Int,
        )

        private val headers = mutableListOf<MmsHeaderRow>()
        private val parts = mutableListOf<MmsPartRow>()
        private val addrs = mutableListOf<MmsAddrRow>()
        val headerQueries = mutableListOf<RecordedMmsQuery>()
        val partQueries = mutableListOf<RecordedMmsQuery>()
        val addrQueries = mutableListOf<RecordedMmsQuery>()
        var binaryStreamOpenCount: Int = 0
            private set

        val queryCount: Int
            get() = headerQueries.size + partQueries.size + addrQueries.size

        fun addHeader(
            id: Long,
            threadId: Long,
            dateSeconds: Long,
            subject: String? = null,
            msgBox: Int = Telephony.Mms.MESSAGE_BOX_INBOX,
        ) {
            headers +=
                MmsHeaderRow(
                    id = id,
                    threadId = threadId,
                    dateSeconds = dateSeconds,
                    subject = subject,
                    msgBox = msgBox,
                )
        }

        fun addPart(
            partId: Long,
            msgId: Long,
            contentType: String,
            text: String?,
            seq: Int = 0,
        ) {
            parts += MmsPartRow(partId = partId, msgId = msgId, seq = seq, contentType = contentType, text = text)
        }

        fun addAddr(
            msgId: Long,
            address: String,
            type: Int = 137,
        ) {
            addrs += MmsAddrRow(msgId = msgId, address = address, type = type)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection?.map { it }?.toTypedArray() ?: arrayOf(BaseColumns._ID)
            val sel = selection.orEmpty()
            val args = selectionArgs?.map { it }?.toTypedArray() ?: emptyArray()
            val recorded = RecordedMmsQuery(uri, cols, sel, args, sortOrder)
            return when {
                uri.path?.contains("part") == true -> {
                    partQueries += recorded
                    queryParts(cols, sel, args)
                }
                uri.path?.contains("addr") == true -> {
                    addrQueries += recorded
                    queryAddrs(uri, cols)
                }
                else -> {
                    headerQueries += recorded
                    queryHeaders(cols)
                }
            }
        }

        private fun queryHeaders(cols: Array<String>): Cursor {
            val cursor = MatrixCursor(cols)
            val sorted = headers.sortedWith(compareByDescending<MmsHeaderRow> { it.dateSeconds }.thenByDescending { it.id })
            for (row in sorted) {
                cursor.addRow(
                    cols.map { col ->
                        when (col) {
                            BaseColumns._ID -> row.id
                            Telephony.Mms.THREAD_ID -> row.threadId
                            Telephony.Mms.DATE -> row.dateSeconds
                            Telephony.Mms.DATE_SENT -> row.dateSeconds
                            Telephony.Mms.READ -> 1
                            Telephony.Mms.MESSAGE_BOX -> row.msgBox
                            Telephony.Mms.MESSAGE_TYPE -> 132
                            Telephony.Mms.SUBJECT -> row.subject
                            Telephony.Mms.MESSAGE_SIZE -> 0L
                            Telephony.Mms.STATUS -> 0
                            Telephony.Mms.SUBSCRIPTION_ID -> -1
                            else -> null
                        }
                    },
                )
            }
            return cursor
        }

        private fun queryParts(
            cols: Array<String>,
            selection: String,
            args: Array<String>,
        ): Cursor {
            val filterTextOnly =
                selection.contains("${Telephony.Mms.Part.CONTENT_TYPE} = ?") &&
                    args.contains("text/plain")
            val cursor = MatrixCursor(cols)
            val filtered =
                parts
                    .filter { !filterTextOnly || it.contentType == "text/plain" }
                    .sortedBy { it.seq }
            for (part in filtered) {
                cursor.addRow(
                    cols.map { col ->
                        when (col) {
                            BaseColumns._ID -> part.partId
                            Telephony.Mms.Part.MSG_ID -> part.msgId
                            Telephony.Mms.Part.SEQ -> part.seq
                            Telephony.Mms.Part.CONTENT_TYPE -> part.contentType
                            Telephony.Mms.Part.TEXT -> part.text
                            else -> null
                        }
                    },
                )
            }
            return cursor
        }

        private fun queryAddrs(
            uri: Uri,
            cols: Array<String>,
        ): Cursor {
            val pathSegments = uri.pathSegments.orEmpty()
            val singleMsgId =
                if (pathSegments.size >= 2 && pathSegments.last() == "addr") {
                    pathSegments[pathSegments.lastIndex - 1].toLongOrNull()
                } else {
                    null
                }
            val cursor = MatrixCursor(cols)
            val filtered = addrs.filter { singleMsgId == null || it.msgId == singleMsgId }
            for (addr in filtered) {
                cursor.addRow(
                    cols.map { col ->
                        when (col) {
                            Telephony.Mms.Addr.MSG_ID -> addr.msgId
                            Telephony.Mms.Addr.ADDRESS -> addr.address
                            Telephony.Mms.Addr.TYPE -> addr.type
                            else -> null
                        }
                    },
                )
            }
            return cursor
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            binaryStreamOpenCount++
            return null
        }

        override fun openAssetFile(
            uri: Uri,
            mode: String,
        ): AssetFileDescriptor? {
            binaryStreamOpenCount++
            return null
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
