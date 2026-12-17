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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MmsBatchQueryHelperTest {
    private lateinit var context: Context
    private lateinit var mmsProvider: ConfigurableMmsBatchProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Robolectric.setupContentProvider(EmptySmsStubProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(ConfigurableMmsBatchProvider::class.java, "mms")
        mmsProvider.reset()
    }

    @Test
    fun `queryMmsBatchWithFallback deduplicates IDs and splits into 200-ID chunks`() {
        val ids = (1L..450L).toList() + listOf(1L, 50L, 200L, 450L)
        for (id in 1L..450L) {
            mmsProvider.addrById[id] = "+91980000${id.toString().padStart(4, '0')}"
        }
        val fallbackIds = mutableListOf<Long>()

        val result =
            MmsBatchQuerySpec(
                uri = MmsUris.allAddrUri(),
                msgIdColumn = Telephony.Mms.Addr.MSG_ID,
                projection =
                    arrayOf(
                        Telephony.Mms.Addr.MSG_ID,
                        Telephony.Mms.Addr.TYPE,
                        Telephony.Mms.Addr.ADDRESS,
                    ),
                requiredColumns = listOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS),
            ).queryWithFallback(
                contentResolver = context.contentResolver,
                mmsIds = ids,
                readChunk = { cursor, chunk, idSet, resolved ->
                    var sawRow = false
                    while (cursor.moveToNext()) {
                        val mmsId = cursor.getMmsLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
                        if (mmsId !in idSet) continue
                        sawRow = true
                        resolved[mmsId] = cursor.getMmsStringOrEmpty(Telephony.Mms.Addr.ADDRESS)
                    }
                    sawRow && chunk.all { it in resolved }
                },
                fallbackForMessage = { mmsId ->
                    fallbackIds += mmsId
                    "fallback:$mmsId"
                },
            )

        assertEquals(450, result.size)
        assertEquals(listOf(200, 200, 50), mmsProvider.batchAddrChunkSizes.toList())
        assertTrue("Expected no fallback invocations", fallbackIds.isEmpty())
        assertEquals("+919800000001", result[1L])
        assertEquals("+919800000450", result[450L])
    }

    @Test
    fun `queryMmsBatchWithFallback latches fallback when required column is missing`() {
        mmsProvider.omitAddrAddressColumn = true
        val ids = (1L..205L).toList()
        val fallbackIds = mutableListOf<Long>()

        val result =
            MmsBatchQuerySpec(
                uri = MmsUris.allAddrUri(),
                msgIdColumn = Telephony.Mms.Addr.MSG_ID,
                projection = arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS),
                requiredColumns = listOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS),
            ).queryWithFallback(
                contentResolver = context.contentResolver,
                mmsIds = ids,
                readChunk = { _, _, _, _ -> true },
                fallbackForMessage = { mmsId ->
                    fallbackIds += mmsId
                    "fallback:$mmsId"
                },
            )

        assertEquals(1, mmsProvider.batchAddrQueryCount.get())
        assertEquals(205, fallbackIds.size)
        assertEquals("fallback:1", result[1L])
        assertEquals("fallback:205", result[205L])
    }

    @Test
    fun `queryMmsBatchWithFallback latches per-message fallback when provider throws exception`() {
        mmsProvider.throwOnBatchPart = true
        val ids = (1L..210L).toList()
        val fallbackIds = mutableListOf<Long>()

        val result =
            MmsBatchQuerySpec(
                uri = MmsUris.allPartUri(),
                msgIdColumn = Telephony.Mms.Part.MSG_ID,
                projection = arrayOf(Telephony.Mms.Part.MSG_ID, Telephony.Mms.Part.CONTENT_TYPE),
                requiredColumns = listOf(Telephony.Mms.Part.MSG_ID, Telephony.Mms.Part.CONTENT_TYPE),
            ).queryWithFallback(
                contentResolver = context.contentResolver,
                mmsIds = ids,
                readChunk = { _, _, _, _ -> true },
                fallbackForMessage = { mmsId ->
                    fallbackIds += mmsId
                    "fallback-part:$mmsId"
                },
            )

        assertEquals("Collection URI must only be attempted once before latching", 1, mmsProvider.batchPartQueryCount.get())
        assertEquals(210, fallbackIds.size)
        assertEquals("fallback-part:1", result[1L])
        assertEquals("fallback-part:210", result[210L])
    }

    @Test
    fun `TelephonyThreadMmsBatcher falls back on zero-row address chunk and accepts empty-row part chunk`() {
        val ids = (1L..205L).toList()
        for (id in ids) {
            mmsProvider.addrById[id] = "+91990000${id.toString().padStart(4, '0')}"
        }
        // Return 0 rows from content://mms/addr batch query while per-message addr URI still returns rows.
        mmsProvider.returnEmptyBatchAddr = true
        // Return 0 rows from content://mms/part batch query (simulating undownloaded MMS with no parts).
        mmsProvider.returnEmptyBatchPart = true

        val batcher = TelephonyThreadMmsBatcher(context = context, normalizeAddress = { it })
        val addresses = batcher.queryMmsAddressesBatch(ids.associateWith { false })
        val parts = batcher.queryMmsPartsBatch(ids)

        assertEquals("Address batch should latch after first zero-row chunk", 1, mmsProvider.batchAddrQueryCount.get())
        assertEquals(205, mmsProvider.perMessageAddrQueryCount.get())
        assertEquals("+919900000001", addresses[1L]?.primaryAddress)
        assertEquals("+919900000205", addresses[205L]?.primaryAddress)

        assertEquals("Part batch should succeed across both 200-ID chunks with zero rows", 2, mmsProvider.batchPartQueryCount.get())
        assertEquals(0, mmsProvider.perMessagePartQueryCount.get())
        assertEquals(205, parts.size)
        assertTrue(parts.values.all { it.captionText == null && it.attachments.isEmpty() })
    }

    @Test
    fun `ContentResolverTelephonyInboxThreadLoader uses 200-ID chunks and checks two columns for addr and part`() =
        runBlocking {
            assertEquals(MMS_MAX_IN_CLAUSE_CHUNK_SIZE, ContentResolverTelephonyInboxThreadLoader.MAX_IN_CLAUSE_CHUNK_SIZE)
            assertEquals(200, ContentResolverTelephonyInboxThreadLoader.MAX_IN_CLAUSE_CHUNK_SIZE)

            for (id in 1L..250L) {
                mmsProvider.pduIds += id
                mmsProvider.addrById[id] = "+91970000${id.toString().padStart(4, '0')}"
                mmsProvider.partCaptionById[id] = "Caption $id"
            }

            val loader = buildInboxThreadLoader()
            val threads = loader.loadThreadsReadOnly()

            assertEquals(250, threads.size)
            assertEquals(listOf(200, 50), mmsProvider.batchAddrChunkSizes.toList())
            assertEquals(listOf(200, 50), mmsProvider.batchPartChunkSizes.toList())
            assertEquals(0, mmsProvider.perMessageAddrQueryCount.get())
            assertEquals(0, mmsProvider.perMessagePartQueryCount.get())

            // Verify missing ADDRESS / CONTENT_TYPE columns trigger per-message fallback and latch
            mmsProvider.resetCounters()
            mmsProvider.omitAddrAddressColumn = true
            mmsProvider.omitPartContentTypeColumn = true

            val fallbackLoader = buildInboxThreadLoader()
            val fallbackThreads = fallbackLoader.loadThreadsReadOnly()

            assertEquals(250, fallbackThreads.size)
            assertEquals(1, mmsProvider.batchAddrQueryCount.get())
            assertEquals(250, mmsProvider.perMessageAddrQueryCount.get())
            assertEquals(1, mmsProvider.batchPartQueryCount.get())
            assertEquals(250, mmsProvider.perMessagePartQueryCount.get())
            assertTrue(fallbackThreads.any { it.snippet.contains("Caption 250") })
        }

    private fun buildInboxThreadLoader(): ContentResolverTelephonyInboxThreadLoader {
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

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        return ContentResolverTelephonyInboxThreadLoader(
            context = context,
            accessGuard = guard,
            ioDispatcher = Dispatchers.Unconfined,
            batchSize = 500,
            watermarkStore = InMemoryTelephonySyncWatermarkStore(),
        )
    }
}

class EmptySmsStubProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(projection ?: arrayOf(Telephony.Sms._ID))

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

class ConfigurableMmsBatchProvider : ContentProvider() {
    val pduIds = ArrayList<Long>()
    val addrById = LinkedHashMap<Long, String>()
    val partCaptionById = LinkedHashMap<Long, String>()

    val batchAddrQueryCount = AtomicInteger(0)
    val batchPartQueryCount = AtomicInteger(0)
    val perMessageAddrQueryCount = AtomicInteger(0)
    val perMessagePartQueryCount = AtomicInteger(0)
    val batchAddrChunkSizes = CopyOnWriteArrayList<Int>()
    val batchPartChunkSizes = CopyOnWriteArrayList<Int>()

    var omitAddrAddressColumn: Boolean = false
    var omitPartContentTypeColumn: Boolean = false
    var returnEmptyBatchAddr: Boolean = false
    var returnEmptyBatchPart: Boolean = false
    var throwOnBatchPart: Boolean = false

    fun reset() {
        pduIds.clear()
        addrById.clear()
        partCaptionById.clear()
        omitAddrAddressColumn = false
        omitPartContentTypeColumn = false
        returnEmptyBatchAddr = false
        returnEmptyBatchPart = false
        throwOnBatchPart = false
        resetCounters()
    }

