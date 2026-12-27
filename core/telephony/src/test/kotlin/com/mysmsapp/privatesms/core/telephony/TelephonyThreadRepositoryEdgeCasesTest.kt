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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class TelephonyThreadRepositoryEdgeCasesTest {
    private lateinit var context: Context
    private lateinit var smsProvider: ThreadEdgeCaseFakeSmsProvider
    private lateinit var mmsProvider: ThreadEdgeCaseFakeMmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(ThreadEdgeCaseFakeSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(ThreadEdgeCaseFakeMmsProvider::class.java, "mms")
    }

    private fun createRepository(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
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
    fun `hasInboundMessagesForThread distinguishes inbound threads from outbound-only threads and role loss`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher, roleHeld = true)

            smsProvider.addSentRow(
                id = 10L,
                threadId = 101L,
                address = "+919876543210",
                body = "Outbound only message",
                dateMs = 1_765_000_000_000L,
            )
            smsProvider.addRow(
                id = 11L,
                threadId = 102L,
                address = "+919876543211",
                body = "Inbound message",
                dateMs = 1_765_000_001_000L,
            )

            assertFalse(repo.hasInboundMessagesForThread(threadId = 101L, fallbackAddress = "+919876543210"))
            assertTrue(repo.hasInboundMessagesForThread(threadId = 102L, fallbackAddress = "+919876543211"))

            val noRoleRepo = createRepository(dispatcher, roleHeld = false)
            assertFalse(noRoleRepo.hasInboundMessagesForThread(threadId = 102L, fallbackAddress = "+919876543211"))
        }

    @Test
    fun `loadMessagesForThread returns MMS rows for MMS-only threads and distinct IDs for mixed SMS plus MMS threads`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            // Seed SMS id=1 and MMS id=1 in threadId=55
            smsProvider.addRow(
                id = 1L,
                threadId = 55L,
                address = "+919876543210",
                body = "Sending you the receipt photo",
                dateMs = 1_765_000_000_000L,
            )
            mmsProvider.addMmsRow(
                id = 1L,
                threadId = 55L,
                dateSeconds = 1_765_000_060L,
                subject = "Receipt",
                partContentType = "image/jpeg",
                partText = "Invoice attached",
            )
            // Seed MMS-only threadId=77
            mmsProvider.addMmsRow(
                id = 2L,
                threadId = 77L,
                dateSeconds = 1_765_000_120L,
                subject = "Trip photo",
                partContentType = "image/png",
                partText = null,
            )

            val mixed = repo.loadMessagesForThread(threadId = 55L, fallbackAddress = "+919876543210")
            assertEquals(2, mixed.size)
            assertEquals("sms:1", mixed[0].stableMessageId)
            assertEquals("mms:1", mixed[1].stableMessageId)
            assertTrue(mixed[1].isMms)
            assertTrue(mixed[1].body.contains("Receipt"))

            val mmsOnly = repo.loadMessagesForThread(threadId = 77L, fallbackAddress = "+919900112233")
            assertEquals(1, mmsOnly.size)
            assertEquals("mms:2", mmsOnly[0].stableMessageId)
            assertTrue(mmsOnly[0].isMms)
            assertTrue(mmsOnly[0].body.contains("Trip photo"))
        }

    @Test
    fun `loadMessagesForThread falls back to normalized phone address when threadId has no rows or is negative`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            smsProvider.addRow(
                id = 10L,
                threadId = 88L,
                address = "9876543210",
                body = "Formatted number fallback check",
                dateMs = 1_765_000_200_000L,
            )

            // Stale threadId=999 with formatted address +91 98765-43210
            val viaStaleThread =
                repo.loadMessagesForThread(
                    threadId = 999L,
                    fallbackAddress = "+91 98765-43210",
                )
            assertEquals(1, viaStaleThread.size)
            assertEquals("Formatted number fallback check", viaStaleThread[0].body)

            // Negative threadId=-1 with formatted address +91 98765-43210
            val viaNegativeThread =
                repo.loadMessagesForThread(
                    threadId = -1L,
                    fallbackAddress = "+91 98765-43210",
                )
            assertEquals(1, viaNegativeThread.size)
            assertEquals("Formatted number fallback check", viaNegativeThread[0].body)
        }

    @Test
    fun `saveDraft loadDraftForThread and clearDraft persist MESSAGE_TYPE_DRAFT rows excluded from timeline`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher, roleHeld = true)

            smsProvider.addRow(
                id = 20L,
                threadId = 91L,
                address = "+919820144120",
                body = "Received message",
                dateMs = 1_765_000_000_000L,
            )

            val saved = repo.saveDraft(threadId = 91L, address = "+919820144120", body = "I will call tomorrow")
            assertTrue(saved)
            assertEquals("I will call tomorrow", repo.loadDraftForThread(threadId = 91L, fallbackAddress = "+919820144120"))

            // Draft rows must not appear in the rendered message timeline
            val timeline = repo.loadMessagesForThread(threadId = 91L, fallbackAddress = "+919820144120")
            assertEquals(1, timeline.size)
            assertEquals("Received message", timeline[0].body)

            // Updating draft replaces prior draft row cleanly
            assertTrue(repo.saveDraft(threadId = 91L, address = "+919820144120", body = "Updated draft reply"))
            assertEquals("Updated draft reply", repo.loadDraftForThread(threadId = 91L, fallbackAddress = "+919820144120"))

            // Clearing draft removes it
            val cleared = repo.clearDraft(threadId = 91L, fallbackAddress = "+919820144120")
            assertTrue(cleared >= 1)
            assertEquals(null, repo.loadDraftForThread(threadId = 91L, fallbackAddress = "+919820144120"))
        }

    @Test
    fun `saveDraft skips Telephony provider writes when ROLE_SMS is not held`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher, roleHeld = false)

            val saved = repo.saveDraft(threadId = 92L, address = "+919820144120", body = "Should not write")
            assertEquals(false, saved)
            assertEquals(null, repo.loadDraftForThread(threadId = 92L, fallbackAddress = "+919820144120"))
        }

    @Test
    fun `loadMessagesPageForThread paginates mixed SMS and MMS chronologically with hasMoreOlder`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            // Seed 5 mixed messages at distinct timestamps in threadId=101
            smsProvider.addRow(id = 1L, threadId = 101L, address = "+919876543210", body = "msg-1", dateMs = 1_765_000_010_000L)
            mmsProvider.addMmsRow(
                id = 2L,
                threadId = 101L,
                dateSeconds = 1_765_000_020L,
                subject = "mms-2",
                partContentType = "image/jpeg",
                partText = null,
            )
            smsProvider.addRow(id = 3L, threadId = 101L, address = "+919876543210", body = "msg-3", dateMs = 1_765_000_030_000L)
            mmsProvider.addMmsRow(
                id = 4L,
                threadId = 101L,
                dateSeconds = 1_765_000_040L,
                subject = "mms-4",
                partContentType = "image/png",
                partText = "cap-4",
            )
            smsProvider.addRow(id = 5L, threadId = 101L, address = "+919876543210", body = "msg-5", dateMs = 1_765_000_050_000L)

            val page1 =
                repo.loadMessagesPageForThread(
                    threadId = 101L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 2,
                )
            assertTrue(page1.hasMoreOlder)
            assertEquals(listOf("mms:4", "sms:5"), page1.records.map { it.stableMessageId })

            val page2 =
                repo.loadMessagesPageForThread(
                    threadId = 101L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = page1.records.first().timestampEpochMs,
                    pageSize = 2,
                )
            assertTrue(page2.hasMoreOlder)
            assertEquals(listOf("mms:2", "sms:3"), page2.records.map { it.stableMessageId })

            val page3 =
                repo.loadMessagesPageForThread(
                    threadId = 101L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = page2.records.first().timestampEpochMs,
                    pageSize = 2,
                )
            assertEquals(false, page3.hasMoreOlder)
            assertEquals(listOf("sms:1"), page3.records.map { it.stableMessageId })
        }

    @Test
    fun `buildMmsHeaderSelection uses strict less-than on exact second boundaries and composite cursor tie-breaker`() {
        val exactSecondSelection =
            buildMmsHeaderSelection(
                threadId = 7L,
                beforeTimestampEpochMs = 1_765_000_040_000L,
                beforeCursor = null,
                pendingOnly = false,
            )
        assertTrue(exactSecondSelection.first.orEmpty().contains("${Telephony.Mms.DATE} < ?"))
        assertEquals(listOf("7", "1765000040"), exactSecondSelection.second?.toList())

        val subSecondSelection =
            buildMmsHeaderSelection(
                threadId = 7L,
                beforeTimestampEpochMs = 1_765_000_040_500L,
                beforeCursor = null,
                pendingOnly = false,
            )
        assertTrue(subSecondSelection.first.orEmpty().contains("${Telephony.Mms.DATE} <= ?"))
        assertEquals(listOf("7", "1765000040"), subSecondSelection.second?.toList())

        val cursorSelection =
            buildMmsHeaderSelection(
                threadId = 7L,
                beforeTimestampEpochMs = 1_765_000_040_000L,
                beforeCursor = ThreadMessageCursor(1_765_000_040_000L, providerId = 12L, isMms = true),
                pendingOnly = false,
            )
        assertTrue(
            cursorSelection.first.orEmpty().contains(
                "(${Telephony.Mms.DATE} < ? OR (${Telephony.Mms.DATE} = ? AND ${android.provider.BaseColumns._ID} < ?))",
            ),
        )
        assertEquals(listOf("7", "1765000040", "1765000040", "12"), cursorSelection.second?.toList())
    }

    @Test
    fun `loadMessagesPageForThread excludes drafts in SQL WHERE and paginates same-timestamp SMS and MMS without drops`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            // Same-second timestamp shared by 2 SMS and 2 MMS rows plus a newer draft SMS
            val sharedTs = 1_765_000_050_000L
            val sharedSec = 1_765_000_050L
            smsProvider.addRow(id = 10L, threadId = 202L, address = "+919876543210", body = "sms-10", dateMs = sharedTs)
            mmsProvider.addMmsRow(
                id = 10L,
                threadId = 202L,
                dateSeconds = sharedSec,
                subject = "mms-10",
                partContentType = "image/jpeg",
                partText = null,
            )
            smsProvider.addRow(id = 11L, threadId = 202L, address = "+919876543210", body = "sms-11", dateMs = sharedTs)
            mmsProvider.addMmsRow(
                id = 11L,
                threadId = 202L,
                dateSeconds = sharedSec,
                subject = "mms-11",
                partContentType = "image/png",
                partText = null,
            )
            smsProvider.addDraftRow(
                id = 99L,
                threadId = 202L,
                address = "+919876543210",
                body = "draft-body",
                dateMs = sharedTs + 10_000L,
            )

            val page1 =
                repo.loadMessagesPageForThread(
                    threadId = 202L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 2,
                )
            assertTrue(smsProvider.lastSelection.orEmpty().contains("${Telephony.Sms.TYPE} != ?"))
            assertTrue(page1.hasMoreOlder)
            assertEquals(listOf("sms:11", "mms:11"), page1.records.map { it.stableMessageId })

            val page2 =
                repo.loadMessagesPageForThread(
                    threadId = 202L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = page1.records.first().timestampEpochMs,
                    pageSize = 2,
                    beforeCursor = page1.records.first().toCursor(),
                )
            assertEquals(false, page2.hasMoreOlder)
            assertEquals(listOf("sms:10", "mms:10"), page2.records.map { it.stableMessageId })
        }

    @Test
    fun `readThreadSignature hash is order-independent`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            smsProvider.addRow(id = 1L, threadId = 303L, address = "+919876543210", body = "a", dateMs = 1_000L)
            smsProvider.addRow(id = 2L, threadId = 303L, address = "+919876543210", body = "b", dateMs = 2_000L)
            val sigForward = repo.readThreadSignature(threadId = 303L, fallbackAddress = "+919876543210")

            smsProvider.reverseRows()
            val sigReversed = repo.readThreadSignature(threadId = 303L, fallbackAddress = "+919876543210")

            assertEquals(sigForward, sigReversed)
        }

    @Test
    fun `findExistingThreadId resolves known SMS thread and returns null without creating threads for unknown addresses`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher, roleHeld = true)

            smsProvider.addRow(
                id = 1L,
                threadId = 404L,
                address = "+919820100088",
                body = "Existing thread message",
                dateMs = 1_765_000_000_000L,
            )

            assertEquals(404L, repo.findExistingThreadId("+919820100088"))
            assertEquals(404L, repo.findExistingThreadId("  +919820100088  "))
            assertNull(repo.findExistingThreadId("+919999999999"))
            assertNull(repo.findExistingThreadId("   "))
            assertEquals(0, smsProvider.insertCount)
        }

    @Test
    fun `findExistingThreadId returns null when ROLE_SMS is not held`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher, roleHeld = false)

            smsProvider.addRow(
                id = 1L,
                threadId = 405L,
                address = "+919820100088",
                body = "Unauthorized read check",
                dateMs = 1_765_000_000_000L,
            )

            assertNull(repo.findExistingThreadId("+919820100088"))
            assertNull(smsProvider.lastSelection)
        }
}

