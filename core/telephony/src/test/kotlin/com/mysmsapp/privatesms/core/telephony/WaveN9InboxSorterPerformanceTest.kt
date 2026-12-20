package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN9InboxSorterPerformanceTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: RecordingUnreadProjectionSmsProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE,
        )
        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        smsProvider = Robolectric.setupContentProvider(RecordingUnreadProjectionSmsProvider::class.java, "sms")
        smsProvider.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `unread SMS refresh narrows projection to exclude body while still loading draft bodies`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            smsProvider.addRow(1L, 10L, "+919800000010", "Large unread message body 1", baseNow - 60_000L, read = 0)
            smsProvider.addRow(2L, 10L, "+919800000010", "Large unread message body 2", baseNow - 30_000L, read = 0)
            smsProvider.addRow(
                id = 3L,
                threadId = 20L,
                address = "+919800000020",
                body = "Draft text that must load",
                date = baseNow - 10_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )

            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false)
            val summaries = loader.loadThreadsReadOnly()

            val unreadQueries =
                smsProvider.recordedQueries.filter { query ->
                    query.selection?.contains("${Telephony.Sms.READ} = 0") == true
                }
            assertTrue("Expected at least one unread SMS query", unreadQueries.isNotEmpty())
            for (query in unreadQueries) {
                val projection = query.projection.orEmpty().toList()
                assertFalse(
                    "Unread SMS query must not over-fetch BODY over Binder IPC: $projection",
                    Telephony.Sms.BODY in projection,
                )
                assertTrue(Telephony.Sms.THREAD_ID in projection)
                assertTrue(Telephony.Sms.ADDRESS in projection)
                assertTrue(Telephony.Sms.READ in projection)
                assertTrue(Telephony.Sms.TYPE in projection)
            }

            val thread10 = summaries.firstOrNull { it.threadId == 10L }
            assertNotNull(thread10)
            assertEquals(2, thread10!!.unreadCount)

            val draftEntry = loader.draftsByThreadKey.value["thread:20"]
            assertNotNull("Draft-only thread draft must still be loaded", draftEntry)
            assertEquals("Draft text that must load", draftEntry!!.draftBody)
        }

    @Test
    fun `incremental snapshots and markThreadReadInPlace stay fast when unknown-sender quarantine hides threads`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            val contactsResolver = seedQuarantineTestCorpus(baseNow)
            val loader =
                createLoader(
                    clock = AtomicLong(baseNow),
                    quarantineEnabled = true,
                    contactsResolver = contactsResolver,
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals("Only the 20 known-contact threads should be visible", 20, initial.size)
            assertEquals(20L, loader.summaryBuildCountForTesting())
            assertTrue(initial.none { it.threadId in 21L..25L })

            loader.resetSummaryBuildCountForTesting()
            smsProvider.addRow(26L, 5L, "+919800000005", "New message on known thread 5", baseNow - 5_000L, read = 0)
            val afterKnownUpdate = loader.loadThreadsReadOnly()
            assertEquals(20, afterKnownUpdate.size)
            assertEquals("Only 1 dirty visible thread should rebuild", 1L, loader.summaryBuildCountForTesting())
            assertEquals(5L, afterKnownUpdate.first().threadId)
            assertEquals("New message on known thread 5", afterKnownUpdate.first().snippet)

            loader.resetSummaryBuildCountForTesting()
            smsProvider.addRow(27L, 26L, "+919900000026", "Another unknown sender", baseNow - 2_000L, read = 0)
            val afterUnknownArrival = loader.loadThreadsReadOnly()
            assertEquals(20, afterUnknownArrival.size)
            assertEquals("Quarantined arrival should rebuild 0 visible summaries", 0L, loader.summaryBuildCountForTesting())
            assertTrue(afterUnknownArrival.none { it.threadId == 26L })

            loader.resetSummaryBuildCountForTesting()
            val afterMarkRead = loader.markThreadReadInPlace(threadId = 5L, fallbackAddress = "+919800000005")
            assertNotNull(afterMarkRead)
            assertEquals(20, afterMarkRead!!.size)
            assertEquals("In-place read patch must not rebuild summaries", 0L, loader.summaryBuildCountForTesting())
            assertEquals(0, afterMarkRead.first { it.threadId == 5L }.unreadCount)
        }

    private fun seedQuarantineTestCorpus(baseNow: Long): AndroidContactsResolver {
        val knownSenders =
            (1..20).associate { idx ->
                val phone = "+9198000000${idx.toString().padStart(2, '0')}"
                phone to ContactSummary(displayName = "Friend $idx", phoneNumber = phone)
            }
        for (idx in 1..20) {
            val phone = "+9198000000${idx.toString().padStart(2, '0')}"
            smsProvider.addRow(
                id = idx.toLong(),
                threadId = idx.toLong(),
                address = phone,
                body = "Known contact msg $idx",
                date = baseNow - (30 - idx) * 60_000L,
                read = if (idx == 1) 0 else 1,
            )
        }
        for (idx in 21..25) {
            val phone = "+9199000000${idx.toString().padStart(2, '0')}"
            smsProvider.addRow(
                id = idx.toLong(),
                threadId = idx.toLong(),
                address = phone,
                body = "Unknown sender spam $idx",
                date = baseNow - idx * 60_000L,
                read = 0,
            )
        }
        val contactsProvider =
            Robolectric.setupContentProvider(FakeContactsProvider::class.java, ContactsContract.AUTHORITY)
        contactsProvider.setContacts(knownSenders)
        return AndroidContactsResolver(context = app)
    }

    private fun createLoader(
        clock: AtomicLong,
        quarantineEnabled: Boolean,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
    ): ContentResolverTelephonyInboxThreadLoader {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState =
                    MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit

                override fun isOnboardingCompletedSync(): Boolean = true
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = app.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        return ContentResolverTelephonyInboxThreadLoader(
            context = app,
            accessGuard = accessGuard,
            ioDispatcher = Dispatchers.Unconfined,
            threadTriageStateDao = database.threadTriageStateDao(),
            contactsResolver = contactsResolver,
            preferenceReader =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersEnabled = quarantineEnabled,
                ),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            trustedSenderDao = database.trustedSenderDao(),
        ).apply {
            clockMillisProvider = { clock.get() }
        }
    }

    data class RecordedQuery(
        val projection: Array<out String>?,
        val selection: String?,
    )

    data class TestSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val read: Int,
        val type: Int,
        val subId: Int,
    )

    class RecordingUnreadProjectionSmsProvider : ContentProvider() {
        val rows = ArrayList<TestSmsRow>()
        val recordedQueries = ArrayList<RecordedQuery>()

        fun clear() {
            rows.clear()
            recordedQueries.clear()
        }

        @Suppress("LongParameterList")
        fun addRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            date: Long,
            read: Int = 1,
            type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId: Int = 1,
        ) {
            rows += TestSmsRow(id, threadId, address, body, date, read, type, subId)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            recordedQueries += RecordedQuery(projection = projection?.copyOf(), selection = selection)
            val cols = projection ?: DEFAULT_SMS_COLUMNS
            val cursor = MatrixCursor(cols)
            for (row in filterRows(selection, selectionArgs)) {
                cursor.addRow(buildRowValues(cols, row))
            }
            return cursor
        }

        private fun filterRows(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<TestSmsRow> {
            val afterId =
                if (selection?.contains("${Telephony.Sms._ID} > ?") == true) {
                    selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                } else {
                    0L
                }
            val hasUnread = selection?.contains("${Telephony.Sms.READ} = 0") == true
            val hasDraft = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
            return rows
                .filter { row ->
                    row.id > afterId &&
                        when {
                            hasUnread && hasDraft -> row.read == 0 || row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT
                            hasUnread -> row.read == 0 && row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT
                            hasDraft -> row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT
                            else -> true
                        }
                }.sortedBy { it.id }
        }

        private fun buildRowValues(
            cols: Array<out String>,
            row: TestSmsRow,
        ): Array<Any> =
            Array(cols.size) { index ->
                when (cols[index]) {
                    Telephony.Sms._ID -> row.id
                    Telephony.Sms.THREAD_ID -> row.threadId
                    Telephony.Sms.ADDRESS -> row.address
                    Telephony.Sms.BODY -> row.body
                    Telephony.Sms.DATE -> row.date
                    Telephony.Sms.DATE_SENT -> row.date
                    Telephony.Sms.READ -> row.read
                    Telephony.Sms.TYPE -> row.type
                    Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                    else -> 0
                }
            }

        private companion object {
            val DEFAULT_SMS_COLUMNS =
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
                )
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

    class FakeContactsProvider : ContentProvider() {
        private var contactsByPhone: Map<String, ContactSummary> = emptyMap()

        fun setContacts(contacts: Map<String, ContactSummary>) {
            contactsByPhone = contacts
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection
                    ?: arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                        ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    )
            val cursor = MatrixCursor(cols)
            val argsSet = selectionArgs?.toSet().orEmpty()
            for ((phone, summary) in contactsByPhone) {
                if (argsSet.isNotEmpty() && phone !in argsSet && phone.filter { it.isDigit() } !in argsSet) {
                    continue
                }
                val values =
                    Array<Any?>(cols.size) { index ->
                        when (cols[index]) {
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME -> summary.displayName
                            ContactsContract.CommonDataKinds.Phone.NUMBER -> summary.phoneNumber
                            ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER -> summary.phoneNumber
                            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI -> summary.photoThumbnailUri
                            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY -> summary.lookupKey
                            else -> null
                        }
                    }
                cursor.addRow(values)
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
