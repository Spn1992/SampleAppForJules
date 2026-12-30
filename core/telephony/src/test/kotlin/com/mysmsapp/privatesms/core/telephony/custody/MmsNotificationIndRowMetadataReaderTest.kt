package com.mysmsapp.privatesms.core.telephony.custody

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MmsNotificationIndRowMetadataReaderTest {
    private lateinit var app: Application
    private lateinit var provider: FakeMmsMetadataProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        provider =
            Robolectric.setupContentProvider(
                FakeMmsMetadataProvider::class.java,
                TEST_AUTHORITY,
            )
        provider.reset()
    }

    @Test
    fun `reads message type status and expiry with exact projection and closes cursor`() {
        val cursor =
            TrackingCursor(
                MatrixCursor(
                    arrayOf(
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.STATUS,
                        Telephony.Mms.EXPIRY,
                    ),
                ).apply {
                    addRow(
                        arrayOf<Any?>(
                            TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                            TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                            1_700_003_600L,
                        ),
                    )
                },
            )
        provider.queryHandler = { cursor }

        val result = readMmsNotificationIndRowMetadata(app, TEST_MMS_URI)

        assertEquals(
            MmsNotificationIndRowMetadata(
                pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                expirySeconds = 1_700_003_600L,
            ),
            result,
        )
        assertEquals(TEST_MMS_URI, provider.lastUri)
        assertArrayEquals(
            arrayOf(
                Telephony.Mms.MESSAGE_TYPE,
                Telephony.Mms.STATUS,
                Telephony.Mms.EXPIRY,
            ),
            provider.lastProjection,
        )
        assertNull(provider.lastSelection)
        assertNull(provider.lastSelectionArgs)
        assertNull(provider.lastSortOrder)
        assertTrue(cursor.closeCalled)
    }

    @Test
    fun `returns null status and expiry when values are SQL null or columns are missing`() {
        val sqlNullCursor =
            TrackingCursor(
                MatrixCursor(
                    arrayOf(
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.STATUS,
                        Telephony.Mms.EXPIRY,
                    ),
                ).apply {
                    addRow(arrayOf<Any?>(TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND, null, null))
                },
            )
        provider.queryHandler = { sqlNullCursor }

        val sqlNullResult = readMmsNotificationIndRowMetadata(app, TEST_MMS_URI)

        assertEquals(
            MmsNotificationIndRowMetadata(
                pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = null,
                expirySeconds = null,
            ),
            sqlNullResult,
        )
        assertTrue(sqlNullCursor.closeCalled)

        val missingColumnsCursor =
            TrackingCursor(
                MatrixCursor(arrayOf(Telephony.Mms.MESSAGE_TYPE)).apply {
                    addRow(arrayOf<Any?>(TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND))
                },
            )
        provider.queryHandler = { missingColumnsCursor }

        val missingColumnsResult = readMmsNotificationIndRowMetadata(app, TEST_MMS_URI)

        assertEquals(
            MmsNotificationIndRowMetadata(
                pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = null,
                expirySeconds = null,
            ),
            missingColumnsResult,
        )
        assertTrue(missingColumnsCursor.closeCalled)
    }

    @Test
    fun `returns null when context is null`() {
        assertNull(readMmsNotificationIndRowMetadata(null, TEST_MMS_URI))
    }

    @Test
    fun `returns null when query returns null cursor`() {
        provider.queryHandler = { null }

        assertNull(readMmsNotificationIndRowMetadata(app, TEST_MMS_URI))
    }

    @Test
    fun `returns null and closes cursor when cursor is empty`() {
        val emptyCursor =
            TrackingCursor(
                MatrixCursor(
                    arrayOf(
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.STATUS,
                        Telephony.Mms.EXPIRY,
                    ),
                ),
            )
        provider.queryHandler = { emptyCursor }

        assertNull(readMmsNotificationIndRowMetadata(app, TEST_MMS_URI))
        assertTrue(emptyCursor.closeCalled)
    }

    @Test
    fun `returns null and closes cursor when message type column is missing`() {
        val cursor =
            TrackingCursor(
                MatrixCursor(arrayOf(Telephony.Mms.STATUS, Telephony.Mms.EXPIRY)).apply {
                    addRow(arrayOf<Any?>(TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE, 1_700_000_000L))
                },
            )
        provider.queryHandler = { cursor }

        assertNull(readMmsNotificationIndRowMetadata(app, TEST_MMS_URI))
        assertTrue(cursor.closeCalled)
    }

    @Test
    fun `returns null and closes cursor when message type value is null`() {
        val cursor =
            TrackingCursor(
                MatrixCursor(
                    arrayOf(
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.STATUS,
                        Telephony.Mms.EXPIRY,
                    ),
                ).apply {
                    addRow(
                        arrayOf<Any?>(
                            null,
                            TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE,
                            1_700_000_000L,
                        ),
                    )
                },
            )
        provider.queryHandler = { cursor }

        assertNull(readMmsNotificationIndRowMetadata(app, TEST_MMS_URI))
        assertTrue(cursor.closeCalled)
    }

    @Test
    fun `returns null on non-cancellation throwable from query and cursor read`() {
        provider.queryHandler = { throw SecurityException("provider denied") }

        assertNull(readMmsNotificationIndRowMetadata(app, TEST_MMS_URI))

        val throwingCursor =
            ThrowingReadCursor(
                MatrixCursor(arrayOf(Telephony.Mms.MESSAGE_TYPE)).apply {
                    addRow(arrayOf<Any?>(TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND))
                },
                throwable = IllegalStateException("corrupt cursor"),
            )
        provider.queryHandler = { throwingCursor }

        assertNull(readMmsNotificationIndRowMetadata(app, TEST_MMS_URI))
        assertTrue(throwingCursor.closeCalled)
    }

    @Test
    fun `rethrows CancellationException from query and closes cursor on CancellationException during read`() {
        val queryCancellation = CancellationException("query cancelled")
        provider.queryHandler = { throw queryCancellation }

        try {
            readMmsNotificationIndRowMetadata(app, TEST_MMS_URI)
            fail("Expected CancellationException to be rethrown")
        } catch (caught: CancellationException) {
            assertSame(queryCancellation, caught)
        }

        val readCancellation = CancellationException("cursor read cancelled")
        val cancellingCursor =
            ThrowingReadCursor(
                MatrixCursor(arrayOf(Telephony.Mms.MESSAGE_TYPE)).apply {
                    addRow(arrayOf<Any?>(TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND))
                },
                throwable = readCancellation,
            )
        provider.queryHandler = { cancellingCursor }

        try {
            readMmsNotificationIndRowMetadata(app, TEST_MMS_URI)
            fail("Expected CancellationException to be rethrown")
        } catch (caught: CancellationException) {
            assertSame(readCancellation, caught)
        }
        assertTrue(cancellingCursor.closeCalled)
    }

    private open class TrackingCursor(
        wrapped: Cursor,
    ) : CursorWrapper(wrapped) {
        var closeCalled: Boolean = false
            private set

        override fun close() {
            closeCalled = true
            super.close()
        }
    }

    private class ThrowingReadCursor(
        wrapped: Cursor,
        private val throwable: Throwable,
    ) : TrackingCursor(wrapped) {
        override fun getInt(columnIndex: Int): Int = throw throwable
    }

    class FakeMmsMetadataProvider : ContentProvider() {
        var queryHandler: () -> Cursor? = { null }
        var lastUri: Uri? = null
        var lastProjection: Array<out String>? = null
        var lastSelection: String? = null
        var lastSelectionArgs: Array<out String>? = null
        var lastSortOrder: String? = null

        fun reset() {
            queryHandler = { null }
            lastUri = null
            lastProjection = null
            lastSelection = null
            lastSelectionArgs = null
            lastSortOrder = null
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            lastUri = uri
            lastProjection = projection?.copyOf()
            lastSelection = selection
            lastSelectionArgs = selectionArgs?.copyOf()
            lastSortOrder = sortOrder
            return queryHandler.invoke()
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

    private companion object {
        private const val TEST_AUTHORITY = "test.mms.notification.metadata"
        private val TEST_MMS_URI: Uri = Uri.parse("content://$TEST_AUTHORITY/42")
    }
}
