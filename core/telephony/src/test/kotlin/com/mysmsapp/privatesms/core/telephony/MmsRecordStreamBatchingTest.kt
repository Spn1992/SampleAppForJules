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
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MmsRecordStreamBatchingTest {
    private lateinit var context: Context
    private lateinit var mmsProvider: BatchCountingMmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        mmsProvider = Robolectric.setupContentProvider(BatchCountingMmsProvider::class.java, "mms")
        mmsProvider.resetAll()
    }

    @Test
    fun openMmsRecordStream_batchPrefetchesAddressesAndPartsInChunks() {
        seedMmsRows(count = 150)

        val gateway = AndroidTelephonyProviderGateway(context)
        val streamed = gateway.openMmsRecordStream().use { seq -> seq.asSequence().toList() }

        assertEquals(150, streamed.size)
        // 150 rows with batch size 100 -> 2 chunks -> 2 batch /addr queries and 2 batch /part queries.
        assertEquals(2, mmsProvider.batchAddrQueryCount.get())
        assertEquals(0, mmsProvider.perRowAddrQueryCount.get())
        assertEquals(2, mmsProvider.batchPartQueryCount.get())
        assertEquals(0, mmsProvider.perRowPartQueryCount.get())

        val first = streamed.first()
        assertEquals(1L, first.pdu.originalPduId)
        assertEquals("+919900000001", first.addresses.single().address)
        assertEquals("Caption 1", first.parts.first().textContent)

        val last = streamed.last()
        assertEquals(150L, last.pdu.originalPduId)
        assertEquals("+919900000150", last.addresses.single().address)
        assertEquals("Caption 150", last.parts.first().textContent)
    }

    @Test
    fun openMmsRecordStream_fallsBackToPerRowAddrWhenCollectionAddrUriUnsupported() {
        mmsProvider.rejectCollectionAddrUri = true
        seedMmsRows(count = 120)

        val gateway = AndroidTelephonyProviderGateway(context)
        val streamed = gateway.openMmsRecordStream().use { seq -> seq.asSequence().toList() }

        assertEquals(120, streamed.size)
        // Collection /addr tried only once on chunk 1, then remembered as unsupported for chunk 2.
        assertEquals(1, mmsProvider.batchAddrQueryCount.get())
        assertEquals(120, mmsProvider.perRowAddrQueryCount.get())
        // Parts still batch cleanly across both chunks.
        assertEquals(2, mmsProvider.batchPartQueryCount.get())
        assertEquals(0, mmsProvider.perRowPartQueryCount.get())

        assertEquals(
            "+919900000120",
            streamed
                .last()
                .addresses
                .single()
                .address,
        )
        assertEquals(
            "Caption 120",
            streamed
                .last()
                .parts
                .first()
                .textContent,
        )
    }

    private fun seedMmsRows(count: Int) {
        val baseSec = 1_750_000_000L
        for (i in 1..count) {
            val id = i.toLong()
            mmsProvider.pduRows[id] =
                BenchMmsRow(
                    id = id,
                    threadId = 100L + i,
                    dateSec = baseSec + i,
                    read = true,
                    subject = "MMS $i",
                    size = 1024L,
                )
            mmsProvider.addrRows[id] =
                listOf(
                    BenchAddrRow(
                        msgId = id,
                        type = 137,
                        address = "+91990000${String.format(Locale.US, "%04d", i)}",
                    ),
                )
            mmsProvider.partRows[id] =
                listOf(
                    BenchPartRow(partId = id * 10 + 1, msgId = id, seq = 0, contentType = "text/plain", text = "Caption $i"),
                    BenchPartRow(partId = id * 10 + 2, msgId = id, seq = 1, contentType = "image/jpeg", text = null),
                )
        }
    }
}

class BatchCountingMmsProvider : ContentProvider() {
    val pduRows = LinkedHashMap<Long, BenchMmsRow>()
    val addrRows = LinkedHashMap<Long, List<BenchAddrRow>>()
    val partRows = LinkedHashMap<Long, List<BenchPartRow>>()

    var rejectCollectionAddrUri: Boolean = false
    var rejectCollectionPartUri: Boolean = false

    val batchAddrQueryCount = AtomicInteger(0)
    val perRowAddrQueryCount = AtomicInteger(0)
    val batchPartQueryCount = AtomicInteger(0)
    val perRowPartQueryCount = AtomicInteger(0)

    fun resetAll() {
        pduRows.clear()
        addrRows.clear()
        partRows.clear()
        rejectCollectionAddrUri = false
        rejectCollectionPartUri = false
        batchAddrQueryCount.set(0)
        perRowAddrQueryCount.set(0)
        batchPartQueryCount.set(0)
        perRowPartQueryCount.set(0)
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
        return when (segments.size) {
            0 -> queryPdus(projection)
            1 -> queryCollectionSegment(uri, segments[0], projection, selectionArgs)
            2 -> queryPerRowSegment(segments[0], segments[1], projection)
            else -> MatrixCursor(projection ?: emptyArray())
        }
    }

