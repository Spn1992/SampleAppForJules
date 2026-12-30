package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContactsResolverListAllTest {
    private lateinit var app: Application
    private lateinit var provider: FakeAllContactsProvider
    private lateinit var resolver: AndroidContactsResolver

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        provider =
            Robolectric.setupContentProvider(
                FakeAllContactsProvider::class.java,
                ContactsContract.AUTHORITY,
            )
        resolver = AndroidContactsResolver(app)
    }

    @Test
    fun `listAllContacts returns empty and skips provider queries when READ_CONTACTS is denied`() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)

        assertTrue(resolver.listAllContacts().isEmpty())
        assertEquals(0, provider.queryCount)
    }

    @Test
    fun `listAllContacts sorts alphabetically, skips blank numbers, and preserves multi-number contacts`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider.rows +=
            listOf(
                FakePhoneRow("Zoya Khan", "+91 98201 00001", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-zoya"),
                FakePhoneRow(
                    "aarav sharma",
                    "+91 98201 00002",
                    "content://photo/1",
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-aarav",
                ),
                FakePhoneRow("No Number", "   ", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-empty"),
                FakePhoneRow(
                    "Meera Nair",
                    "+91 98112 77320",
                    "content://photo/2",
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-meera",
                ),
                FakePhoneRow(
                    "Meera Nair",
                    "9811277320",
                    "content://photo/2",
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-meera",
                ),
                FakePhoneRow(
                    "Meera Nair",
                    "+91 98112 99000",
                    "content://photo/2",
                    ContactsContract.CommonDataKinds.Phone.TYPE_WORK,
                    "k-meera",
                ),
            )

        val contacts = resolver.listAllContacts()

        assertEquals(4, contacts.size)
        assertEquals(
            listOf("aarav sharma", "Meera Nair", "Meera Nair", "Zoya Khan"),
            contacts.map { it.displayName },
        )
        val meeraNumbers = contacts.filter { it.displayName == "Meera Nair" }.map { it.phoneNumber }
        assertEquals(listOf("+91 98112 77320", "+91 98112 99000"), meeraNumbers)
    }

    @Test
    fun `listAllContacts respects limit parameter`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider.rows +=
            listOf(
                FakePhoneRow("Alice", "+15550001111", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-1"),
                FakePhoneRow("Bob", "+15550002222", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-2"),
                FakePhoneRow("Carol", "+15550003333", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-3"),
            )

        assertTrue(resolver.listAllContacts(limit = 0).isEmpty())
        val limited = resolver.listAllContacts(limit = 2)
        assertEquals(2, limited.size)
    }

    @Test
    fun `listAllContacts caches snapshot for current generation and covers smaller limits`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider.rows +=
            listOf(
                FakePhoneRow("Alice", "+15550001111", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-1"),
                FakePhoneRow("Bob", "+15550002222", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-2"),
                FakePhoneRow("Carol", "+15550003333", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-3"),
            )

        val first = resolver.listAllContacts()
        val second = resolver.listAllContacts()
        val smallerLimit = resolver.listAllContacts(limit = 2)

        assertEquals(1, provider.phoneQueryCount)
        assertEquals(first, second)
        assertEquals(listOf("Alice", "Bob"), smallerLimit.map { it.displayName })

        val largerLimit = resolver.listAllContacts(limit = ContactsResolver.DEFAULT_LIST_ALL_CONTACTS_LIMIT + 1)
        assertEquals(2, provider.phoneQueryCount)
        assertEquals(3, largerLimit.size)
    }

    @Test
    fun `listAllContacts invalidates cache on clearCache`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider.rows +=
            FakePhoneRow("Alice", "+15550001111", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-1")

        assertEquals(1, resolver.listAllContacts().size)
        assertEquals(1, provider.phoneQueryCount)

        provider.rows +=
            FakePhoneRow("Bob", "+15550002222", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-2")
        resolver.clearCache()

        val refreshed = resolver.listAllContacts()
        assertEquals(2, provider.phoneQueryCount)
        assertEquals(listOf("Alice", "Bob"), refreshed.map { it.displayName })
    }

    @Test
    fun `listAllContacts invalidates cache on contactsObserver change even when lookupCache misses`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider.rows +=
            listOf(
                FakePhoneRow("Alice", "+15550001111", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-1"),
                FakePhoneRow("Bob", "+15550002222", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-2"),
            )

        // Populate lookupCache with Alice so lookupCache is non-empty when an unrelated change arrives
        resolver.lookupByPhoneNumber("+15550001111")
        assertEquals(2, resolver.listAllContacts().size)
        val queriesBeforeChange = provider.phoneQueryCount
        val generationBeforeChange = resolver.cacheGeneration

        provider.rows +=
            FakePhoneRow("Carol", "+15550003333", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-3")
        app.contentResolver.notifyChange(ContactsContract.Contacts.CONTENT_URI, null)
        shadowOf(resolver.observerLooper).idleFor(Duration.ofMillis(500L))

        assertTrue(resolver.cacheGeneration > generationBeforeChange)
        val refreshed = resolver.listAllContacts()
        assertEquals(queriesBeforeChange + 1, provider.phoneQueryCount)
        assertEquals(listOf("Alice", "Bob", "Carol"), refreshed.map { it.displayName })
    }

    @Test
    fun `listAllContacts returns empty without leaking cache when READ_CONTACTS is revoked`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider.rows +=
            FakePhoneRow("Alice", "+15550001111", null, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, "k-1")
        assertEquals(1, resolver.listAllContacts().size)

        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertTrue(resolver.listAllContacts().isEmpty())
    }

    internal data class FakePhoneRow(
        val displayName: String,
        val number: String,
        val photoUri: String?,
        val type: Int,
        val lookupKey: String,
    )

    internal class FakeAllContactsProvider : ContentProvider() {
        val rows = mutableListOf<FakePhoneRow>()
        var queryCount: Int = 0
        var phoneQueryCount: Int = 0

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queryCount++
            if (uri == ContactsContract.CommonDataKinds.Phone.CONTENT_URI) {
                phoneQueryCount++
            }
            if (uri == ContactsContract.Contacts.CONTENT_URI) {
                return MatrixCursor(arrayOf(ContactsContract.Contacts.LOOKUP_KEY))
            }
            val columns =
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                    ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                )
            return MatrixCursor(columns).apply {
                for (row in rows) {
                    addRow(arrayOf<Any?>(row.displayName, row.number, row.photoUri, row.type, null, row.lookupKey))
                }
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
}
