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
import org.junit.Assert.assertNull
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
class TelephonyThreadMmsAddressResolverTest {
    private lateinit var context: Context
    private lateinit var provider: MmsAddressResolverTestProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = Robolectric.setupContentProvider(MmsAddressResolverTestProvider::class.java, "mms")
        provider.reset()
    }

    @Test
    fun `resolveThreadIdFromMmsAddress uses fast exact batch hit without scanning full addr table`() {
        provider.mmsRows += MmsRow(id = 10L, threadId = 100L, dateSeconds = 1_000L)
        provider.mmsRows += MmsRow(id = 20L, threadId = 200L, dateSeconds = 2_000L)
        provider.addrRows += AddrRow(msgId = 10L, address = "+15551234567")
        provider.addrRows += AddrRow(msgId = 20L, address = "+15551234567")
        val fallbackCalls = AtomicInteger(0)

        val threadId =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "+15551234567",
                normalizeAddress = ::normalizeLastTenDigits,
            ) {
                fallbackCalls.incrementAndGet()
                ""
            }

        assertEquals(200L, threadId)
        assertEquals(1, provider.exactAddrQueryCount.get())
        assertEquals(0, provider.fullScanAddrQueryCount.get())
        assertEquals(0, fallbackCalls.get())
    }

    @Test
    fun `resolveThreadIdFromMmsAddress falls back to normalized batch scan when exact query misses`() {
        provider.mmsRows += MmsRow(id = 11L, threadId = 101L, dateSeconds = 1_500L)
        provider.mmsRows += MmsRow(id = 12L, threadId = 102L, dateSeconds = 2_500L)
        provider.addrRows += AddrRow(msgId = 11L, address = "+1 (555) 123-4567")
        provider.addrRows += AddrRow(msgId = 12L, address = "555-123-4567")
        val fallbackCalls = AtomicInteger(0)

        val threadId =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "+15551234567",
                normalizeAddress = ::normalizeLastTenDigits,
            ) {
                fallbackCalls.incrementAndGet()
                ""
            }

        assertEquals(102L, threadId)
        assertEquals(1, provider.exactAddrQueryCount.get())
        assertEquals(1, provider.fullScanAddrQueryCount.get())
        assertEquals(0, fallbackCalls.get())
    }

    @Test
    fun `resolveThreadIdFromMmsAddress falls back to normalized per-message lookup when exact batch query throws`() {
        provider.throwOnExactAddrQuery = true
        provider.mmsRows += MmsRow(id = 31L, threadId = 301L, dateSeconds = 3_000L)
        provider.mmsRows += MmsRow(id = 32L, threadId = 302L, dateSeconds = 4_000L)
        val singleAddrByMsgId =
            mapOf(
                32L to "+1 (555) 999-0000",
                31L to "+1 (555) 123-4567",
            )

        val threadId =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "5551234567",
                normalizeAddress = ::normalizeLastTenDigits,
            ) { mmsId ->
                singleAddrByMsgId[mmsId].orEmpty()
            }

        assertEquals(301L, threadId)
        assertEquals(1, provider.exactAddrQueryCount.get())
        assertEquals(0, provider.fullScanAddrQueryCount.get())
    }

    @Test
    fun `resolveThreadIdFromMmsAddress falls back to normalized per-message lookup when normalized batch scan lacks columns`() {
        provider.omitColumnsOnFullScan = true
        provider.mmsRows += MmsRow(id = 41L, threadId = 401L, dateSeconds = 5_000L)
        provider.addrRows += AddrRow(msgId = 41L, address = "+1 (555) 123-4567")

        val threadId =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "5551234567",
                normalizeAddress = ::normalizeLastTenDigits,
            ) { mmsId ->
                if (mmsId == 41L) "+1 (555) 123-4567" else ""
            }

        assertEquals(401L, threadId)
        assertEquals(1, provider.exactAddrQueryCount.get())
        assertEquals(1, provider.fullScanAddrQueryCount.get())
    }

    @Test
    fun `resolveThreadIdFromMmsAddress falls back to normalized per-message lookup when normalized batch scan throws`() {
        provider.throwOnFullScanAddrQuery = true
        provider.mmsRows += MmsRow(id = 42L, threadId = 402L, dateSeconds = 5_500L)
        provider.addrRows += AddrRow(msgId = 42L, address = "+1 555-765-4321")

        val threadId =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "5557654321",
                normalizeAddress = ::normalizeLastTenDigits,
            ) { mmsId ->
                if (mmsId == 42L) "+1 555-765-4321" else ""
            }

        assertEquals(402L, threadId)
        assertEquals(1, provider.exactAddrQueryCount.get())
        assertEquals(1, provider.fullScanAddrQueryCount.get())
    }

    @Test
    fun `resolveThreadIdFromMmsAddress skips normalized scan when normalized key is blank`() {
        provider.mmsRows += MmsRow(id = 51L, threadId = 501L, dateSeconds = 6_000L)
        provider.addrRows += AddrRow(msgId = 51L, address = "OTHER-SENDER")
        val fallbackCalls = AtomicInteger(0)

        val emptyKeyResult =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "NON-DIGIT-SENDER",
                normalizeAddress = ::normalizeLastTenDigits,
            ) {
                fallbackCalls.incrementAndGet()
                "OTHER-SENDER"
            }

        val whitespaceKeyResult =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "ANOTHER-SENDER",
                normalizeAddress = { "   " },
            ) {
                fallbackCalls.incrementAndGet()
                "OTHER-SENDER"
            }

        assertNull(emptyKeyResult)
        assertNull(whitespaceKeyResult)
        assertEquals(2, provider.exactAddrQueryCount.get())
        assertEquals(0, provider.fullScanAddrQueryCount.get())
        assertEquals(0, fallbackCalls.get())
    }

    @Test
    fun `resolveThreadIdFromMmsFallback does not match unrelated blank normalized keys`() {
        provider.throwOnExactAddrQuery = true
        provider.mmsRows += MmsRow(id = 61L, threadId = 601L, dateSeconds = 7_000L)

        val threadId =
            resolveThreadIdFromMmsAddress(
                context = context,
                address = "ALPHA-ONE",
                normalizeAddress = ::normalizeLastTenDigits,
            ) {
                "ALPHA-TWO"
            }

        assertNull(threadId)
    }

    @Test
    fun `TelephonyThreadMmsBatcher resolveThreadIdFromMms passes normalizeAddress through`() {
        provider.mmsRows += MmsRow(id = 71L, threadId = 701L, dateSeconds = 8_000L)
        provider.addrRows += AddrRow(msgId = 71L, address = "+91 98765 43210")

        val batcher =
            TelephonyThreadMmsBatcher(
                context = context,
                normalizeAddress = ::normalizeLastTenDigits,
            )

        assertEquals(701L, batcher.resolveThreadIdFromMms("9876543210"))
        assertEquals(1, provider.exactAddrQueryCount.get())
        assertEquals(1, provider.fullScanAddrQueryCount.get())
    }

    private fun normalizeLastTenDigits(raw: String): String {
        val digits = raw.filter(Char::isDigit)
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    data class MmsRow(
        val id: Long,
        val threadId: Long,
        val dateSeconds: Long,
    )

    data class AddrRow(
        val msgId: Long,
        val address: String,
    )

    class MmsAddressResolverTestProvider : ContentProvider() {
        val mmsRows = CopyOnWriteArrayList<MmsRow>()
        val addrRows = CopyOnWriteArrayList<AddrRow>()
        val exactAddrQueryCount = AtomicInteger(0)
        val fullScanAddrQueryCount = AtomicInteger(0)
        var throwOnExactAddrQuery: Boolean = false
        var throwOnFullScanAddrQuery: Boolean = false
        var omitColumnsOnFullScan: Boolean = false

        fun reset() {
            mmsRows.clear()
            addrRows.clear()
            exactAddrQueryCount.set(0)
            fullScanAddrQueryCount.set(0)
            throwOnExactAddrQuery = false
            throwOnFullScanAddrQuery = false
            omitColumnsOnFullScan = false
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            if (uri == MmsUris.allAddrUri()) {
                return queryAllAddr(selection, selectionArgs)
            }
            if (uri == Telephony.Mms.CONTENT_URI) {
                return queryMms(selection, selectionArgs)
            }
            return null
        }

        private fun queryAllAddr(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Cursor {
            if (selection == null) {
                fullScanAddrQueryCount.incrementAndGet()
                if (throwOnFullScanAddrQuery) {
                    throw IllegalStateException("Full addr scan unsupported")
                }
                if (omitColumnsOnFullScan) {
                    return MatrixCursor(arrayOf("unrelated_col"))
                }
                val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS))
                for (row in addrRows) {
                    cursor.addRow(arrayOf<Any>(row.msgId, row.address))
                }
                return cursor
            }

            exactAddrQueryCount.incrementAndGet()
            if (throwOnExactAddrQuery) {
                throw IllegalStateException("Exact addr batch query unsupported")
            }
            val targetAddress = selectionArgs?.firstOrNull().orEmpty()
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS))
            for (row in addrRows) {
                if (row.address == targetAddress) {
                    cursor.addRow(arrayOf<Any>(row.msgId, row.address))
                }
            }
            return cursor
        }

        private fun queryMms(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Cursor {
            val allowedIds =
                if (selection != null && selectionArgs != null) {
                    selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
                } else {
                    null
                }
            val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE))
            mmsRows
                .sortedByDescending { it.dateSeconds }
                .filter { allowedIds == null || it.id in allowedIds }
                .forEach { row ->
                    cursor.addRow(arrayOf<Any>(row.id, row.threadId, row.dateSeconds))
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
}