    private fun queryCollectionSegment(
        uri: Uri,
        segment: String,
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor =
        when (segment) {
            "addr" -> queryAddrCollection(uri, projection, selectionArgs)
            "part" -> queryPartCollection(uri, projection, selectionArgs)
            else -> MatrixCursor(projection ?: emptyArray())
        }

    private fun queryPerRowSegment(
        idSegment: String,
        childSegment: String,
        projection: Array<out String>?,
    ): Cursor {
        val mmsId = idSegment.toLongOrNull() ?: -1L
        return when (childSegment) {
            "addr" -> queryPerRowAddr(mmsId, projection)
            "part" -> queryPerRowPart(mmsId, projection)
            else -> MatrixCursor(projection ?: emptyArray())
        }
    }

    private fun queryPdus(projection: Array<out String>?): Cursor {
        val cols = projection ?: arrayOf(BaseColumns._ID)
        val cursor = MatrixCursor(cols)
        for (row in pduRows.values.sortedBy { it.dateSec }) {
            val map =
                mapOf<String, Any?>(
                    BaseColumns._ID to row.id,
                    Telephony.Mms.THREAD_ID to row.threadId,
                    Telephony.Mms.DATE to row.dateSec,
                    Telephony.Mms.DATE_SENT to row.dateSec,
                    Telephony.Mms.READ to 1,
                    Telephony.Mms.SEEN to 1,
                    Telephony.Mms.MESSAGE_BOX to Telephony.Mms.MESSAGE_BOX_INBOX,
                    Telephony.Mms.MESSAGE_TYPE to 132,
                    Telephony.Mms.SUBJECT to row.subject,
                    Telephony.Mms.MESSAGE_SIZE to row.size,
                    Telephony.Mms.SUBSCRIPTION_ID to 1,
                )
            cursor.addRow(Array(cols.size) { idx -> map[cols[idx]] })
        }
        return cursor
    }

    private fun queryAddrCollection(
        uri: Uri,
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        batchAddrQueryCount.incrementAndGet()
        require(!rejectCollectionAddrUri) { "Unsupported collection URI: $uri" }
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
        val cols = projection ?: arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr._ID, Telephony.Mms.Addr.ADDRESS)
        val cursor = MatrixCursor(cols)
        for ((mid, addrs) in addrRows) {
            if (idSet.isNotEmpty() && mid !in idSet) continue
            addrs.forEachIndexed { idx, addr ->
                val map =
                    mapOf<String, Any?>(
                        Telephony.Mms.Addr.MSG_ID to addr.msgId,
                        Telephony.Mms.Addr._ID to (mid * 10 + idx + 1),
                        Telephony.Mms.Addr.TYPE to addr.type,
                        Telephony.Mms.Addr.ADDRESS to addr.address,
                        Telephony.Mms.Addr.CHARSET to 106,
                    )
                cursor.addRow(Array(cols.size) { colIdx -> map[cols[colIdx]] })
            }
        }
        return cursor
    }

    private fun queryPerRowAddr(
        mmsId: Long,
        projection: Array<out String>?,
    ): Cursor {
        perRowAddrQueryCount.incrementAndGet()
        val cols = projection ?: arrayOf(Telephony.Mms.Addr._ID, Telephony.Mms.Addr.ADDRESS)
        val cursor = MatrixCursor(cols)
        addrRows[mmsId].orEmpty().forEachIndexed { idx, addr ->
            val map =
                mapOf<String, Any?>(
                    Telephony.Mms.Addr._ID to (idx + 1).toLong(),
                    Telephony.Mms.Addr.MSG_ID to addr.msgId,
                    Telephony.Mms.Addr.TYPE to addr.type,
                    Telephony.Mms.Addr.ADDRESS to addr.address,
                    Telephony.Mms.Addr.CHARSET to 106,
                )
            cursor.addRow(Array(cols.size) { colIdx -> map[cols[colIdx]] })
        }
        return cursor
    }

    private fun queryPartCollection(
        uri: Uri,
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        batchPartQueryCount.incrementAndGet()
        require(!rejectCollectionPartUri) { "Unsupported collection URI: $uri" }
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
        val cols = projection ?: arrayOf(BaseColumns._ID, Telephony.Mms.Part.MSG_ID, Telephony.Mms.Part.TEXT)
        val cursor = MatrixCursor(cols)
        for ((mid, parts) in partRows) {
            if (idSet.isNotEmpty() && mid !in idSet) continue
            for (part in parts) {
                cursor.addRow(buildPartRow(cols, part))
            }
        }
        return cursor
    }

    private fun queryPerRowPart(
        mmsId: Long,
        projection: Array<out String>?,
    ): Cursor {
        perRowPartQueryCount.incrementAndGet()
        val cols = projection ?: arrayOf(BaseColumns._ID, Telephony.Mms.Part.TEXT)
        val cursor = MatrixCursor(cols)
        for (part in partRows[mmsId].orEmpty()) {
            cursor.addRow(buildPartRow(cols, part))
        }
        return cursor
    }

    private fun buildPartRow(
        cols: Array<out String>,
        part: BenchPartRow,
    ): Array<Any?> =
        Array(cols.size) { idx ->
            when (cols[idx]) {
                BaseColumns._ID -> part.partId
                Telephony.Mms.Part.MSG_ID -> part.msgId
                Telephony.Mms.Part.SEQ -> part.seq
                Telephony.Mms.Part.CONTENT_TYPE -> part.contentType
                Telephony.Mms.Part.TEXT -> part.text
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
