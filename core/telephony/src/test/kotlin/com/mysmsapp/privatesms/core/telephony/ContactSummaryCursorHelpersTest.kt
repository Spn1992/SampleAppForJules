package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.content.res.Resources
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.os.Build
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ContactSummaryCursorHelpersTest {
    private lateinit var resources: Resources

    @Before
    fun setUp() {
        resources = ApplicationProvider.getApplicationContext<Application>().resources
    }

    @Test
    fun `readContactSummary extracts Phone schema fields and preserves untrimmed photo and lookupKey`() {
        val cursor =
            MatrixCursor(
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                ),
            ).apply {
                addRow(
                    arrayOf<Any?>(
                        "  Ananya Sharma  ",
                        "+91 98201 44510",
                        "  content://photo/1  ",
                        "  lookup-key-1  ",
                        ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM,
                        "  Pager  ",
                    ),
                )
                moveToFirst()
            }

        cursor.use {
            val summary = it.readContactSummary(resources = resources, phoneNumber = "+91 98201 44510")

            assertEquals("Ananya Sharma", summary.displayName)
            assertEquals("+91 98201 44510", summary.phoneNumber)
            assertEquals("  content://photo/1  ", summary.photoThumbnailUri)
            assertEquals("  lookup-key-1  ", summary.lookupKey)
            assertEquals("Pager", summary.phoneTypeLabel)
        }
    }

    @Test
    fun `readContactSummary extracts PhoneLookup schema fields with standard phone type`() {
        val cursor =
            MatrixCursor(
                arrayOf(
                    ContactsContract.PhoneLookup.DISPLAY_NAME,
                    ContactsContract.PhoneLookup.NUMBER,
                    ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
                    ContactsContract.PhoneLookup.LOOKUP_KEY,
                    ContactsContract.PhoneLookup.TYPE,
                    ContactsContract.PhoneLookup.LABEL,
                ),
            ).apply {
                addRow(
                    arrayOf<Any?>(
                        "Rohan Mehta",
                        "+91 98112 77320",
                        "content://photo/2",
                        "lookup-key-2",
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                        null,
                    ),
                )
                moveToFirst()
            }

        cursor.use {
            val expectedLabel =
                ContactsContract.CommonDataKinds.Phone
                    .getTypeLabel(resources, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "")
                    .toString()
                    .trim()
            val summary =
                it.readContactSummary(
                    resources = resources,
                    phoneNumber = "+91 98112 77320",
                    displayName = "Rohan Mehta",
                    columns = PHONE_LOOKUP_COLUMNS,
                )

            assertEquals("Rohan Mehta", summary.displayName)
            assertEquals("+91 98112 77320", summary.phoneNumber)
            assertEquals("content://photo/2", summary.photoThumbnailUri)
            assertEquals("lookup-key-2", summary.lookupKey)
            assertEquals(expectedLabel, summary.phoneTypeLabel)
        }
    }

    @Test
    fun `handles SQL nulls and missing columns safely`() {
        val sqlNullCursor =
            MatrixCursor(
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                ),
            ).apply {
                addRow(arrayOf<Any?>(null, null, null, null, null))
                moveToFirst()
            }

        sqlNullCursor.use {
            assertNull(it.resolvePhoneTypeLabel(resources))
            val summary = it.readContactSummary(resources = resources, phoneNumber = "+15550001111")
            assertEquals("+15550001111", summary.displayName)
            assertNull(summary.photoThumbnailUri)
            assertNull(summary.lookupKey)
            assertNull(summary.phoneTypeLabel)
        }

        val missingColumnsCursor =
            MatrixCursor(arrayOf("unrelated")).apply {
                addRow(arrayOf("value"))
                moveToFirst()
            }

        missingColumnsCursor.use {
            assertNull(it.resolvePhoneTypeLabel(resources, PHONE_LOOKUP_COLUMNS))
            val summary =
                it.readContactSummary(
                    resources = resources,
                    phoneNumber = "+15550002222",
                    columns = PHONE_LOOKUP_COLUMNS,
                )
            assertEquals("+15550002222", summary.displayName)
            assertNull(summary.photoThumbnailUri)
            assertNull(summary.lookupKey)
            assertNull(summary.phoneTypeLabel)
        }
    }

    @Test
    fun `handles blank strings safely`() {
        val blankCursor =
            MatrixCursor(
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                ),
            ).apply {
                addRow(
                    arrayOf<Any?>(
                        "   ",
                        "   ",
                        "\t ",
                        ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM,
                        "   ",
                    ),
                )
                moveToFirst()
            }

        blankCursor.use {
            val summary = it.readContactSummary(resources = resources, phoneNumber = "+15550003333")
            assertEquals("+15550003333", summary.displayName)
            assertNull(summary.photoThumbnailUri)
            assertNull(summary.lookupKey)
            assertNull(summary.phoneTypeLabel)
        }
    }

    @Test
    fun `guards against custom CursorWrapper returning null when isNull is false`() {
        val backing =
            MatrixCursor(
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                ),
            ).apply {
                addRow(
                    arrayOf<Any?>(
                        "ignored",
                        "ignored",
                        "ignored",
                        ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM,
                        "ignored",
                    ),
                )
                moveToFirst()
            }
        val nullStringCursor =
            object : CursorWrapper(backing) {
                override fun isNull(columnIndex: Int): Boolean = false

                override fun getString(columnIndex: Int): String? = null
            }

        nullStringCursor.use {
            val expectedCustomFallback =
                ContactsContract.CommonDataKinds.Phone
                    .getTypeLabel(resources, ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM, "")
                    .toString()
                    .trim()
            val summary = it.readContactSummary(resources = resources, phoneNumber = "+15550004444")
            assertEquals("+15550004444", summary.displayName)
            assertNull(summary.photoThumbnailUri)
            assertNull(summary.lookupKey)
            assertEquals(expectedCustomFallback, summary.phoneTypeLabel)
        }
    }

    @Test
    fun `readContactSummary applies fallback when cursor fields are blank or missing`() {
        val fallback =
            ContactSummaryFallback(
                displayName = "Fallback Name",
                photoThumbnailUri = "content://fallback/photo",
                lookupKey = "fallback-lookup",
            )

        MatrixCursor(
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ),
        ).apply {
            addRow(arrayOf<Any?>("   ", " ", null))
            moveToFirst()
        }.use { cursor ->
            val summary =
                cursor.readContactSummary(
                    resources = resources,
                    phoneNumber = "+15550005555",
                    fallback = fallback,
                )
            assertEquals("Fallback Name", summary.displayName)
            assertEquals("content://fallback/photo", summary.photoThumbnailUri)
            assertEquals("fallback-lookup", summary.lookupKey)
        }

        MatrixCursor(arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME))
            .apply {
                addRow(arrayOf<Any?>(""))
                moveToFirst()
            }.use { cursor ->
                val summary =
                    cursor.readContactSummary(
                        resources = resources,
                        phoneNumber = "+15550006666",
                        fallback = ContactSummaryFallback(displayName = ""),
                    )
                assertEquals("+15550006666", summary.displayName)
            }
    }

    @Test
    fun `readContactSummary prefers cursor values over fallback`() {
        val fallback =
            ContactSummaryFallback(
                displayName = "Fallback Name",
                photoThumbnailUri = "content://fallback/photo",
                lookupKey = "fallback-lookup",
            )

        MatrixCursor(
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ),
        ).apply {
            addRow(arrayOf<Any?>("Primary Name", "content://primary/photo", "primary-lookup"))
            moveToFirst()
        }.use { cursor ->
            val summary =
                cursor.readContactSummary(
                    resources = resources,
                    phoneNumber = "+15550007777",
                    fallback = fallback,
                )
            assertEquals("Primary Name", summary.displayName)
            assertEquals("content://primary/photo", summary.photoThumbnailUri)
            assertEquals("primary-lookup", summary.lookupKey)
        }
    }

    @Test
    fun `resolvePhoneTypeLabel returns null when Resources throws during getTypeLabel`() {
        @Suppress("DEPRECATION")
        val failingResources =
            object : Resources(resources.assets, resources.displayMetrics, resources.configuration) {
                override fun getText(id: Int): CharSequence = throw Resources.NotFoundException("simulated failure")
            }

        MatrixCursor(
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
            ),
        ).apply {
            addRow(arrayOf<Any?>(ContactsContract.CommonDataKinds.Phone.TYPE_HOME, null))
            moveToFirst()
        }.use { cursor ->
            assertNull(cursor.resolvePhoneTypeLabel(failingResources))
        }
    }
}
