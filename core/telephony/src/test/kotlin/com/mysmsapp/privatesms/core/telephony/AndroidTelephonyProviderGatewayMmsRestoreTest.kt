package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidTelephonyProviderGatewayMmsRestoreTest {
    private lateinit var context: Context
    private lateinit var mmsProvider: RecordingMmsContentProvider
    private lateinit var threadsProvider: RecordingThreadsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        mmsProvider = Robolectric.setupContentProvider(RecordingMmsContentProvider::class.java, "mms")
        threadsProvider = Robolectric.setupContentProvider(RecordingThreadsContentProvider::class.java, "mms-sms")
    }

    @Test
    fun `insertMms strips single-SIM self number during thread resolution while preserving addr rows`() {
        val gateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider =
                    fakeSimProvider(
                        hasPermission = true,
                        sims =
                            listOf(
                                ActiveSimSlot(
                                    subscriptionId = 1,
                                    simSlotIndex = 0,
                                    carrierName = "Jio",
                                    displayName = "Jio",
                                    isDefaultSms = true,
                                    phoneNumber = "+919820100001",
                                ),
                            ),
                    ),
            )
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 10L,
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+919820111111", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+919820100001", MmsAddressEntry.PDU_HEADER_TO),
                    ),
            )

        val inserted = gateway.insertMms(envelope) { _, _ -> }

        assertTrue(inserted.providerId > 0L)
        assertEquals(77L, inserted.threadId)
        assertEquals(listOf("+919820111111"), threadsProvider.lastQueriedRecipients)
        assertEquals(77L, mmsProvider.insertedPduValues.single().getAsLong(Telephony.Mms.THREAD_ID))
        assertEquals(
            listOf("+919820111111", "+919820100001"),
            mmsProvider.insertedAddrValues.map { it.getAsString(Telephony.Mms.Addr.ADDRESS) },
        )
    }

    @Test
    fun `insertMms strips both active dual-SIM self numbers during thread resolution`() {
        val gateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider =
                    fakeSimProvider(
                        hasPermission = true,
                        sims =
                            listOf(
                                ActiveSimSlot(
                                    subscriptionId = 1,
                                    simSlotIndex = 0,
                                    carrierName = "Jio",
                                    displayName = "SIM 1",
                                    isDefaultSms = true,
                                    phoneNumber = "+919820100001",
                                ),
                                ActiveSimSlot(
                                    subscriptionId = 2,
                                    simSlotIndex = 1,
                                    carrierName = "Airtel",
                                    displayName = "SIM 2",
                                    isDefaultSms = false,
                                    phoneNumber = "+919820200002",
                                ),
                            ),
                    ),
            )
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 20L,
                subId = 2,
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+919820333333", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+919820200002", MmsAddressEntry.PDU_HEADER_TO),
                        MmsAddressEntry(2, "+919820100001", MmsAddressEntry.PDU_HEADER_CC),
                    ),
            )

        val inserted = gateway.insertMms(envelope) { _, _ -> }

        assertEquals(77L, inserted.threadId)
        assertEquals(listOf("+919820333333"), threadsProvider.lastQueriedRecipients)
        assertEquals(3, mmsProvider.insertedAddrValues.size)
    }

    @Test
    fun `insertMms strips self number in group MMS and preserves all remote participants`() {
        val gateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider =
                    fakeSimProvider(
                        hasPermission = true,
                        sims =
                            listOf(
                                ActiveSimSlot(
                                    subscriptionId = 1,
                                    simSlotIndex = 0,
                                    carrierName = "Jio",
                                    displayName = "Jio",
                                    isDefaultSms = true,
                                    phoneNumber = "+919820100001",
                                ),
                            ),
                    ),
            )
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 30L,
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+919820111111", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+919820100001", MmsAddressEntry.PDU_HEADER_TO),
                        MmsAddressEntry(2, "+919820222222", MmsAddressEntry.PDU_HEADER_TO),
                        MmsAddressEntry(3, "+919820333333", MmsAddressEntry.PDU_HEADER_CC),
                    ),
            )

        val inserted = gateway.insertMms(envelope) { _, _ -> }

        assertEquals(77L, inserted.threadId)
        assertEquals(
            listOf("+919820111111", "+919820222222", "+919820333333"),
            threadsProvider.lastQueriedRecipients,
        )
    }

    @Test
    fun `insertMms filters self numbers across normalized phone number formats`() {
        val gateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider =
                    fakeSimProvider(
                        hasPermission = true,
                        sims =
                            listOf(
                                ActiveSimSlot(
                                    subscriptionId = 1,
                                    simSlotIndex = 0,
                                    carrierName = "Carrier",
                                    displayName = "SIM 1",
                                    isDefaultSms = true,
                                    phoneNumber = "+1 (555) 123-4567",
                                ),
                                ActiveSimSlot(
                                    subscriptionId = 2,
                                    simSlotIndex = 1,
                                    carrierName = "Carrier2",
                                    displayName = "SIM 2",
                                    isDefaultSms = false,
                                    phoneNumber = "+91 98201-00001",
                                ),
                            ),
                    ),
            )
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 40L,
                addresses =
                    listOf(
                        MmsAddressEntry(0, " +1 (555) 999-8888 ", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "5551234567", MmsAddressEntry.PDU_HEADER_TO),
                        MmsAddressEntry(2, "09820100001", MmsAddressEntry.PDU_HEADER_CC),
                        MmsAddressEntry(3, "555-999-8888", MmsAddressEntry.PDU_HEADER_TO),
                    ),
            )

        gateway.insertMms(envelope) { _, _ -> }

        assertEquals(listOf("+1 (555) 999-8888"), threadsProvider.lastQueriedRecipients)
    }

    @Test
    fun `insertMms falls back safely when all archived addresses match self numbers`() {
        val gateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider =
                    fakeSimProvider(
                        hasPermission = true,
                        sims =
                            listOf(
                                ActiveSimSlot(
                                    subscriptionId = 1,
                                    simSlotIndex = 0,
                                    carrierName = "Jio",
                                    displayName = "Jio",
                                    isDefaultSms = true,
                                    phoneNumber = "+919820100001",
                                ),
                            ),
                    ),
            )
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 50L,
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+919820100001", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+919820100001", MmsAddressEntry.PDU_HEADER_TO),
                    ),
            )

        val inserted = gateway.insertMms(envelope) { _, _ -> }

        assertEquals(77L, inserted.threadId)
        assertEquals(listOf("+919820100001"), threadsProvider.lastQueriedRecipients)
    }

    @Test
    fun `insertMms degrades gracefully when phone state permission is denied or no SIM numbers exist`() {
        val noPermissionGateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider =
                    fakeSimProvider(
                        hasPermission = false,
                        sims =
                            listOf(
                                ActiveSimSlot(
                                    subscriptionId = 1,
                                    simSlotIndex = 0,
                                    carrierName = "Jio",
                                    displayName = "Jio",
                                    isDefaultSms = true,
                                    phoneNumber = "+919820100001",
                                ),
                            ),
                    ),
            )
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 60L,
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+919820111111", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+919820100001", MmsAddressEntry.PDU_HEADER_TO),
                    ),
            )

        noPermissionGateway.insertMms(envelope) { _, _ -> }
        assertEquals(listOf("+919820111111", "+919820100001"), threadsProvider.lastQueriedRecipients)

        val emptySimGateway = AndroidTelephonyProviderGateway(context = context)
        emptySimGateway.insertMms(envelope) { _, _ -> }
        assertEquals(listOf("+919820111111", "+919820100001"), threadsProvider.lastQueriedRecipients)
    }

    @Test
    fun `insertMms ignores insert-address-token and falls back to originalThreadId when no valid recipients remain`() {
        val gateway = AndroidTelephonyProviderGateway(context = context)
        val envelope =
            buildMmsEnvelope(
                originalThreadId = 99L,
                addresses =
                    listOf(
                        MmsAddressEntry(0, " insert-address-token ", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "   ", MmsAddressEntry.PDU_HEADER_TO),
                    ),
            )

        val inserted = gateway.insertMms(envelope) { _, _ -> }

        assertEquals(99L, inserted.threadId)
        assertEquals(0, threadsProvider.queryCount)
        assertEquals(99L, mmsProvider.insertedPduValues.single().getAsLong(Telephony.Mms.THREAD_ID))
    }

    private fun fakeSimProvider(
        hasPermission: Boolean,
        sims: List<ActiveSimSlot>,
    ): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = hasPermission

            override fun getActiveSims(): List<ActiveSimSlot> = sims

            override fun getDefaultSmsSubscriptionId(): Int = sims.firstOrNull { it.isDefaultSms }?.subscriptionId ?: 1
        }

    private fun buildMmsEnvelope(
        originalThreadId: Long,
        addresses: List<MmsAddressEntry>,
        subId: Int = 1,
    ): MmsEnvelope =
        MmsEnvelope(
            pdu =
                MmsPduHeader(
                    originalPduId = 500L,
                    originalThreadId = originalThreadId,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    dateSeconds = 1_700_000_000L,
                    dateSentSeconds = 1_700_000_000L,
                    read = true,
                    seen = true,
                    subId = subId,
                ),
            addresses = addresses,
            parts =
                listOf(
                    MmsPartEntry(
                        seqOrder = 0,
                        seq = 0,
                        contentType = "text/plain",
                        textContent = "Restored MMS body",
                    ),
                ),
        )

    class RecordingMmsContentProvider : ContentProvider() {
        private var nextId = 100L
        val insertedPduValues = mutableListOf<ContentValues>()
        val insertedAddrValues = mutableListOf<ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            if (values != null) {
                if (uri.pathSegments.lastOrNull() == "addr") {
                    insertedAddrValues += ContentValues(values)
                } else if (uri == Telephony.Mms.CONTENT_URI) {
                    insertedPduValues += ContentValues(values)
                }
            }
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun getType(uri: Uri): String? = null
    }

    class RecordingThreadsContentProvider : ContentProvider() {
        var lastQueriedRecipients: List<String> = emptyList()
        var queryCount: Int = 0

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queryCount++
            lastQueriedRecipients = uri.getQueryParameters("recipient")
            return MatrixCursor(arrayOf("_id")).apply {
                addRow(arrayOf(77L))
            }
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }
}
