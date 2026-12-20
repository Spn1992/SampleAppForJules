package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsTimestampProviderRobolectricTest {
    private lateinit var context: Context
    private lateinit var mmsProvider: FakeMmsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        mmsProvider = Robolectric.setupContentProvider(FakeMmsContentProvider::class.java, "mms")
    }

    @Test
    fun `reads epoch-second DATE and absent DATE_SENT from content mms as normalized EpochMillis`() {
        val insertedUri =
            context.contentResolver.insert(
                Telephony.Mms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Mms.DATE, 1_796_485_331L)
                    put(Telephony.Mms.DATE_SENT, 0L)
                },
            )
        assertNotNull(insertedUri)
        val mmsId = ContentUris.parseId(insertedUri!!)

        val timestamps = readTimestampsViaCursor(mmsId)
        assertNotNull(timestamps)
        assertEquals(EpochMillis(1_796_485_331_000L), timestamps!!.date)
        assertEquals(EpochMillis.ZERO, timestamps.dateSent)
    }

    @Test
    fun `skips multiplying by 1000L when legacy or OEM content mms row stores milliseconds`() {
        val oemMillis = 1_796_485_331_654L
        val insertedUri =
            context.contentResolver.insert(
                Telephony.Mms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Mms.DATE, oemMillis)
                    put(Telephony.Mms.DATE_SENT, 10_000_000_000L)
                },
            )
        val mmsId = ContentUris.parseId(insertedUri!!)

        val timestamps = readTimestampsViaCursor(mmsId)
        assertNotNull(timestamps)
        assertEquals(EpochMillis(oemMillis), timestamps!!.date)
        assertEquals(EpochMillis(10_000_000_000L), timestamps.dateSent)
    }

    @Test
    fun `writes EpochMillis divided by 1000L to content mms matching MmsProvider`() {
        val dateMillis = EpochMillis(1_796_485_331_456L)
        val dateSentMillis = EpochMillis(1_796_485_329_900L)

        val values =
            MmsTimestampStore.buildMmsContentValues(
                date = dateMillis,
                dateSent = dateSentMillis,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                messageId = "<msg-123@carrier.example>",
            )

        val insertedUri = context.contentResolver.insert(Telephony.Mms.CONTENT_URI, values)
        val mmsId = ContentUris.parseId(insertedUri!!)

        // Raw values persisted in provider must be whole seconds (matching MmsProvider.java:L479)
        val rawStored = mmsProvider.getRawRow(mmsId)
        assertNotNull(rawStored)
        assertEquals(1_796_485_331L, rawStored!!.getAsLong(Telephony.Mms.DATE))
        assertEquals(1_796_485_329L, rawStored.getAsLong(Telephony.Mms.DATE_SENT))

        // Reading back through Cursor.readMmsTimestamps yields second-aligned EpochMillis
        val roundTripped = readTimestampsViaCursor(mmsId)
        assertEquals(EpochMillis(1_796_485_331_000L), roundTripped!!.date)
        assertEquals(EpochMillis(1_796_485_329_000L), roundTripped.dateSent)
    }

    private fun readTimestampsViaCursor(mmsId: Long): NormalizedMessageTimestamps? {
        val uri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
        val projection = arrayOf(Telephony.Mms.DATE, Telephony.Mms.DATE_SENT)
        return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.readMmsTimestamps() else null
        }
    }

    @Test
    fun `SMS cursor and ContentValues extensions preserve millisecond precision`() {
        val smsTimestamps =
            NormalizedMessageTimestamps(
                date = EpochMillis(1_796_485_331_456L),
                dateSent = EpochMillis(1_796_485_330_123L),
            )
        val values = ContentValues().apply { putSmsTimestamps(smsTimestamps) }
        assertEquals(1_796_485_331_456L, values.getAsLong(Telephony.Sms.DATE).toLong())
        assertEquals(1_796_485_330_123L, values.getAsLong(Telephony.Sms.DATE_SENT).toLong())

        val cursor =
            MatrixCursor(arrayOf(Telephony.Sms.DATE, Telephony.Sms.DATE_SENT)).apply {
                addRow(arrayOf<Any?>(1_796_485_331_456L, null))
            }
        cursor.use {
            it.moveToFirst()
            val read = it.readSmsTimestamps()
            assertEquals(EpochMillis(1_796_485_331_456L), read.date)
            assertEquals(EpochMillis.ZERO, read.dateSent)
        }
    }

    class FakeMmsContentProvider : ContentProvider() {
        private var nextId = 1L
        private val rows = LinkedHashMap<Long, ContentValues>()

        fun getRawRow(id: Long): ContentValues? = rows[id]

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val copy =
                ContentValues(values ?: ContentValues()).apply {
                    put(BaseColumns._ID, id)
                }
            rows[id] = copy
            return ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection ?: arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.DATE_SENT,
                )
            val cursor = MatrixCursor(cols)
            val targetRows =
                if (uri.pathSegments.size == 1) {
                    val id = uri.lastPathSegment!!.toLong()
                    listOfNotNull(rows[id])
                } else {
                    rows.values.toList()
                }
            for (row in targetRows) {
                cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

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
