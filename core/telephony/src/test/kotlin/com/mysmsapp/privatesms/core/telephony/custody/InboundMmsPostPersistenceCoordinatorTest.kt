package com.mysmsapp.privatesms.core.telephony.custody

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.AppMetadataDiscreetVaultNotificationPreferencesStore
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.AospSimulatingTelephonyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class InboundMmsPostPersistenceCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    @Suppress("LongMethod")
    fun `auto-vaulted inbound MMS triggers discreet Vault alert and suppresses standard alert and quarantine`() =
        runTest {
            val now = 1_750_000_200_000L
            val sender = "+919800008101"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("mms_auto_vault_provider"))
            val reconciler = createReconciler(provider, now)
            val pduId =
                provider.seedGroupMms(
                    subject = "Private photo",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Secret MMS caption",
                            ),
                        ),
                    dateSeconds = now / 1_000L,
                )
            val mmsThreadId = provider.readMmsRecord(pduId)!!.pdu.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = mmsThreadId,
                    normalizedAddressKey = sender,
                    lockedAtMillis = now - 5_000L,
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
                    telephonySyncReconciler = reconciler,
                    contactsResolver = FakeContactsResolver(hasPermission = true, contactsByAddress = emptyMap()),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, pduId),
                    senderAddress = sender,
                    subject = "Private photo",
                    previewText = "Secret MMS caption",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = mmsThreadId,
                    receivedAtEpochMs = now,
                ),
            )

            assertTrue(dispatcher.calls.isEmpty())
            assertNull(database.passbookDao().getSmsById("mms:$pduId"))
            assertEquals(1, dispatcher.discreetVaultCalls.size)
            val call = dispatcher.discreetVaultCalls.single()
            assertEquals(mmsThreadId, call.threadId)
            assertEquals(sender, call.sender)
            assertNull("Auto-vaulted MMS must pass null messageUri to bypass fresh tombstone", call.messageUri)
            assertFalse(call.routingOptions.privacyFilterPreVerified)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `auto-vaulted inbound MMS posts discreet alert end-to-end when enabled and posts nothing when disabled`() =
        runTest {
            val now = 1_750_000_210_000L
            val notificationContext = prepareNotificationContext()
            val sender = "+919800008102"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("mms_e2e_provider"))
            val reconciler = createReconciler(provider, now)
            val firstPduId =
                provider.seedGroupMms(
                    subject = "Vault MMS 1",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Caption 1",
                            ),
                        ),
                    dateSeconds = now / 1_000L,
                )
            val mmsThreadId = provider.readMmsRecord(firstPduId)!!.pdu.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(mmsThreadId, sender, now - 5_000L),
            )
            val discreetStore = AppMetadataDiscreetVaultNotificationPreferencesStore(database.appMetadataDao())
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
                    appMetadataDao = database.appMetadataDao(),
                    clockMillis = { now },
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = notificationContext,
                    privacyFilter = privacyFilter,
                    discreetVaultPreferencesStore = discreetStore,
                )
            val sorter = RecordingSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = notificationContext,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    telephonySyncReconciler = reconciler,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            val manager = notificationContext.getSystemService(NotificationManager::class.java)!!
            val shadowManager = shadowOf(manager)

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, firstPduId),
                    senderAddress = sender,
                    subject = "Vault MMS 1",
                    previewText = "Caption 1",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = mmsThreadId,
                    receivedAtEpochMs = now,
                ),
            )
            assertTrue(shadowManager.allNotifications.isEmpty())

            discreetStore.setEnabled(true)
            val secondPduId =
                provider.seedGroupMms(
                    subject = "Vault MMS 2",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Caption 2",
                            ),
                        ),
                    dateSeconds = (now + 1_000L) / 1_000L,
                )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, secondPduId),
                    senderAddress = sender,
                    subject = "Vault MMS 2",
                    previewText = "Caption 2",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = mmsThreadId,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            assertEquals(1, shadowManager.allNotifications.size)
            assertNotNull(shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID))
        }

    @Test
    @Suppress("LongMethod")
    fun `vaulted MMS fallback handles null reconciliation, tombstones, mute, snooze, block, non-vaulted, and exceptions`() =
        runTest {
            val now = 1_750_000_220_000L
            val vaultDao = database.vaultTrashDao()

            // Vaulted MMS thread with null reconciler -> discreet alert with privacyFilterPreVerified = true
            val vaultedSender = "+919800008201"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(821L, vaultedSender, now - 5_000L))

            // Tombstoned MMS on vaulted thread -> suppressed
            val tombstonedUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 2802L)
            val metaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.MMS,
                        providerMessageId = 2802L,
                        threadId = 821L,
                        address = vaultedSender,
                        displayTitle = vaultedSender,
                        timestampMillis = now,
                        isRead = false,
                        storageState = MessageStorageState.VAULT_OWNED,
                        previewSummary = "Tombstoned MMS",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            vaultDao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.MMS,
                    suppressedProviderId = 2802L,
                    suppressedProviderUri = tombstonedUri.toString(),
                    envelopeFingerprint = "fp-mms-2802",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )

            // Muted, snoozed, blocked vaulted threads + non-vaulted blocked sender
            val mutedSender = "+919800008202"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(822L, mutedSender, now - 5_000L))
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity("thread:822", false, 0L, false, false, true, now),
            )
            val snoozedSender = "+919800008203"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(823L, snoozedSender, now - 5_000L))
            database.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread:823",
                value = (now + 3_600_000L).toString(),
                nowMillis = now,
            )
            val blockedSender = "+919800008204"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(824L, blockedSender, now - 5_000L))
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-mms-vaulted-blocked",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = blockedSender,
                    normalizedPattern = blockedSender,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val nonVaultedBlocked = "+919800008205"
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-mms-nonvaulted-blocked",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = nonVaultedBlocked,
                    normalizedPattern = nonVaultedBlocked,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = vaultDao,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
                    appMetadataDao = database.appMetadataDao(),
                    clockMillis = { now },
                )
            val dispatcher = RecordingMmsDispatcher()
            val sorter = RecordingSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = vaultDao,
                    isUserUnlocked = { true },
                )

            val allowedUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 2801L)
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(allowedUri, vaultedSender, "Vault", "Vault", false, 1, 821L, now),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(tombstonedUri, vaultedSender, "Tomb", "Tomb", false, 1, 821L, now),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 2803L),
                    mutedSender,
                    "Muted",
                    "Muted",
                    false,
                    1,
                    822L,
                    now,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 2804L),
                    snoozedSender,
                    "Snoozed",
                    "Snoozed",
                    false,
                    1,
                    823L,
                    now,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 2805L),
                    blockedSender,
                    "Blocked",
                    "Blocked",
                    false,
                    1,
                    824L,
                    now,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 2806L),
                    nonVaultedBlocked,
                    "Non-vaulted",
                    "Non-vaulted",
                    false,
                    1,
                    825L,
                    now,
                ),
            )

            assertTrue(dispatcher.calls.isEmpty())
            assertEquals(1, dispatcher.discreetVaultCalls.size)
            assertEquals(allowedUri, dispatcher.discreetVaultCalls.single().messageUri)
            assertTrue(
                dispatcher.discreetVaultCalls
                    .single()
                    .routingOptions.privacyFilterPreVerified,
            )
            assertEquals(6, sorter.refreshCalls)

            // Exception in discreet notification must not prevent debounced inbox refresh.
            val failingDispatcher = RecordingMmsDispatcher(onNotifyDiscreet = { throw IllegalStateException("MMS discreet failure") })
            val failingSorter = RecordingSorter()
            val failingCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = failingDispatcher,
                    backgroundInboxSorter = failingSorter,
                    notificationPrivacyFilter = privacyFilter,
                    vaultTrashDao = vaultDao,
                    isUserUnlocked = { true },
                )
            failingCoordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(allowedUri, vaultedSender, "Fail", "Fail", false, 1, 821L, now),
            )
            assertEquals(1, failingSorter.refreshCalls)
        }

    @Test
    fun `expired timed mute with leaked triage isMuted posts MMS notification while active timed mute suppresses`() =
        runTest {
            val now = 1_750_000_300_000L
            seedTimedMuteWithTriageFlag(threadId = 8301L, mutedUntil = now - 60_000L, updatedAt = now - 120_000L)
            seedTimedMuteWithTriageFlag(threadId = 8302L, mutedUntil = now + 3_600_000L, updatedAt = now - 1_000L)

            val dispatcher = RecordingMmsDispatcher()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = RecordingSorter(),
                    notificationPrivacyFilter = createFullPrivacyFilter(now),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 3101L),
                    senderAddress = "+919800008301",
                    subject = "After expiry",
                    previewText = "Photo",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 8301L,
                    receivedAtEpochMs = now,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 3102L),
                    senderAddress = "+919800008302",
                    subject = "Still muted",
                    previewText = "Photo",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 8302L,
                    receivedAtEpochMs = now,
                ),
            )

            assertEquals(1, dispatcher.calls.size)
            assertEquals(8301L, dispatcher.calls.single().threadId)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:8301")?.isMuted)
            assertEquals(true, database.threadTriageStateDao().getByThreadKey("thread:8302")?.isMuted)
        }

    @Test
    fun `expired timed mute restores auto-vaulted discreet Vault MMS alert`() =
        runTest {
            val now = 1_750_000_310_000L
            val autoSender = "+919800008303"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("mms_vault_expired_mute"))
            val reconciler = createReconciler(provider, now)
            val autoMmsId =
                provider.seedGroupMms(
                    subject = "Auto-vaulted MMS",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = autoSender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Secret",
                            ),
                        ),
                    dateSeconds = now / 1_000L,
                )
            val autoThreadId = provider.readMmsRecord(autoMmsId)!!.pdu.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(autoThreadId, autoSender, now - 10_000L))
            seedTimedMuteWithTriageFlag(threadId = autoThreadId, mutedUntil = now - 60_000L, updatedAt = now - 120_000L)

            val dispatcher = RecordingMmsDispatcher()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = RecordingSorter(),
                    notificationPrivacyFilter = createFullPrivacyFilter(now),
                    telephonySyncReconciler = reconciler,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, autoMmsId),
                    senderAddress = autoSender,
                    subject = "Auto-vaulted MMS",
                    previewText = "Secret",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = autoThreadId,
                    receivedAtEpochMs = now,
                ),
            )

            assertTrue(dispatcher.calls.isEmpty())
            assertEquals(1, dispatcher.discreetVaultCalls.size)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:$autoThreadId")?.isMuted)
        }

    @Test
    fun `expired snooze restores fallback discreet Vault MMS alert while active snooze suppresses`() =
        runTest {
            val now = 1_750_000_320_000L
            val expiredSender = "+919800008304"
            val activeSender = "+919800008305"
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(8304L, expiredSender, now - 10_000L))
            seedSnoozeWithTriageFlag(threadId = 8304L, snoozeUntil = now - 60_000L, updatedAt = now - 120_000L)
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(8305L, activeSender, now - 10_000L))
            seedSnoozeWithTriageFlag(threadId = 8305L, snoozeUntil = now + 3_600_000L, updatedAt = now - 1_000L)

            val dispatcher = RecordingMmsDispatcher()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = RecordingSorter(),
                    notificationPrivacyFilter = createFullPrivacyFilter(now),
                    telephonySyncReconciler = null,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 3104L),
                    senderAddress = expiredSender,
                    subject = "Fallback vaulted MMS",
                    previewText = "Secret",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 8304L,
                    receivedAtEpochMs = now,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 3105L),
                    senderAddress = activeSender,
                    subject = "Active snoozed vaulted MMS",
                    previewText = "Secret",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 8305L,
                    receivedAtEpochMs = now,
                ),
            )

            assertTrue(dispatcher.calls.isEmpty())
            assertEquals(1, dispatcher.discreetVaultCalls.size)
            assertEquals(8304L, dispatcher.discreetVaultCalls.single().threadId)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:8304")?.isMuted)
            assertEquals(true, database.threadTriageStateDao().getByThreadKey("thread:8305")?.isMuted)
        }

    private fun createFullPrivacyFilter(now: Long): MessageNotificationPrivacyFilter =
        MessageNotificationPrivacyFilter(
            dao = database.vaultTrashDao(),
            threadTriageStateDao = database.threadTriageStateDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
            appMetadataDao = database.appMetadataDao(),
            clockMillis = { now },
        )

    private suspend fun seedTimedMuteWithTriageFlag(
        threadId: Long,
        mutedUntil: Long,
        updatedAt: Long,
    ) {
        val threadKey = "thread:$threadId"
        database.threadTriageStateDao().upsert(
            ThreadTriageStateEntity(
                threadKey = threadKey,
                isMuted = true,
                updatedAtMillis = updatedAt,
            ),
        )
        database.conversationNotificationPreferenceDao().upsert(
            ConversationNotificationPreferenceEntity(
                threadKey = threadKey,
                alertLevel = ConversationAlertLevel.MUTED.name,
                isMuted = true,
                updatedAtEpochMillis = updatedAt,
                mutedUntilEpochMillis = mutedUntil,
            ),
        )
    }

    private suspend fun seedSnoozeWithTriageFlag(
        threadId: Long,
        snoozeUntil: Long,
        updatedAt: Long,
    ) {
        val threadKey = "thread:$threadId"
        database.threadTriageStateDao().upsert(
            ThreadTriageStateEntity(
                threadKey = threadKey,
                isMuted = true,
                updatedAtMillis = updatedAt,
            ),
        )
        database.appMetadataDao().upsertValue(
            key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}$threadKey",
            value = snoozeUntil.toString(),
            nowMillis = updatedAt,
        )
    }

    private fun createReconciler(
        provider: AospSimulatingTelephonyProvider,
        now: Long,
    ): TelephonySyncReconciler {
        val crypto =
            TinkStreamingAttachmentCrypto(tempFolder.newFolder("mms_vault_files_${System.nanoTime()}"), EphemeralAesGcmKeyWrapper())
        val stateMachine =
            VaultTrashStateMachine(
                dao = database.vaultTrashDao(),
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { now },
            )
        return TelephonySyncReconciler(
            dao = database.vaultTrashDao(),
            providerGateway = provider,
            stateMachine = stateMachine,
            clockMillis = { now },
        )
    }

    private fun prepareNotificationContext(): Context {
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
            }
        pm.addOrUpdateActivity(activityInfo)
        val launcherFilter =
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        pm.addIntentFilterForActivity(ComponentName(context.packageName, activityInfo.name), launcherFilter)
        return context
    }

    private data class RecordedMmsNotification(
        val sender: String?,
        val threadId: Long?,
        val senderDisplayName: String?,
        val otpMetadata: OtpNotificationMetadata,
        val routingOptions: IncomingNotificationRoutingOptions,
    )

    private data class RecordedDiscreetVaultNotification(
        val threadId: Long?,
        val sender: String?,
        val messageUri: Uri?,
        val messageBody: String?,
        val routingOptions: IncomingNotificationRoutingOptions,
    )

    private class RecordingMmsDispatcher(
        private val events: MutableList<String>? = null,
        private val onNotifyDiscreet: (() -> Unit)? = null,
    ) : SmsNotificationDispatcher {
        val calls = mutableListOf<RecordedMmsNotification>()
        val discreetVaultCalls = mutableListOf<RecordedDiscreetVaultNotification>()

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

        override suspend fun notifyDiscreetVaultMessageSuspend(
            threadId: Long?,
            sender: String?,
            messageUri: Uri?,
            messageBody: String?,
            routingOptions: IncomingNotificationRoutingOptions,
        ): Boolean {
            onNotifyDiscreet?.invoke()
            events?.add("notify_discreet_vault")
            discreetVaultCalls +=
                RecordedDiscreetVaultNotification(
                    threadId = threadId,
                    sender = sender,
                    messageUri = messageUri,
                    messageBody = messageBody,
                    routingOptions = routingOptions,
                )
            return true
        }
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