class ThreadEdgeCaseFakeSmsProvider : ContentProvider() {
    private val rows = mutableListOf<ContentValues>()
    private var nextId = 1000L
    var lastSelection: String? = null
        private set
    var insertCount: Int = 0
        private set

    fun reverseRows() {
        rows.reverse()
    }

    fun addRow(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        dateMs: Long,
    ) {
        addTypedRow(id, threadId, address, body, dateMs, Telephony.Sms.MESSAGE_TYPE_INBOX)
    }

    fun addSentRow(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        dateMs: Long,
    ) {
        addTypedRow(id, threadId, address, body, dateMs, Telephony.Sms.MESSAGE_TYPE_SENT)
    }

    fun addDraftRow(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        dateMs: Long,
    ) {
        addTypedRow(id, threadId, address, body, dateMs, Telephony.Sms.MESSAGE_TYPE_DRAFT)
    }

    @Suppress("LongParameterList")
    private fun addTypedRow(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        dateMs: Long,
        type: Int,
    ) {
        rows +=
            ContentValues().apply {
                put(Telephony.Sms._ID, id)
                put(Telephony.Sms.THREAD_ID, threadId)
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, dateMs)
                put(Telephony.Sms.DATE_SENT, dateMs)
                put(Telephony.Sms.TYPE, type)
                put(Telephony.Sms.SUBSCRIPTION_ID, 1)
                put(Telephony.Sms.READ, 1)
            }
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        lastSelection = selection
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
                Telephony.Sms.READ,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            if (!matchesSelection(row, selection, selectionArgs)) continue
            cursor.addRow(
                arrayOf(
                    row.getAsLong(Telephony.Sms._ID),
                    row.getAsLong(Telephony.Sms.THREAD_ID),
                    row.getAsString(Telephony.Sms.ADDRESS),
                    row.getAsString(Telephony.Sms.BODY),
                    row.getAsLong(Telephony.Sms.DATE),
                    row.getAsLong(Telephony.Sms.DATE_SENT),
                    row.getAsInteger(Telephony.Sms.TYPE),
                    row.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID),
                    row.getAsInteger(Telephony.Sms.READ),
                ),
            )
        }
        return cursor
    }

    private fun matchesSelection(
        row: ContentValues,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Boolean {
        if (selection == null || selectionArgs == null || selectionArgs.isEmpty()) return true
        val threadMismatch =
            selection.contains(Telephony.Sms.THREAD_ID) &&
                row.getAsLong(Telephony.Sms.THREAD_ID).toString() != selectionArgs[0]
        val addressMismatch =
            selection.contains(Telephony.Sms.ADDRESS) &&
                row.getAsString(Telephony.Sms.ADDRESS) != selectionArgs[0]
        val typeMismatch =
            selection.contains("${Telephony.Sms.TYPE} = ?") &&
                selectionArgs.size > 1 &&
                row.getAsInteger(Telephony.Sms.TYPE).toString() != selectionArgs[1]
        return !threadMismatch && !addressMismatch && !typeMismatch
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? {
        if (values == null) return null
        insertCount++
        val id = nextId++
        val copy =
            ContentValues(values).apply {
                if (!containsKey(Telephony.Sms._ID)) put(Telephony.Sms._ID, id)
                if (!containsKey(Telephony.Sms.DATE_SENT)) put(Telephony.Sms.DATE_SENT, getAsLong(Telephony.Sms.DATE) ?: 0L)
                if (!containsKey(Telephony.Sms.SUBSCRIPTION_ID)) put(Telephony.Sms.SUBSCRIPTION_ID, -1)
                if (!containsKey(Telephony.Sms.READ)) put(Telephony.Sms.READ, 1)
            }
        rows += copy
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val before = rows.size
        rows.removeAll { row ->
            val matchesThread =
                selection == null ||
                    !selection.contains(Telephony.Sms.THREAD_ID) ||
                    selectionArgs.isNullOrEmpty() ||
                    row.getAsLong(Telephony.Sms.THREAD_ID).toString() == selectionArgs[0]
            val matchesType =
                selection == null ||
                    !selection.contains(Telephony.Sms.TYPE) ||
                    selectionArgs == null ||
                    selectionArgs.size < 2 ||
                    row.getAsInteger(Telephony.Sms.TYPE).toString() == selectionArgs[1]
            matchesThread && matchesType
        }
        return before - rows.size
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

class ThreadEdgeCaseFakeMmsProvider : ContentProvider() {
    private data class FakeMms(
        val id: Long,
        val threadId: Long,
        val dateSeconds: Long,
        val subject: String?,
        val partContentType: String?,
        val partText: String?,
    )

    private val rows = mutableListOf<FakeMms>()

    fun addMmsRow(
        id: Long,
        threadId: Long,
        dateSeconds: Long,
        subject: String?,
        partContentType: String?,
        partText: String?,
    ) {
        rows += FakeMms(id, threadId, dateSeconds, subject, partContentType, partText)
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
        if (segments.size >= 2 && segments[1] == "part") {
            val mmsId = segments[0].toLongOrNull() ?: -1L
            val partCursor =
                MatrixCursor(
                    arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT),
                )
            val mms = rows.firstOrNull { it.id == mmsId }
            if (mms != null) {
                if (!mms.partContentType.isNullOrBlank()) {
                    partCursor.addRow(arrayOf(mms.partContentType, null))
                }
                if (!mms.partText.isNullOrBlank()) {
                    partCursor.addRow(arrayOf("text/plain", mms.partText))
                }
            }
            return partCursor
        }

        val cursor =
            MatrixCursor(
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.THREAD_ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.DATE_SENT,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.SUBJECT,
                    Telephony.Mms.SUBSCRIPTION_ID,
                    Telephony.Mms.READ,
                ),
            )
        for (mms in rows) {
            if (selection != null &&
                selectionArgs != null &&
                selectionArgs.isNotEmpty() &&
                selection.contains(Telephony.Mms.THREAD_ID) &&
                mms.threadId.toString() != selectionArgs[0]
            ) {
                continue
            }
            cursor.addRow(
                arrayOf<Any?>(
                    mms.id,
                    mms.threadId,
                    mms.dateSeconds,
                    mms.dateSeconds,
                    Telephony.Mms.MESSAGE_BOX_INBOX,
                    mms.subject,
                    1,
                    1,
                ),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = ContentUris.withAppendedId(uri, 1L)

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
