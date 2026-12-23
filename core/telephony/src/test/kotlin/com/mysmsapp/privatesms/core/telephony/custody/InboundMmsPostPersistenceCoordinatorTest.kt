package com.mysmsapp.privatesms.core.telephony.custody

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboundMmsPostPersistenceCoordinatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "inbound_mms_coordinator_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `processInboundMms executes stages in order, resolves saved contact, attaches OTP metadata, and refreshes inbox`() =
        runTest {
            val events = mutableListOf<String>()
            val dispatcher = RecordingMmsDispatcher(events)
            val sorter = RecordingSorter(events)
            val contacts =
                FakeContactsResolver(
                    hasPermission = true,
                    contactsByAddress =
                        mapOf(
                            "+919800001111" to
                                ContactSummary(
                                    displayName = "Asha",
                                    phoneNumber = "+919800001111",
                                ),
                        ),
                    onLookup = { events += "contact_lookup" },
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    contactsResolver = contacts,
                    notificationAllowPredicate = { _, _, _ ->
                        events += "privacy_gate"
                        true
                    },
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(otpClipboardAutoClearSeconds = 45),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    isUserUnlocked = { true },
                )

            val mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 101L)
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = "+919800001111",
                    subject = "Photo update",
                    previewText = "See attached photo",
                    retryableDownloadPending = false,
                    subId = 2,
                    threadId = 44L,
                    receivedAtEpochMs = 1_750_000_000_000L,
                ),
            )

            assertEquals(listOf("privacy_gate", "contact_lookup", "notify_mms", "refresh_inbox"), events)
            assertEquals(1, dispatcher.calls.size)
            val call = dispatcher.calls.single()
            assertEquals("+919800001111", call.sender)
            assertEquals(44L, call.threadId)
            assertEquals("Asha", call.senderDisplayName)
            assertEquals(45, call.otpMetadata.clipboardAutoClearSeconds)
            assertEquals(1_750_000_000_000L, call.otpMetadata.receivedAtEpochMs)
            assertTrue(call.routingOptions.privacyFilterPreVerified)
            assertFalse(call.routingOptions.isGroupThread)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    fun `processInboundMms propagates isGroupThread while keeping effectiveSender null for group threads`() =
        runTest {
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val contacts =
                FakeContactsResolver(
                    hasPermission = true,
                    contactsByAddress =
                        mapOf(
                            "+919800004444" to
                                ContactSummary(
                                    displayName = "Priya",
                                    phoneNumber = "+919800004444",
                                ),
                        ),
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    contactsResolver = contacts,
                    notificationAllowPredicate = { _, _, _ -> true },
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 401L),
                    senderAddress = "+919800004444",
                    subject = "Trip updates",
                    previewText = "Check out these photos",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 88L,
                    receivedAtEpochMs = 1_750_000_030_000L,
                    isGroupThread = true,
                ),
            )

            assertEquals(1, dispatcher.calls.size)
            val call = dispatcher.calls.single()
            assertNull(call.sender)
            assertEquals(88L, call.threadId)
            assertEquals("Priya", call.senderDisplayName)
            assertTrue(call.routingOptions.isGroupThread)
            assertTrue(call.routingOptions.privacyFilterPreVerified)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    fun `processInboundMms skips contact lookup when locked in Direct Boot`() =
        runTest {
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val lockedContacts =
                FakeContactsResolver(
                    hasPermission = true,
                    contactsByAddress =
                        mapOf(
                            "+919800002222" to
                                ContactSummary(
                                    displayName = "Locked User",
                                    phoneNumber = "+919800002222",
                                ),
                        ),
                )
            val lockedCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    contactsResolver = lockedContacts,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { false },
                )

            val mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 102L)
            lockedCoordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = "+919800002222",
                    subject = "Locked",
                    previewText = "Locked",
                    retryableDownloadPending = true,
                    subId = 1,
                    threadId = 45L,
                    receivedAtEpochMs = 1_750_000_001_000L,
                ),
            )
            assertEquals(0, lockedContacts.lookupCalls)
            assertNull(dispatcher.calls.single().senderDisplayName)
        }

    @Test
    fun `processInboundMms skips contact lookup when missing READ_CONTACTS permission`() =
        runTest {
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val deniedContacts =
                FakeContactsResolver(
                    hasPermission = false,
                    contactsByAddress =
                        mapOf(
                            "+919800002222" to
                                ContactSummary(
                                    displayName = "Denied User",
                                    phoneNumber = "+919800002222",
                                ),
                        ),
                )
            val deniedCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    contactsResolver = deniedContacts,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )

            val mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 102L)
            deniedCoordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = "+919800002222",
                    subject = "No Perm",
                    previewText = "No Perm",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 45L,
                    receivedAtEpochMs = 1_750_000_002_000L,
                ),
            )
            assertEquals(0, deniedContacts.lookupCalls)
            assertNull(dispatcher.calls.single().senderDisplayName)
        }

    @Test
    fun `processInboundMms quarantines unknown sender, suppresses notification, and still refreshes inbox`() =
        runTest {
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    contactsResolver = FakeContactsResolver(hasPermission = true, contactsByAddress = emptyMap()),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    isUserUnlocked = { true },
                )

            val mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 205L)
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = "+919800009999",
                    subject = "Promo offer",
                    previewText = "Promo offer",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 90L,
                    receivedAtEpochMs = 1_750_000_010_000L,
                ),
            )

            assertTrue(dispatcher.calls.isEmpty())
            assertEquals(1, sorter.refreshCalls)
            val triage = database.threadTriageStateDao().getByThreadKey("thread:90")
            assertNotNull(triage)
            assertTrue(triage!!.isArchived)
            assertTrue(triage.isMuted)
            assertNotNull(database.passbookDao().getSmsById("mms:205"))
        }

    @Test
    fun `processInboundMms suppresses notification for muted thread while still refreshing inbox`() =
        runTest {
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:77",
                    isPinned = false,
                    pinnedAtMillis = 0L,
                    isStarred = false,
                    isArchived = false,
                    isMuted = true,
                    updatedAtMillis = 1_750_000_000_000L,
                ),
            )
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    threadTriageStateDao = database.threadTriageStateDao(),
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 301L),
                    senderAddress = "+919800003333",
                    subject = "Muted thread",
                    previewText = "Muted thread",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 77L,
                    receivedAtEpochMs = 1_750_000_020_000L,
                ),
            )

            assertTrue(dispatcher.calls.isEmpty())
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `processInboundMms bypasses quarantine for TRAI, short codes, and outbound threads while quarantining unknown numbers`() =
        runTest {
            val now = 1_750_000_040_000L
            database.inboxThreadSummaryDao().upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:803",
                        threadId = 803L,
                        latestMessageRowId = 20L,
                        latestMessageIsMms = false,
                        senderAddress = "+919800008030",
                        snippet = "Sent reply earlier",
                        timestampEpochMs = now - 5_000L,
                        latestMessageIsRead = true,
                        subId = 1,
                        mmsDownloadState = "NOT_APPLICABLE",
                        unreadCount = 0,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now - 5_000L,
                        latestMessageIsOutbound = false,
                        hasOutboundMessage = true,
                    ),
                ),
            )
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    contactsResolver = FakeContactsResolver(hasPermission = true, contactsByAddress = emptyMap()),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    inboxThreadSummaryDao = database.inboxThreadSummaryDao(),
                    isUserUnlocked = { true },
                )

            // 1. TRAI alphanumeric sender
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 801L),
                    senderAddress = "VM-HDFCBK-T",
                    subject = "Bank Alert",
                    previewText = "Your OTP is 112233",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 801L,
                    receivedAtEpochMs = now,
                ),
            )
            // 2. Short code sender
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 802L),
                    senderAddress = "1909",
                    subject = "Short code MMS",
                    previewText = "Service alert",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 802L,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            // 3. Unsaved 10-digit number with outbound participation
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 803L),
                    senderAddress = "+919800008030",
                    subject = "Photo reply",
                    previewText = "Here is the receipt",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 803L,
                    receivedAtEpochMs = now + 2_000L,
                ),
            )
            // 4. Genuinely unknown 10-digit number without outbound participation
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 804L),
                    senderAddress = "+919800008040",
                    subject = "Unknown MMS",
                    previewText = "Unsolicited MMS",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 804L,
                    receivedAtEpochMs = now + 3_000L,
                ),
            )

            assertEquals(3, dispatcher.calls.size)
            assertEquals(listOf("VM-HDFCBK-T", "1909", "+919800008030"), dispatcher.calls.map { it.sender })
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:801"))
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:802"))
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:803"))
            val unknownTriage = database.threadTriageStateDao().getByThreadKey("thread:804")
            assertTrue(unknownTriage != null && unknownTriage.isArchived && unknownTriage.isMuted)
            assertNotNull(database.passbookDao().getSmsById("mms:804"))
        }

    private data class RecordedMmsNotification(
        val sender: String?,
        val threadId: Long?,
        val senderDisplayName: String?,
        val otpMetadata: OtpNotificationMetadata,
        val routingOptions: IncomingNotificationRoutingOptions,
    )

    private class RecordingMmsDispatcher(
        private val events: MutableList<String>? = null,
    ) : SmsNotificationDispatcher {
        val calls = mutableListOf<RecordedMmsNotification>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            events?.add("notify_mms")
            calls +=
                RecordedMmsNotification(
                    sender = sender,
                    threadId = threadId,
                    senderDisplayName = null,
                    otpMetadata = OtpNotificationMetadata(),
                    routingOptions = IncomingNotificationRoutingOptions(),
                )
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            events?.add("notify_mms")
            calls += RecordedMmsNotification(sender, threadId, senderDisplayName, otpMetadata, routingOptions)
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class RecordingSorter(
        private val events: MutableList<String>? = null,
    ) : BackgroundInboxSorter {
        var refreshCalls = 0
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() {
            events?.add("refresh_inbox")
            refreshCalls += 1
        }
    }

    private class FakeContactsResolver(
        private val hasPermission: Boolean,
        private val contactsByAddress: Map<String, ContactSummary>,
        private val onLookup: (() -> Unit)? = null,
    ) : ContactsResolver {
        var lookupCalls = 0

        override fun hasReadContactsPermission(): Boolean = hasPermission

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            lookupCalls += 1
            onLookup?.invoke()
            return contactsByAddress[address]
        }

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> =
            addresses.associateWith { contactsByAddress[it] }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
