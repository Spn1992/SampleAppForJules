package com.mysmsapp.privatesms.core.telephony

import android.database.CursorWrapper
import android.database.MatrixCursor
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class CursorExtensionsTest {
    @Test
    fun `returns present values for index and column-name overloads`() {
        MatrixCursor(arrayOf("str_col", "int_col", "long_col")).use { cursor ->
            cursor.addRow(arrayOf<Any?>("hello", 42, 9_876_543_210L))
            cursor.moveToFirst()

            assertEquals("hello", cursor.getStringOrNull(0))
            assertEquals("hello", cursor.getStringOrEmpty(0))
            assertEquals(42, cursor.getIntOrNull(1))
            assertEquals(42, cursor.getIntOrDefault(1, -1))
            assertEquals(9_876_543_210L, cursor.getLongOrNull(2))
            assertEquals(9_876_543_210L, cursor.getLongOrDefault(2, -1L))

            assertEquals("hello", cursor.getStringOrNull("str_col"))
            assertEquals("hello", cursor.getStringOrEmpty("str_col"))
            assertEquals(42, cursor.getIntOrNull("int_col"))
            assertEquals(42, cursor.getIntOrDefault("int_col", -1))
            assertEquals(9_876_543_210L, cursor.getLongOrNull("long_col"))
            assertEquals(9_876_543_210L, cursor.getLongOrDefault("long_col", -1L))
        }
    }

    @Test
    fun `returns null or defaults for SQL null values`() {
        MatrixCursor(arrayOf("str_col", "int_col", "long_col")).use { cursor ->
            cursor.addRow(arrayOf<Any?>(null, null, null))
            cursor.moveToFirst()

            assertNull(cursor.getStringOrNull(0))
            assertEquals("", cursor.getStringOrEmpty(0))
            assertNull(cursor.getIntOrNull(1))
            assertEquals(7, cursor.getIntOrDefault(1, 7))
            assertNull(cursor.getLongOrNull(2))
            assertEquals(99L, cursor.getLongOrDefault(2, 99L))

            assertNull(cursor.getStringOrNull("str_col"))
            assertEquals("", cursor.getStringOrEmpty("str_col"))
            assertNull(cursor.getIntOrNull("int_col"))
            assertEquals(7, cursor.getIntOrDefault("int_col", 7))
            assertNull(cursor.getLongOrNull("long_col"))
            assertEquals(99L, cursor.getLongOrDefault("long_col", 99L))
        }
    }

    @Test
    fun `returns null or defaults for missing column names`() {
        MatrixCursor(arrayOf("existing")).use { cursor ->
            cursor.addRow(arrayOf("value"))
            cursor.moveToFirst()

            assertNull(cursor.getStringOrNull("missing_str"))
            assertEquals("", cursor.getStringOrEmpty("missing_str"))
            assertNull(cursor.getIntOrNull("missing_int"))
            assertEquals(-3, cursor.getIntOrDefault("missing_int", -3))
            assertNull(cursor.getLongOrNull("missing_long"))
            assertEquals(123L, cursor.getLongOrDefault("missing_long", 123L))
        }
    }

    @Test
    fun `returns null or defaults for negative column indices`() {
        MatrixCursor(arrayOf("str_col", "int_col", "long_col")).use { cursor ->
            cursor.addRow(arrayOf<Any?>("hello", 42, 9_876_543_210L))
            cursor.moveToFirst()

            for (negativeIndex in listOf(-1, -5)) {
                assertNull(cursor.getStringOrNull(negativeIndex))
                assertEquals("", cursor.getStringOrEmpty(negativeIndex))
                assertNull(cursor.getIntOrNull(negativeIndex))
                assertEquals(11, cursor.getIntOrDefault(negativeIndex, 11))
                assertNull(cursor.getLongOrNull(negativeIndex))
                assertEquals(456L, cursor.getLongOrDefault(negativeIndex, 456L))
            }
        }
    }

    @Test
    fun `getStringOrEmpty guards against custom Cursor returning null when isNull is false`() {
        val backing =
            MatrixCursor(arrayOf("str_col")).apply {
                addRow(arrayOf("ignored"))
                moveToFirst()
            }
        val nullReturningCursor =
            object : CursorWrapper(backing) {
                override fun isNull(columnIndex: Int): Boolean = false

                override fun getString(columnIndex: Int): String? = null
            }

        nullReturningCursor.use { cursor ->
            assertNull(cursor.getStringOrNull(0))
            assertNull(cursor.getStringOrNull("str_col"))
            assertEquals("", cursor.getStringOrEmpty(0))
            assertEquals("", cursor.getStringOrEmpty("str_col"))
        }
    }
}