    fun resetCounters() {
        batchAddrQueryCount.set(0)
        batchPartQueryCount.set(0)
        perMessageAddrQueryCount.set(0)
        perMessagePartQueryCount.set(0)
        batchAddrChunkSizes.clear()
        batchPartChunkSizes.clear()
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
        return when {
            segments.size == 1 && segments[0] == "addr" -> queryBatchAddr(selectionArgs)
            segments.size == 1 && segments[0] == "part" -> queryBatchPart(selectionArgs)
            segments.size == 2 && segments[1] == "addr" -> queryPerMessageAddr(segments[0].toLong())
            segments.size == 2 && segments[1] == "part" -> queryPerMessagePart(segments[0].toLong())
            else -> queryPduHeaders(selection, selectionArgs)
        }
    }

    private fun queryBatchAddr(selectionArgs: Array<out String>?): Cursor {
        batchAddrQueryCount.incrementAndGet()
        val ids = selectionArgs?.mapNotNull { it.toLongOrNull() }.orEmpty()
        batchAddrChunkSizes += ids.size
        if (omitAddrAddressColumn) {
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.TYPE))
            ids.forEach { id -> cursor.addRow(arrayOf(id, MMS_ADDR_TYPE_FROM)) }
            return cursor
        }
        val cursor =
            MatrixCursor(
                arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
            )
        if (!returnEmptyBatchAddr) {
            ids.forEach { id ->
                addrById[id]?.let { addr -> cursor.addRow(arrayOf(id, MMS_ADDR_TYPE_FROM, addr)) }
            }
        }
        return cursor
    }

    private fun queryBatchPart(selectionArgs: Array<out String>?): Cursor {
        batchPartQueryCount.incrementAndGet()
        val ids = selectionArgs?.mapNotNull { it.toLongOrNull() }.orEmpty()
        batchPartChunkSizes += ids.size
        require(!throwOnBatchPart) { "Collection /part URI unsupported" }
        if (omitPartContentTypeColumn) {
            val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.Mms.Part.MSG_ID, Telephony.Mms.Part.TEXT))
            ids.forEach { id -> cursor.addRow(arrayOf(id * 10, id, partCaptionById[id])) }
            return cursor
        }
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
        if (!returnEmptyBatchPart) {
            ids.forEach { id ->
                partCaptionById[id]?.let { caption ->
                    cursor.addRow(arrayOf(id * 10, id, 0, "text/plain", caption, null, null, null))
                }
            }
        }
        return cursor
    }

    private fun queryPerMessageAddr(mmsId: Long): Cursor {
        perMessageAddrQueryCount.incrementAndGet()
        val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
        addrById[mmsId]?.let { addr -> cursor.addRow(arrayOf(MMS_ADDR_TYPE_FROM, addr)) }
        return cursor
    }

    private fun queryPerMessagePart(mmsId: Long): Cursor {
        perMessagePartQueryCount.incrementAndGet()
        val cursor =
            MatrixCursor(
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.SEQ,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                    Telephony.Mms.Part.NAME,
                    Telephony.Mms.Part.FILENAME,
                    Telephony.Mms.Part.CONTENT_LOCATION,
                ),
            )
        partCaptionById[mmsId]?.let { caption ->
            cursor.addRow(arrayOf(mmsId * 10, 0, "text/plain", caption, null, null, null))
        }
        return cursor
    }

    private fun queryPduHeaders(
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        val afterId =
            if (selection?.contains("${BaseColumns._ID} > ?") == true && !selectionArgs.isNullOrEmpty()) {
                selectionArgs[0].toLongOrNull() ?: 0L
            } else {
                0L
            }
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
                ),
            )
        pduIds
            .filter { it > afterId }
            .sorted()
            .forEach { id ->
                cursor.addRow(
                    arrayOf(
                        id,
                        1000L + id,
                        1_740_000_000L + id,
                        1_740_000_000L + id,
                        1,
                        Telephony.Mms.MESSAGE_BOX_INBOX,
                        132,
                        null,
                        1024L,
                        0,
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
