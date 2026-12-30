package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@Suppress("TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContactsResolverTest {
    private lateinit var app: Application
    private lateinit var contactsProvider: FakeContactsProvider
    private lateinit var resolver: AndroidContactsResolver

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        contactsProvider =
            Robolectric.setupContentProvider(
                FakeContactsProvider::class.java,
                ContactsContract.AUTHORITY,
            )
        resolver = AndroidContactsResolver(app)
    }

    @Test
    fun `lookupByPhoneNumber returns null and skips queries when READ_CONTACTS is denied`() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)

        assertFalse(resolver.hasReadContactsPermission())
        assertNull(resolver.lookupByPhoneNumber("+91 98201 44510"))
        assertTrue(resolver.searchContacts("Anan").isEmpty())
        assertTrue(resolver.queryContactLabels().isEmpty())
        assertEquals(0, contactsProvider.queryCount)
    }

    @Test
    fun `queryContactLabels returns non-empty Android labels sorted by title with deduplicated members`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        seedContactLabelFixtures()

        val labels = resolver.queryContactLabels()
        assertEquals(2, labels.size)
        assertEquals("Family", labels[0].title)
        assertEquals(11L, labels[0].groupId)
        assertEquals(2, labels[0].memberCount)
        assertEquals(listOf("+91 98201 44510", "+91 98112 77320"), labels[0].members.map { it.phoneNumber })

        assertEquals("Work Team", labels[1].title)
        assertEquals(10L, labels[1].groupId)
        assertEquals(2, labels[1].memberCount)
        assertEquals(listOf("+91 98112 77320", "+91 99001 99887"), labels[1].members.map { it.phoneNumber })
    }

    private fun seedContactLabelFixtures() {
        contactsProvider.groupRows +=
            listOf(
                FakeGroupRow(groupId = 10L, title = "Work Team"),
                FakeGroupRow(groupId = 11L, title = "Family"),
                FakeGroupRow(groupId = 12L, title = "Empty Label"),
                FakeGroupRow(groupId = 13L, title = "Deleted Label", deleted = 1),
                FakeGroupRow(groupId = 14L, title = "My Contacts", autoAdd = 1),
            )
        contactsProvider.groupMemberships +=
            listOf(
                FakeGroupMembership(groupId = 11L, contactId = "101"),
                FakeGroupMembership(groupId = 11L, contactId = "102"),
                FakeGroupMembership(groupId = 10L, contactId = "102"),
                FakeGroupMembership(groupId = 10L, contactId = "103"),
                FakeGroupMembership(groupId = 13L, contactId = "101"),
                FakeGroupMembership(groupId = 14L, contactId = "101"),
            )
        contactsProvider.phoneRows +=
            listOf(
                FakeContactRow(
                    "101",
                    "Ananya Sharma",
                    "+91 98201 44510",
                    null,
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-101",
                ),
                FakeContactRow(
                    "102",
                    "Anand Verma",
                    "+91 98112 77320",
                    "content://photo/102",
                    ContactsContract.CommonDataKinds.Phone.TYPE_WORK,
                    "k-102",
                ),
                FakeContactRow(
                    "102",
                    "Anand Verma",
                    "9811277320",
                    "content://photo/102",
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-102",
                ),
                FakeContactRow("103", "Rohan Kulkarni", "+91 99001 99887", null, ContactsContract.CommonDataKinds.Phone.TYPE_HOME, "k-103"),
            )
    }

    @Test
    fun `lookupByPhoneNumber resolves contact, caches lookup, and skips DLT headers`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        contactsProvider.phoneLookupEntries["9820144510"] =
            FakeContactRow(
                contactId = "101",
                displayName = "Ananya Sharma",
                number = "+91 98201 44510",
                photoUri = "content://com.android.contacts/contacts/101/photo",
                type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                lookupKey = "k-101",
            )

        // Alphanumeric TRAI DLT senders and 4-digit short codes must never hit PhoneLookup
        assertNull(resolver.lookupByPhoneNumber("VM-HDFCBK-T"))
        assertNull(resolver.lookupByPhoneNumber("AX-HDFCBK-S"))
        assertNull(resolver.lookupByPhoneNumber("AD-AIRTEL-S"))
        assertNull(resolver.lookupByPhoneNumber("1909"))
        assertEquals(0, contactsProvider.queryCount)

        // First lookup hits provider
        val first = resolver.lookupByPhoneNumber("+91 98201 44510")
        assertNotNull(first)
        assertEquals("Ananya Sharma", first!!.displayName)
        assertEquals("content://com.android.contacts/contacts/101/photo", first.photoThumbnailUri)
        assertEquals("AS", first.avatarInitials)
        assertEquals(1, contactsProvider.queryCount)

        // Second lookup with different formatting hits in-memory cache
        val second = resolver.lookupByPhoneNumber("9820144510")
        assertEquals(first, second)
        assertEquals(1, contactsProvider.queryCount)

        // Revoking READ_CONTACTS immediately stops returning cached contact data
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertNull(resolver.lookupByPhoneNumber("+91 98201 44510"))
    }

    @Test
    fun `searchContacts matches by name and number and deduplicates results`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        contactsProvider.phoneRows +=
            listOf(
                FakeContactRow(
                    "101",
                    "Ananya Sharma",
                    "+91 98201 44510",
                    null,
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-101",
                ),
                FakeContactRow(
                    "101",
                    "Ananya Sharma",
                    "+91 98201 44510",
                    null,
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-101",
                ),
                FakeContactRow(
                    "102",
                    "Anand Verma",
                    "+91 98112 77320",
                    "content://photo/102",
                    ContactsContract.CommonDataKinds.Phone.TYPE_WORK,
                    "k-102",
                ),
                FakeContactRow(
                    "103",
                    "Rohan Kulkarni",
                    "+91 99001 99887",
                    null,
                    ContactsContract.CommonDataKinds.Phone.TYPE_HOME,
                    "k-103",
                ),
            )

        val byName = resolver.searchContacts("Anan", limit = 5)
        assertEquals(2, byName.size)
        assertEquals("Ananya Sharma", byName[0].displayName)
        assertEquals("Anand Verma", byName[1].displayName)
        assertEquals("content://photo/102", byName[1].photoThumbnailUri)

        val byDigits = resolver.searchContacts("99887", limit = 5)
        assertEquals(1, byDigits.size)
        assertEquals("Rohan Kulkarni", byDigits.single().displayName)
    }

    @Test
    fun `resolveContactFromPickedUri returns all distinct numbers for a multi-number contact`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        contactsProvider.phoneRows +=
            listOf(
                FakeContactRow(
                    "201",
                    "Anand Verma",
                    "+91 98112 77320",
                    "content://photo/201",
                    ContactsContract.CommonDataKinds.Phone.TYPE_WORK,
                    "k-201",
                ),
                FakeContactRow(
                    "201",
                    "Anand Verma",
                    "+91 98112 00001",
                    "content://photo/201",
                    ContactsContract.CommonDataKinds.Phone.TYPE_HOME,
                    "k-201",
                ),
                FakeContactRow(
                    "202",
                    "Other Person",
                    "+91 90000 00000",
                    null,
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    "k-202",
                ),
            )

        val pickedUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "201")
        val resolved = resolver.resolveContactFromPickedUri(pickedUri)
        assertEquals(2, resolved.size)
        assertEquals(listOf("+91 98112 77320", "+91 98112 00001"), resolved.map { it.phoneNumber })
    }

    @Test
    fun `resolveContactFromPickedUri resolves direct phone data URI without READ_CONTACTS permission`() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        contactsProvider.phoneRows +=
            listOf(
                FakeContactRow(
                    contactId = "301",
                    displayName = "Meera Nair",
                    number = "+91 98112 77320",
                    photoUri = "content://photo/301",
                    type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    lookupKey = "k-301",
                    dataId = "501",
                ),
                FakeContactRow(
                    contactId = "301",
                    displayName = "Meera Nair",
                    number = "+91 98112 00099",
                    photoUri = "content://photo/301",
                    type = ContactsContract.CommonDataKinds.Phone.TYPE_WORK,
                    lookupKey = "k-301",
                    dataId = "502",
                ),
            )

        val phoneDataUri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, "501")
        val resolved = resolver.resolveContactFromPickedUri(phoneDataUri)
        assertEquals(1, resolved.size)
        assertEquals("Meera Nair", resolved.single().displayName)
        assertEquals("+91 98112 77320", resolved.single().phoneNumber)
        assertEquals("content://photo/301", resolved.single().photoThumbnailUri)
        assertEquals("k-301", resolved.single().lookupKey)

        // Contact-level URI still returns empty when READ_CONTACTS is denied
        val contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "301")
        assertTrue(resolver.resolveContactFromPickedUri(contactUri).isEmpty())
    }

    @Test
    fun `ContactSummary formatAsPlainText formats display name and number and handles blank names`() {
        assertEquals(
            "Ananya Sharma: +91 98201 44510",
            ContactSummary(displayName = "Ananya Sharma", phoneNumber = "+91 98201 44510").formatAsPlainText(),
        )
        assertEquals(
            "+91 98201 44510",
            ContactSummary(displayName = "", phoneNumber = "+91 98201 44510").formatAsPlainText(),
        )
        assertEquals(
            "+91 98201 44510",
            ContactSummary(displayName = "   ", phoneNumber = "  +91 98201 44510  ").formatAsPlainText(),
        )
        assertEquals(
            "+91 98201 44510",
            ContactSummary(displayName = "+91 98201 44510", phoneNumber = "+91 98201 44510").formatAsPlainText(),
        )
        assertEquals(
            "",
            ContactSummary(displayName = "No Phone", phoneNumber = "   ").formatAsPlainText(),
        )
    }

    @Test
    fun `ContentResolverTelephonyInboxThreadLoader resolves saved contact names and preserves DLT senders`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(FakeSmsProvider::class.java, "sms")
            val now = 1_765_000_000_000L
            smsProvider.addSmsRow(
                FakeSmsRow(
                    id = 1L,
                    threadId = 10L,
                    address = "+91 98201 44510",
                    body = "See you at 6 PM!",
                    date = now,
                    read = 0,
                ),
            )
            smsProvider.addSmsRow(
                FakeSmsRow(
                    id = 2L,
                    threadId = 11L,
                    address = "VM-HDFCBK-T",
                    body = "482910 is your OTP for HDFC Bank login.",
                    date = now - 60_000L,
                    read = 1,
                ),
            )

            val fakeContactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address.contains("98201")) {
                            ContactSummary(
                                displayName = "Ananya Sharma",
                                phoneNumber = "+91 98201 44510",
                                photoThumbnailUri = "content://contacts/photo/1",
                            )
                        } else {
                            null
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val guard =
                TelephonyAccessGuard(
                    onboardingStateStore =
                        object : OnboardingStateStore {
                            override val completionState =
                                kotlinx.coroutines.flow.MutableStateFlow<OnboardingCompletionState>(
                                    OnboardingCompletionState.Completed,
                                )

                            override suspend fun markOnboardingCompleted() = Unit

                            override fun isOnboardingCompletedSync(): Boolean = true
                        },
                    smsRoleController =
                        object : SmsRoleController {
                            override val packageName: String = app.packageName
                            override val sdkInt: Int = 34

                            override fun isSmsRoleAvailable(): Boolean = true

                            override fun isSmsRoleHeld(): Boolean = true

                            override fun isNotificationsPermissionGranted(): Boolean = true

                            override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                            override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
                        },
                )

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = fakeContactsResolver,
                )

            val threads = loader.loadThreadsReadOnly()
            assertEquals(2, threads.size)

            val personalThread = threads.first { it.threadId == 10L }
            assertEquals("+91 98201 44510", personalThread.senderAddress)
            assertEquals("Ananya Sharma", personalThread.displayTitle)
            assertEquals("AS", personalThread.avatarInitials)
            assertEquals("content://contacts/photo/1", personalThread.contactPhotoUri)
            assertEquals(SmsCategory.PERSONAL, personalThread.category)

            val dltThread = threads.first { it.threadId == 11L }
            assertEquals("VM-HDFCBK-T", dltThread.senderAddress)
            assertEquals("VM-HDFCBK-T", dltThread.displayTitle)
            assertNull(dltThread.contactPhotoUri)
            assertEquals(SmsCategory.TRANSACTIONS, dltThread.category)
        }

    @Test
    fun `searchContactsCancellable cancels CancellationSignal and throws CancellationException`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val queryStarted = CountDownLatch(1)
            val signalCancelled = CountDownLatch(1)
            val capturedSignal = AtomicReference<CancellationSignal?>(null)
            val caughtException = AtomicReference<Throwable?>(null)

            contactsProvider.onPhoneSearchQuery = { signal ->
                capturedSignal.set(signal)
                signal?.setOnCancelListener { signalCancelled.countDown() }
                queryStarted.countDown()
                signalCancelled.await(3, TimeUnit.SECONDS)
                signal?.throwIfCanceled()
                null
            }

            val job =
                launch(Dispatchers.IO) {
                    try {
                        resolver.searchContactsCancellable("Anan", limit = 5)
                    } catch (ce: CancellationException) {
                        caughtException.set(ce)
                        throw ce
                    }
                }

            assertTrue("Expected query to start", queryStarted.await(3, TimeUnit.SECONDS))
            job.cancel()
            assertTrue("Expected CancellationSignal.cancel() to fire", signalCancelled.await(3, TimeUnit.SECONDS))
            job.join()

            assertNotNull(capturedSignal.get())
            assertTrue(capturedSignal.get()!!.isCanceled)
            assertTrue(caughtException.get() is CancellationException)
        }

    @Test
    fun `searchContactsCancellable stops cursor scanning when CancellationSignal is cancelled`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val rows =
                (1..6).map { idx ->
                    FakeContactRow(
                        contactId = "${400 + idx}",
                        displayName = "Ananya $idx",
                        number = "+91 98201 0000$idx",
                        photoUri = null,
                        type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                        lookupKey = "k-${400 + idx}",
                    )
                }
            val moveToNextCalls = AtomicInteger(0)
            contactsProvider.onPhoneSearchQuery = { signal ->
                val backing = buildPhoneMatrixCursor(rows)
                object : CursorWrapper(backing) {
                    override fun moveToNext(): Boolean {
                        val callIndex = moveToNextCalls.incrementAndGet()
                        if (callIndex == 2) {
                            signal?.cancel()
                        }
                        return super.moveToNext()
                    }
                }
            }

            var cancelled = false
            try {
                resolver.searchContactsCancellable("Ananya", limit = 6)
            } catch (_: CancellationException) {
                cancelled = true
            }

            assertTrue("Expected CancellationException when cursor scan is cancelled", cancelled)
            assertEquals(2, moveToNextCalls.get())
        }

    private fun buildPhoneMatrixCursor(rows: List<FakeContactRow>): MatrixCursor =
        MatrixCursor(
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ),
        ).apply {
            for (row in rows) {
                addRow(
                    arrayOf<Any?>(
                        row.contactId,
                        row.displayName,
                        row.number,
                        row.photoUri,
                        row.type,
                        null,
                        row.lookupKey,
                    ),
                )
            }
        }

    data class FakeContactRow(
        val contactId: String,
        val displayName: String,
        val number: String,
        val photoUri: String?,
        val type: Int,
        val lookupKey: String,
        val dataId: String? = null,
    )

    data class FakeGroupRow(
        val groupId: Long,
        val title: String,
        val deleted: Int = 0,
        val autoAdd: Int = 0,
    )

    data class FakeGroupMembership(
        val groupId: Long,
        val contactId: String,
    )

    class FakeContactsProvider : ContentProvider() {
        var queryCount: Int = 0
        var onPhoneSearchQuery: ((CancellationSignal?) -> Cursor?)? = null
        val phoneLookupEntries = LinkedHashMap<String, FakeContactRow>()
        val phoneRows = ArrayList<FakeContactRow>()
        val groupRows = ArrayList<FakeGroupRow>()
        val groupMemberships = ArrayList<FakeGroupMembership>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
            cancellationSignal: CancellationSignal?,
        ): Cursor? {
            if (onPhoneSearchQuery != null &&
                uri.toString().startsWith(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                        .toString(),
                )
            ) {
                queryCount += 1
                return onPhoneSearchQuery!!.invoke(cancellationSignal)
            }
            cancellationSignal?.throwIfCanceled()
            return query(uri, projection, selection, selectionArgs, sortOrder)
        }

        @Suppress("LongMethod")
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            queryCount += 1
            val uriStr = uri.toString()
            return when {
                uriStr.startsWith(ContactsContract.PhoneLookup.CONTENT_FILTER_URI.toString()) ->
                    queryPhoneLookup(uri)
                uriStr.startsWith(ContactsContract.Groups.CONTENT_URI.toString()) ->
                    queryGroups()
                uriStr.startsWith(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                        .toString(),
                ) ->
                    queryPhoneData(uri, selection, selectionArgs)
                uriStr.startsWith(ContactsContract.Data.CONTENT_URI.toString()) ->
                    queryGroupMembershipData(selectionArgs)
                uriStr.startsWith(ContactsContract.Contacts.CONTENT_URI.toString()) ->
                    if (selection?.contains(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP) == true) {
                        null
                    } else {
                        queryContactById(uri)
                    }
                else -> MatrixCursor(projection ?: arrayOf("_id"))
            }
        }

        private fun queryGroups(): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
                        ContactsContract.Groups._ID,
                        ContactsContract.Groups.TITLE,
                        ContactsContract.Groups.DELETED,
                        ContactsContract.Groups.AUTO_ADD,
                    ),
                )
            for (row in groupRows) {
                cursor.addRow(arrayOf<Any?>(row.groupId, row.title, row.deleted, row.autoAdd))
            }
            return cursor
        }

        private fun queryGroupMembershipData(selectionArgs: Array<out String>?): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
                        ContactsContract.Data.CONTACT_ID,
                        ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID,
                    ),
                )
            val wantedGroupIds =
                selectionArgs
                    ?.drop(1)
                    ?.mapNotNull { it.toLongOrNull() }
                    ?.toSet()
                    .orEmpty()
            for (row in groupMemberships) {
                if (wantedGroupIds.isEmpty() || row.groupId in wantedGroupIds) {
                    cursor.addRow(arrayOf<Any?>(row.contactId, row.groupId))
                }
            }
            return cursor
        }

        private fun queryPhoneLookup(uri: Uri): Cursor {
            val encoded = uri.lastPathSegment.orEmpty()
            val digits = encoded.filter { it.isDigit() }.takeLast(10)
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
                )
            phoneLookupEntries[digits]?.let { row ->
                cursor.addRow(arrayOf<Any?>(row.displayName, row.number, row.photoUri, row.lookupKey, row.type, null))
            }
            return cursor
        }

        private fun queryPhoneData(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                        ContactsContract.CommonDataKinds.Phone.TYPE,
                        ContactsContract.CommonDataKinds.Phone.LABEL,
                        ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    ),
                )
            val itemDataId = uri.lastPathSegment.takeIf { uri != ContactsContract.CommonDataKinds.Phone.CONTENT_URI }
            val filtered =
                when {
                    itemDataId != null -> phoneRows.filter { it.dataId == itemDataId }
                    selection?.contains(ContactsContract.CommonDataKinds.Phone.CONTACT_ID) == true &&
                        !selectionArgs.isNullOrEmpty() -> {
                        val targetIds = selectionArgs.toSet()
                        phoneRows.filter { it.contactId in targetIds }
                    }
                    selection?.contains(" IN (") == true && !selectionArgs.isNullOrEmpty() -> {
                        val argDigits =
                            selectionArgs
                                .mapNotNull { arg -> arg.filter { it.isDigit() }.takeLast(10).takeIf { it.isNotEmpty() } }
                                .toSet()
                        val allRows =
                            if (phoneRows.isNotEmpty()) {
                                phoneRows + phoneLookupEntries.values
                            } else {
                                phoneLookupEntries.values.toList()
                            }
                        allRows.filter { row ->
                            val rowDigits = row.number.filter { it.isDigit() }.takeLast(10)
                            rowDigits in argDigits
                        }
                    }
                    else -> phoneRows
                }
            for (row in filtered) {
                cursor.addRow(
                    arrayOf<Any?>(
                        row.contactId,
                        row.displayName,
                        row.number,
                        row.photoUri,
                        row.type,
                        null,
                        row.lookupKey,
                    ),
                )
            }
            return cursor
        }

        private fun queryContactById(uri: Uri): Cursor {
            val contactId = uri.lastPathSegment.orEmpty()
            val cursor =
                MatrixCursor(
                    arrayOf(
                        ContactsContract.Contacts._ID,
                        ContactsContract.Contacts.DISPLAY_NAME,
                        ContactsContract.Contacts.PHOTO_THUMBNAIL_URI,
                        ContactsContract.Contacts.LOOKUP_KEY,
                    ),
                )
            phoneRows.firstOrNull { it.contactId == contactId }?.let { row ->
                cursor.addRow(arrayOf(row.contactId, row.displayName, row.photoUri, row.lookupKey))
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

    data class FakeSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val read: Int,
    )

    class FakeSmsProvider : ContentProvider() {
        private val rows = ArrayList<Array<Any?>>()

        fun addSmsRow(row: FakeSmsRow) {
            rows +=
                arrayOf(
                    row.id,
                    row.threadId,
                    row.address,
                    row.body,
                    row.date,
                    row.date,
                    row.read,
                    Telephony.Sms.MESSAGE_TYPE_INBOX,
                    -1,
                )
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
                        Telephony.Sms._ID,
                        Telephony.Sms.THREAD_ID,
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.DATE,
                        Telephony.Sms.DATE_SENT,
                        Telephony.Sms.READ,
                        Telephony.Sms.TYPE,
                        Telephony.Sms.SUBSCRIPTION_ID,
                    ),
                )
            val minId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
            for (row in rows) {
                val id = row[0] as Long
                if (id > minId) {
                    cursor.addRow(row)
                }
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
