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
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAutoReplyEvaluator
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.fail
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
class InboundMessagePostPersistenceCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "inbound_message_coordinator_${System.nanoTime()}.db").apply { delete() }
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
    fun `processInboundSms executes all stages in order, resolves saved contact, attaches OTP metadata, and refreshes inbox`() =
        runTest {
            val events = mutableListOf<String>()
            val dispatcher = RecordingNotificationDispatcher(events)
            val sorter = RecordingInboxSorter(events)
            val contacts =
                ConfigurableContactsResolver(
                    hasPermission = { true },
                    contactsByAddress =
                        mapOf(
                            "+919800001111" to
                                ContactSummary(
                                    displayName = "  Asha  ",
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
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(otpClipboardAutoClearSeconds = 60),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    isUserUnlocked = { true },
                )

            val smsUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 501L)
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = smsUri,
                    sender = "+919800001111",
                    body = "Your login OTP is 123456",
                    subId = 2,
                    threadId = 44L,
                    receivedAtEpochMs = 1_750_000_000_000L,
                ),
            )

            assertEquals(listOf("privacy_gate", "contact_lookup", "notify_sms", "refresh_inbox"), events)
            assertEquals(1, dispatcher.smsCalls.size)
            val call = dispatcher.smsCalls.single()
            assertEquals(smsUri, call.messageUri)
            assertEquals("Asha", call.senderDisplayName)
            assertEquals(60, call.otpMetadata.clipboardAutoClearSeconds)
            assertEquals(1_750_000_000_000L, call.otpMetadata.receivedAtEpochMs)
            assertTrue(call.routingOptions.privacyFilterPreVerified)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    fun `processInboundSms and processInboundMms share unknown-sender quarantine routing and suppress notifications`() =
        runTest {
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    contactsResolver = ConfigurableContactsResolver(hasPermission = { true }),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 601L),
                    sender = "+919800008888",
                    body = "Unknown SMS",
                    subId = 1,
                    threadId = 88L,
                    receivedAtEpochMs = 1_750_000_010_000L,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 602L),
                    senderAddress = "+919800009999",
                    subject = "Unknown MMS",
                    previewText = "Unknown MMS",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 89L,
                    receivedAtEpochMs = 1_750_000_011_000L,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertTrue(dispatcher.mmsCalls.isEmpty())
            assertEquals(2, sorter.refreshCalls)
            assertNotNull(database.passbookDao().getSmsById("sms:601"))
            assertNotNull(database.passbookDao().getSmsById("mms:602"))
            val smsTriage = database.threadTriageStateDao().getByThreadKey("thread:88")
            val mmsTriage = database.threadTriageStateDao().getByThreadKey("thread:89")
            assertTrue(smsTriage != null && smsTriage.isArchived && smsTriage.isMuted)
            assertTrue(mmsTriage != null && mmsTriage.isArchived && mmsTriage.isMuted)
        }

    @Test
    @Suppress("LongMethod")
    fun `inbound SMS and MMS skip quarantine for vaulted threads and tombstones while quarantining others`() =
        runTest {
            val now = 1_750_000_050_000L
            val vaultDao = database.vaultTrashDao()
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 501L,
                    normalizedAddressKey = "+919800005010",
                    lockedAtMillis = now,
                ),
            )
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 502L,
                    normalizedAddressKey = "+919800005020",
                    lockedAtMillis = now,
                ),
            )
            val tombstonedSmsMetaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 903L,
                        threadId = 503L,
                        address = "+919800005030",
                        displayTitle = "Tombstoned",
                        timestampMillis = now,
                        isRead = false,
                        storageState = MessageStorageState.VAULT_OWNED,
                        previewSummary = "Secret",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            vaultDao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = tombstonedSmsMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 903L,
                    suppressedProviderUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 903L).toString(),
                    envelopeFingerprint = "fp-903",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )

            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val privacyFilter = MessageNotificationPrivacyFilter(vaultDao)
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    contactsResolver = ConfigurableContactsResolver(hasPermission = { true }),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    vaultTrashDao = vaultDao,
                    isUserUnlocked = { true },
                )

            // Vaulted SMS thread
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 901L),
                    sender = "+919800005010",
                    body = "Vaulted secret SMS body",
                    subId = 1,
                    threadId = 501L,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            // Vaulted MMS thread (matched via normalized sender even with different threadId)
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 902L),
                    senderAddress = "+91 98000 05020",
                    subject = "Vaulted secret MMS",
                    previewText = "Vaulted secret MMS body",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 999L,
                    receivedAtEpochMs = now + 2_000L,
                ),
            )
            // Tombstoned SMS
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 903L),
                    sender = "+919800005030",
                    body = "Auto-vaulted tombstoned SMS",
                    subId = 1,
                    threadId = 503L,
                    receivedAtEpochMs = now + 3_000L,
                ),
            )
            // Non-vaulted unknown sender SMS must still quarantine
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 904L),
                    sender = "+919800005040",
                    body = "Normal unknown SMS",
                    subId = 1,
                    threadId = 504L,
                    receivedAtEpochMs = now + 4_000L,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertTrue(dispatcher.mmsCalls.isEmpty())
            assertNull("Vaulted SMS must not be written to sms_message_meta", database.passbookDao().getSmsById("sms:901"))
            assertNull("Vaulted MMS must not be written to sms_message_meta", database.passbookDao().getSmsById("mms:902"))
            assertNull("Tombstoned SMS must not be written to sms_message_meta", database.passbookDao().getSmsById("sms:903"))
            assertNull(
                "Vaulted SMS thread must not be written to thread_triage_state",
                database.threadTriageStateDao().getByThreadKey("thread:501"),
            )
            assertNull(
                "Vaulted MMS thread must not be written to thread_triage_state",
                database.threadTriageStateDao().getByThreadKey("thread:999"),
            )
            assertNull(
                "Tombstoned SMS thread must not be written to thread_triage_state",
                database.threadTriageStateDao().getByThreadKey("thread:503"),
            )

            assertNotNull("Non-vaulted unknown sender must still quarantine", database.passbookDao().getSmsById("sms:904"))
            val normalTriage = database.threadTriageStateDao().getByThreadKey("thread:504")
            assertTrue(normalTriage != null && normalTriage.isArchived && normalTriage.isMuted)
        }

    @Test
    fun `shouldQuarantineUnknownSenderSuspend fails closed when VaultTrashDao lookup throws`() =
        runTest {
            val failingVaultDao =
                object : VaultTrashDao by database.vaultTrashDao() {
                    override suspend fun getVaultedThread(threadId: Long): VaultedThreadEntity? = error("Simulated SQLCipher read failure")

                    override suspend fun isThreadOrNormalizedAddressVaulted(
                        threadId: Long?,
                        normalizedAddressKey: String?,
                    ): Boolean = error("Simulated SQLCipher read failure")
                }

            val shouldQuarantine =
                shouldQuarantineUnknownSenderSuspend(
                    context = context,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    contactsResolver = ConfigurableContactsResolver(hasPermission = { true }),
                    senderAddress = "+919800007777",
                    trustedSenderDaoProvider = { database.trustedSenderDao() },
                    vaultTrashDaoProvider = { failingVaultDao },
                    threadId = 777L,
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 777L),
                    isUserUnlocked = { true },
                )

            assertFalse("Lookup errors in VaultTrashDao must fail closed and skip quarantine", shouldQuarantine)
        }

    @Test
    fun `processInboundSms and processInboundMms suppress notifications for muted threads while still refreshing inbox`() =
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
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    threadTriageStateDao = database.threadTriageStateDao(),
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 701L),
                    sender = "+919800003333",
                    body = "Muted SMS",
                    subId = 1,
                    threadId = 77L,
                    receivedAtEpochMs = 1_750_000_020_000L,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 702L),
                    senderAddress = "+919800003333",
                    subject = "Muted MMS",
                    previewText = "Muted MMS",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 77L,
                    receivedAtEpochMs = 1_750_000_021_000L,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertTrue(dispatcher.mmsCalls.isEmpty())
            assertEquals(2, sorter.refreshCalls)
        }

    @Test
    fun `processInboundSms skips contact lookup when missing READ_CONTACTS permission`() =
        runTest {
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val deniedContacts =
                ConfigurableContactsResolver(
                    hasPermission = { false },
                    contactsByAddress =
                        mapOf(
                            "+919800002222" to
                                ContactSummary(
                                    displayName = "Should Not Resolve",
                                    phoneNumber = "+919800002222",
                                ),
                        ),
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    contactsResolver = deniedContacts,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 801L),
                    sender = "+919800002222",
                    body = "Hello without contacts permission",
                    subId = 1,
                    threadId = 55L,
                    receivedAtEpochMs = 1_750_000_030_000L,
                ),
            )

            assertEquals(0, deniedContacts.lookupCalls)
            assertEquals(1, dispatcher.smsCalls.size)
            assertNull(dispatcher.smsCalls.single().senderDisplayName)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    fun `processInboundSms and processInboundMms guard notification dispatch errors and still refresh inbox`() =
        runTest {
            val dispatcher =
                RecordingNotificationDispatcher(
                    onNotifySms = { throw IllegalStateException("NotificationManager failure") },
                    onNotifyMms = { throw SecurityException("Missing POST_NOTIFICATIONS") },
                )
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 901L),
                    sender = "+919800004444",
                    body = "SMS notification fails",
                    subId = 1,
                    threadId = 60L,
                    receivedAtEpochMs = 1_750_000_040_000L,
                ),
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 902L),
                    senderAddress = "+919800004444",
                    subject = "MMS notification fails",
                    previewText = "MMS notification fails",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 60L,
                    receivedAtEpochMs = 1_750_000_041_000L,
                ),
            )

            assertEquals(2, sorter.refreshCalls)
        }

    @Test
    fun `CancellationException propagates from privacy gating for both SMS and MMS`() =
        runTest {
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> throw CancellationException("privacy cancelled") },
                    isUserUnlocked = { true },
                )

            assertThrowsCancellation {
                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1001L),
                        sender = "+919800005555",
                        body = "Cancelled SMS",
                        subId = 1,
                        threadId = 61L,
                        receivedAtEpochMs = 1_750_000_050_000L,
                    ),
                )
            }
            assertThrowsCancellation {
                coordinator.processInboundMms(
                    InboundMmsPostPersistenceRequest(
                        mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 1002L),
                        senderAddress = "+919800005555",
                        subject = "Cancelled MMS",
                        previewText = "Cancelled MMS",
                        retryableDownloadPending = false,
                        subId = 1,
                        threadId = 61L,
                        receivedAtEpochMs = 1_750_000_051_000L,
                    ),
                )
            }
            assertEquals(0, sorter.refreshCalls)
        }

    @Test
    fun `CancellationException propagates from contact resolution permission and lookup checks`() =
        runTest {
            val permissionCancelledResolver =
                ConfigurableContactsResolver(
                    hasPermission = { throw CancellationException("permission check cancelled") },
                )
            assertThrowsCancellation {
                resolveContactSafely(
                    contactsResolver = permissionCancelledResolver,
                    address = "+919800005555",
                    isUserUnlocked = { true },
                )
            }

            val lookupCancelledResolver =
                ConfigurableContactsResolver(
                    hasPermission = { true },
                    onLookup = { throw CancellationException("contact lookup cancelled") },
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = RecordingNotificationDispatcher(),
                    backgroundInboxSorter = RecordingInboxSorter(),
                    contactsResolver = lookupCancelledResolver,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )

            assertThrowsCancellation {
                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1101L),
                        sender = "+919800005555",
                        body = "Lookup cancelled",
                        subId = 1,
                        threadId = 62L,
                        receivedAtEpochMs = 1_750_000_060_000L,
                    ),
                )
            }
        }

    @Test
    fun `CancellationException propagates from notification dispatch for both SMS and MMS`() =
        runTest {
            val dispatcher =
                RecordingNotificationDispatcher(
                    onNotifySms = { throw CancellationException("sms dispatch cancelled") },
                    onNotifyMms = { throw CancellationException("mms dispatch cancelled") },
                )
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )

            assertThrowsCancellation {
                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1201L),
                        sender = "+919800006666",
                        body = "Dispatch cancelled SMS",
                        subId = 1,
                        threadId = 63L,
                        receivedAtEpochMs = 1_750_000_070_000L,
                    ),
                )
            }
            assertThrowsCancellation {
                coordinator.processInboundMms(
                    InboundMmsPostPersistenceRequest(
                        mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 1202L),
                        senderAddress = "+919800006666",
                        subject = "Dispatch cancelled MMS",
                        previewText = "Dispatch cancelled MMS",
                        retryableDownloadPending = false,
                        subId = 1,
                        threadId = 63L,
                        receivedAtEpochMs = 1_750_000_071_000L,
                    ),
                )
            }
            assertEquals(0, sorter.refreshCalls)
        }

    @Test
    fun `resolveContactSafely enforces Direct Boot lock and READ_CONTACTS permission`() {
        val resolver =
            ConfigurableContactsResolver(
                hasPermission = { true },
                contactsByAddress =
                    mapOf(
                        "+919800007777" to ContactSummary(displayName = "Meera", phoneNumber = "+919800007777"),
                    ),
            )
        assertNull(resolveContactSafely(resolver, "+919800007777", isUserUnlocked = { false }))
        assertEquals(0, resolver.lookupCalls)

        val deniedResolver =
            ConfigurableContactsResolver(
                hasPermission = { false },
                contactsByAddress =
                    mapOf(
                        "+919800007777" to ContactSummary(displayName = "Meera", phoneNumber = "+919800007777"),
                    ),
            )
        assertNull(resolveContactSafely(deniedResolver, "+919800007777", isUserUnlocked = { true }))
        assertEquals(0, deniedResolver.lookupCalls)

        val resolved = resolveContactSafely(resolver, " +919800007777 ", isUserUnlocked = { true })
        assertEquals("Meera", resolved?.displayName)
        assertEquals(1, resolver.lookupCalls)
        assertFalse(resolver.lookupCalls > 1)
    }

    @Test
    @Suppress("LongMethod")
    fun `processInboundSms bypasses quarantine for TRAI alphanumeric OTPs, short codes, and outbound-participated threads`() =
        runTest {
            val now = 1_750_000_090_000L
            database.inboxThreadSummaryDao().upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:903",
                        threadId = 903L,
                        latestMessageRowId = 10L,
                        latestMessageIsMms = false,
                        senderAddress = "+919800001234",
                        snippet = "Sure, call me back",
                        timestampEpochMs = now - 5_000L,
                        latestMessageIsRead = true,
                        subId = 1,
                        mmsDownloadState = "NOT_APPLICABLE",
                        unreadCount = 0,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now - 5_000L,
                        latestMessageIsOutbound = true,
                        hasOutboundMessage = true,
                    ),
                    InboxThreadSummaryEntity(
                        threadKey = "thread:904",
                        threadId = 904L,
                        latestMessageRowId = 11L,
                        latestMessageIsMms = false,
                        senderAddress = "+919800009876",
                        snippet = "Inbound only spam",
                        timestampEpochMs = now - 5_000L,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NOT_APPLICABLE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.GENERAL.name,
                        updatedAtEpochMs = now - 5_000L,
                        latestMessageIsOutbound = false,
                        hasOutboundMessage = false,
                    ),
                ),
            )

            val realSummaryDao = database.inboxThreadSummaryDao()
            var getAllCalls = 0
            val indexedOnlySummaryDao =
                object : InboxThreadSummaryDao by realSummaryDao {
                    override suspend fun getAll(): List<InboxThreadSummaryEntity> {
                        getAllCalls += 1
                        error("Live custody must not call InboxThreadSummaryDao.getAll()")
                    }
                }

            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    contactsResolver = ConfigurableContactsResolver(hasPermission = { true }),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    inboxThreadSummaryDao = indexedOnlySummaryDao,
                    isUserUnlocked = { true },
                )

            // 1. TRAI alphanumeric bank OTP header
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 901L),
                    sender = "VM-HDFCBK-T",
                    body = "Your HDFC Bank OTP is 654321",
                    subId = 1,
                    threadId = 901L,
                    receivedAtEpochMs = now,
                ),
            )
            // 2. Short code (< 5 digits)
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 902L),
                    sender = "1909",
                    body = "DND status confirmed",
                    subId = 1,
                    threadId = 902L,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            // 3. Unsaved 10-digit number with prior outbound participation
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 903L),
                    sender = "+919800001234",
                    body = "Thanks, calling now",
                    subId = 1,
                    threadId = 903L,
                    receivedAtEpochMs = now + 2_000L,
                ),
            )
            // 4. Genuinely unknown 10-digit number with no outbound participation
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 904L),
                    sender = "+919800009876",
                    body = "Unsolicited loan offer",
                    subId = 1,
                    threadId = 904L,
                    receivedAtEpochMs = now + 3_000L,
                ),
            )

            assertEquals(0, getAllCalls)
            assertEquals(3, dispatcher.smsCalls.size)
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:901"))
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:902"))
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:903"))
            val unknownTriage = database.threadTriageStateDao().getByThreadKey("thread:904")
            assertTrue(unknownTriage != null && unknownTriage.isArchived && unknownTriage.isMuted)
            assertNull(database.passbookDao().getSmsById("sms:901"))
            assertNull(database.passbookDao().getSmsById("sms:902"))
            assertNull(database.passbookDao().getSmsById("sms:903"))
            assertNotNull(database.passbookDao().getSmsById("sms:904"))
        }

    @Test
    @Suppress("LongMethod")
    fun `processInboundSms fails open on outbound-participation DB error and preserves Direct Boot safety`() =
        runTest {
            val now = 1_750_000_095_000L
            val throwingSummaryDao =
                object : InboxThreadSummaryDao by database.inboxThreadSummaryDao() {
                    override suspend fun hasOutboundParticipation(
                        threadId: Long?,
                        senderAddress: String?,
                        normalizedSender: String?,
                    ): Boolean = error("Simulated SQLCipher read error")
                }

            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val contacts = ConfigurableContactsResolver(hasPermission = { true })

            // Case 1: Outbound-participation DB lookup error fails open -> notifies, does not quarantine
            val failOpenCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    contactsResolver = contacts,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    inboxThreadSummaryDao = throwingSummaryDao,
                    isUserUnlocked = { true },
                )
            failOpenCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 910L),
                    sender = "+919800001910",
                    body = "Active reply during transient DB failure",
                    subId = 1,
                    threadId = 910L,
                    receivedAtEpochMs = now,
                ),
            )
            assertEquals(1, dispatcher.smsCalls.size)
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:910"))

            // Case 2: Direct Boot locked -> never queries Contacts or InboxThreadSummaryDao
            var lockedSummaryCalls = 0
            val lockedSummaryDao =
                object : InboxThreadSummaryDao by database.inboxThreadSummaryDao() {
                    override suspend fun hasOutboundParticipation(
                        threadId: Long?,
                        senderAddress: String?,
                        normalizedSender: String?,
                    ): Boolean {
                        lockedSummaryCalls += 1
                        return false
                    }
                }
            val lockedContacts = ConfigurableContactsResolver(hasPermission = { true })
            val lockedCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    contactsResolver = lockedContacts,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    inboxThreadSummaryDao = lockedSummaryDao,
                    isUserUnlocked = { false },
                )
            lockedCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 911L),
                    sender = "+919800001911",
                    body = "Arrived before unlock",
                    subId = 1,
                    threadId = 911L,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            assertEquals(0, lockedSummaryCalls)
            assertEquals(0, lockedContacts.lookupCalls)
            assertEquals(2, dispatcher.smsCalls.size)
            assertNull(database.threadTriageStateDao().getByThreadKey("thread:911"))
        }

    @Test
    @Suppress("LongMethod")
    fun `auto-vaulted inbound SMS triggers discreet Vault alert and suppresses standard alert, quarantine, and auto-reply`() =
        runTest {
            val now = 1_750_000_100_000L
            val sender = "+919800007001"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("sms_auto_vault_provider"))
            val reconciler = createReconciler(provider, now)
            val smsId = provider.seedSms(address = sender, body = "Private vault message", dateMillis = now)
            val smsThreadId = provider.readSmsEnvelope(smsId)!!.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = smsThreadId,
                    normalizedAddressKey = sender,
                    lockedAtMillis = now - 10_000L,
                ),
            )

            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            var autoReplyCount = 0
            val awayModeStore = AwayModePreferencesStore(database.appMetadataDao())
            awayModeStore.setEnabled(true, now)
            val awayModeEvaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = awayModeStore,
                    sendOutboundSms = { _, _, _, _ ->
                        autoReplyCount += 1
                        OutboundSmsResult.Sent(emptyList())
                    },
                    isUserUnlocked = { true },
                    clockMillis = { now },
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    telephonySyncReconciler = reconciler,
                    contactsResolver = ConfigurableContactsResolver(hasPermission = { true }),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    awayModeAutoReplyEvaluator = awayModeEvaluator,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, smsId),
                    sender = sender,
                    body = "Private vault message",
                    subId = 1,
                    threadId = smsThreadId,
                    receivedAtEpochMs = now,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertEquals(0, autoReplyCount)
            assertNull(database.passbookDao().getSmsById("sms:$smsId"))
            assertEquals(1, dispatcher.discreetVaultCalls.size)
            val call = dispatcher.discreetVaultCalls.single()
            assertEquals(smsThreadId, call.threadId)
            assertEquals(sender, call.sender)
            assertNull("Auto-vaulted branch must pass null messageUri to bypass fresh tombstone", call.messageUri)
            assertFalse(call.routingOptions.privacyFilterPreVerified)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `auto-vaulted inbound SMS posts discreet notification end-to-end only when discreet preference is enabled`() =
        runTest {
            val now = 1_750_000_110_000L
            val notificationContext = prepareNotificationContext()
            val sender = "+919800007002"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("sms_e2e_provider"))
            val reconciler = createReconciler(provider, now)
            val firstSmsId = provider.seedSms(address = sender, body = "Secret 1", dateMillis = now)
            val smsThreadId = provider.readSmsEnvelope(firstSmsId)!!.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = smsThreadId,
                    normalizedAddressKey = sender,
                    lockedAtMillis = now - 10_000L,
                ),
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
            val sorter = RecordingInboxSorter()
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

            // Disabled by default: posts nothing.
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, firstSmsId),
                    sender = sender,
                    body = "Secret 1",
                    subId = 1,
                    threadId = smsThreadId,
                    receivedAtEpochMs = now,
                ),
            )
            assertTrue(shadowManager.allNotifications.isEmpty())

            // Enable discreet alerts and verify a fresh auto-vaulted SMS posts the discreet alert.
            discreetStore.setEnabled(true)
            discreetStore.setCustomLabel("Sync complete")
            val secondSmsId = provider.seedSms(address = sender, body = "Secret 2", dateMillis = now + 1_000L)
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, secondSmsId),
                    sender = sender,
                    body = "Secret 2",
                    subId = 1,
                    threadId = smsThreadId,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            assertEquals(1, shadowManager.allNotifications.size)
            assertNotNull(shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID))
            assertEquals(2, sorter.refreshCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `vaulted SMS thread triggers discreet alert when reconciliation returns null or zero auto-vaulted rows`() =
        runTest {
            val now = 1_750_000_120_000L
            val sender = "+919800007003"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 703L,
                    normalizedAddressKey = sender,
                    lockedAtMillis = now - 5_000L,
                ),
            )
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())

            // Case 1: reconciliation returns null (reconciler omitted).
            val nullReconcilerDispatcher = RecordingNotificationDispatcher()
            val nullReconcilerSorter = RecordingInboxSorter()
            val nullReconcilerCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = nullReconcilerDispatcher,
                    backgroundInboxSorter = nullReconcilerSorter,
                    notificationPrivacyFilter = privacyFilter,
                    telephonySyncReconciler = null,
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            val smsUri1 = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1701L)
            nullReconcilerCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = smsUri1,
                    sender = sender,
                    body = "Null reconciler vaulted SMS",
                    subId = 1,
                    threadId = 703L,
                    receivedAtEpochMs = now,
                ),
            )
            assertTrue(nullReconcilerDispatcher.smsCalls.isEmpty())
            assertEquals(1, nullReconcilerDispatcher.discreetVaultCalls.size)
            assertEquals(smsUri1, nullReconcilerDispatcher.discreetVaultCalls.single().messageUri)
            assertTrue(
                nullReconcilerDispatcher.discreetVaultCalls
                    .single()
                    .routingOptions.privacyFilterPreVerified,
            )
            assertEquals(1, nullReconcilerSorter.refreshCalls)

            // Case 2: reconciler returns zero auto-vaulted rows (URI not present in provider).
            val emptyProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("sms_zero_autovault_provider"))
            val zeroReconciler = createReconciler(emptyProvider, now)
            val zeroDispatcher = RecordingNotificationDispatcher()
            val zeroSorter = RecordingInboxSorter()
            val zeroCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = zeroDispatcher,
                    backgroundInboxSorter = zeroSorter,
                    notificationPrivacyFilter = privacyFilter,
                    telephonySyncReconciler = zeroReconciler,
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            val smsUri2 = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1702L)
            zeroCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = smsUri2,
                    sender = sender,
                    body = "Zero auto-vault vaulted SMS",
                    subId = 1,
                    threadId = 703L,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            assertTrue(zeroDispatcher.smsCalls.isEmpty())
            assertEquals(1, zeroDispatcher.discreetVaultCalls.size)
            assertEquals(smsUri2, zeroDispatcher.discreetVaultCalls.single().messageUri)
            assertTrue(
                zeroDispatcher.discreetVaultCalls
                    .single()
                    .routingOptions.privacyFilterPreVerified,
            )
            assertEquals(1, zeroSorter.refreshCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `tombstone-suppressed SMS never triggers discreet Vault alerts`() =
        runTest {
            val now = 1_750_000_130_000L
            val sender = "+919800007004"
            val vaultDao = database.vaultTrashDao()
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("sms_tombstone_provider"))
            val reconciler = createReconciler(provider, now)
            val smsId = provider.seedSms(address = sender, body = "Tombstoned SMS", dateMillis = now)
            val smsThreadId = provider.readSmsEnvelope(smsId)!!.originalThreadId
            val smsUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, smsId)

            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = smsThreadId,
                    normalizedAddressKey = sender,
                    lockedAtMillis = now - 5_000L,
                ),
            )
            val metaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.SMS,
                        providerMessageId = smsId,
                        threadId = smsThreadId,
                        address = sender,
                        displayTitle = sender,
                        timestampMillis = now,
                        isRead = false,
                        storageState = MessageStorageState.VAULT_OWNED,
                        previewSummary = "Tombstoned SMS",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            vaultDao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = smsId,
                    suppressedProviderUri = smsUri.toString(),
                    envelopeFingerprint = "fp-tombstone-$smsId",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )

            val privacyFilter = MessageNotificationPrivacyFilter(vaultDao)
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()

            // With reconciler (suppressedTombstoneMatches > 0)
            val reconciledCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    telephonySyncReconciler = reconciler,
                    vaultTrashDao = vaultDao,
                    isUserUnlocked = { true },
                )
            reconciledCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = smsUri,
                    sender = sender,
                    body = "Tombstoned SMS",
                    subId = 1,
                    threadId = smsThreadId,
                    receivedAtEpochMs = now,
                ),
            )

            // With null reconciler (fallback checks shouldPostDiscreetVaultNotification with messageUri)
            val fallbackCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    telephonySyncReconciler = null,
                    vaultTrashDao = vaultDao,
                    isUserUnlocked = { true },
                )
            fallbackCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = smsUri,
                    sender = sender,
                    body = "Tombstoned SMS",
                    subId = 1,
                    threadId = smsThreadId,
                    receivedAtEpochMs = now,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertTrue(dispatcher.discreetVaultCalls.isEmpty())
            assertEquals(2, sorter.refreshCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `muted, snoozed, blocked vaulted SMS threads and non-vaulted suppressed SMS never trigger discreet alerts`() =
        runTest {
            val now = 1_750_000_140_000L
            val notificationContext = prepareNotificationContext()
            val vaultDao = database.vaultTrashDao()
            val discreetStore = AppMetadataDiscreetVaultNotificationPreferencesStore(database.appMetadataDao())
            discreetStore.setEnabled(true)

            // 1. Muted vaulted thread
            val mutedSender = "+919800007010"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(710L, mutedSender, now - 1_000L))
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:710",
                    isPinned = false,
                    pinnedAtMillis = 0L,
                    isStarred = false,
                    isArchived = false,
                    isMuted = true,
                    updatedAtMillis = now,
                ),
            )

            // 2. Snoozed vaulted thread
            val snoozedSender = "+919800007011"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(711L, snoozedSender, now - 1_000L))
            database.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread:711",
                value = (now + 3_600_000L).toString(),
                nowMillis = now,
            )

            // 3. Blocked vaulted thread
            val blockedSender = "+919800007012"
            vaultDao.upsertVaultedThread(VaultedThreadEntity(712L, blockedSender, now - 1_000L))
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-vaulted-blocked",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = blockedSender,
                    normalizedPattern = blockedSender,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            // 4. Non-vaulted blocked sender
            val nonVaultedBlocked = "+919800007013"
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-nonvaulted-blocked",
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
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = notificationContext,
                    privacyFilter = privacyFilter,
                    discreetVaultPreferencesStore = discreetStore,
                )
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = notificationContext,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = vaultDao,
                    isUserUnlocked = { true },
                )
            val manager = notificationContext.getSystemService(NotificationManager::class.java)!!
            val shadowManager = shadowOf(manager)

            listOf(
                Triple(1801L, 710L, mutedSender),
                Triple(1802L, 711L, snoozedSender),
                Triple(1803L, 712L, blockedSender),
                Triple(1804L, 713L, nonVaultedBlocked),
            ).forEach { (smsId, threadId, sender) ->
                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, smsId),
                        sender = sender,
                        body = "Suppressed message",
                        subId = 1,
                        threadId = threadId,
                        receivedAtEpochMs = now,
                    ),
                )
            }
            assertTrue(
                "Muted, snoozed, blocked vaulted threads and non-vaulted blocked SMS must not post notifications",
                shadowManager.allNotifications.isEmpty(),
            )
            assertEquals(4, sorter.refreshCalls)
        }

    @Test
    fun `discreet Vault notification exceptions do not prevent inbox refresh while CancellationException propagates`() =
        runTest {
            val now = 1_750_000_150_000L
            val sender = "+919800007020"
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(720L, sender, now - 1_000L))
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())

            val failingDispatcher =
                RecordingNotificationDispatcher(
                    onNotifyDiscreet = { throw IllegalStateException("Discreet alert failure") },
                )
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = failingDispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1901L),
                    sender = sender,
                    body = "Failing discreet SMS",
                    subId = 1,
                    threadId = 720L,
                    receivedAtEpochMs = now,
                ),
            )
            assertEquals(1, sorter.refreshCalls)

            val cancellingDispatcher =
                RecordingNotificationDispatcher(
                    onNotifyDiscreet = { throw CancellationException("Discreet alert cancelled") },
                )
            val cancellingSorter = RecordingInboxSorter()
            val cancellingCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = cancellingDispatcher,
                    backgroundInboxSorter = cancellingSorter,
                    notificationPrivacyFilter = privacyFilter,
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            assertThrowsCancellation {
                cancellingCoordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 1902L),
                        sender = sender,
                        body = "Cancelled discreet SMS",
                        subId = 1,
                        threadId = 720L,
                        receivedAtEpochMs = now,
                    ),
                )
            }
            assertEquals(0, cancellingSorter.refreshCalls)
        }

    @Test
    fun `expired timed mute with leaked triage isMuted clears mute, posts SMS notification, and resumes Away Mode`() =
        runTest {
            val now = 1_750_000_200_000L
            val sender = "+919800007101"
            val threadId = 7101L
            seedTimedMuteWithTriageFlag(threadId = threadId, mutedUntil = now - 60_000L, updatedAt = now - 120_000L)

            var autoReplyCount = 0
            val awayModeStore = AwayModePreferencesStore(database.appMetadataDao())
            awayModeStore.setEnabled(true, now)
            val awayModeEvaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = awayModeStore,
                    sendOutboundSms = { _, _, _, _ ->
                        autoReplyCount += 1
                        OutboundSmsResult.Sent(emptyList())
                    },
                    isUserUnlocked = { true },
                    clockMillis = { now },
                )
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = createFullPrivacyFilter(now),
                    contactsResolver =
                        ConfigurableContactsResolver(
                            hasPermission = { true },
                            contactsByAddress = mapOf(sender to ContactSummary(displayName = "Alice", phoneNumber = sender)),
                        ),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    awayModeAutoReplyEvaluator = awayModeEvaluator,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 2101L),
                    sender = sender,
                    body = "Are you available now?",
                    subId = 1,
                    threadId = threadId,
                    receivedAtEpochMs = now,
                ),
            )

            assertEquals(1, dispatcher.smsCalls.size)
            assertEquals(1, autoReplyCount)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:$threadId")?.isMuted)
            assertNull(database.conversationNotificationPreferenceDao().getByThreadKey("thread:$threadId")?.mutedUntilEpochMillis)
        }

    @Test
    fun `active timed mute and active snooze suppress inbound SMS notification and Away Mode auto-reply`() =
        runTest {
            val now = 1_750_000_210_000L
            val timedSender = "+919800007102"
            val snoozedSender = "+919800007103"
            seedTimedMuteWithTriageFlag(threadId = 7102L, mutedUntil = now + 3_600_000L, updatedAt = now - 1_000L)
            seedSnoozeWithTriageFlag(threadId = 7103L, snoozeUntil = now + 3_600_000L, updatedAt = now - 1_000L)

            var autoReplyCount = 0
            val awayModeEvaluator = createEnabledAwayModeEvaluator(now) { autoReplyCount += 1 }
            val dispatcher = RecordingNotificationDispatcher()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = RecordingInboxSorter(),
                    notificationPrivacyFilter = createFullPrivacyFilter(now),
                    contactsResolver =
                        ConfigurableContactsResolver(
                            hasPermission = { true },
                            contactsByAddress =
                                mapOf(
                                    timedSender to ContactSummary(displayName = "Bob", phoneNumber = timedSender),
                                    snoozedSender to ContactSummary(displayName = "Carol", phoneNumber = snoozedSender),
                                ),
                        ),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    awayModeAutoReplyEvaluator = awayModeEvaluator,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 2102L),
                    timedSender,
                    "Still muted",
                    1,
                    7102L,
                    now,
                ),
            )
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 2103L),
                    snoozedSender,
                    "Still snoozed",
                    1,
                    7103L,
                    now,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertTrue(dispatcher.discreetVaultCalls.isEmpty())
            assertEquals(0, autoReplyCount)
            assertEquals(true, database.threadTriageStateDao().getByThreadKey("thread:7102")?.isMuted)
            assertEquals(true, database.threadTriageStateDao().getByThreadKey("thread:7103")?.isMuted)
        }

    @Test
    fun `expired timed mute and snooze restore auto-vaulted and fallback discreet Vault SMS alerts`() =
        runTest {
            val now = 1_750_000_220_000L
            val autoSender = "+919800007104"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("sms_vault_expired_mute"))
            val reconciler = createReconciler(provider, now)
            val autoSmsId = provider.seedSms(address = autoSender, body = "Auto-vaulted after expiry", dateMillis = now)
            val autoThreadId = provider.readSmsEnvelope(autoSmsId)!!.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(autoThreadId, autoSender, now - 10_000L))
            seedTimedMuteWithTriageFlag(threadId = autoThreadId, mutedUntil = now - 60_000L, updatedAt = now - 120_000L)

            val fallbackSender = "+919800007105"
            val fallbackThreadId = 7105L
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(fallbackThreadId, fallbackSender, now - 10_000L))
            seedSnoozeWithTriageFlag(threadId = fallbackThreadId, snoozeUntil = now - 60_000L, updatedAt = now - 120_000L)

            val dispatcher = RecordingNotificationDispatcher()
            val privacyFilter = createFullPrivacyFilter(now)
            val autoCoordinator = createVaultedSmsCoordinator(dispatcher, privacyFilter, reconciler)
            autoCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, autoSmsId),
                    autoSender,
                    "Auto-vaulted after expiry",
                    1,
                    autoThreadId,
                    now,
                ),
            )
            val fallbackCoordinator = createVaultedSmsCoordinator(dispatcher, privacyFilter, reconciler = null)
            fallbackCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 2105L),
                    fallbackSender,
                    "Fallback vaulted after expiry",
                    1,
                    fallbackThreadId,
                    now,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertEquals(2, dispatcher.discreetVaultCalls.size)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:$autoThreadId")?.isMuted)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:$fallbackThreadId")?.isMuted)
        }

    private suspend fun createEnabledAwayModeEvaluator(
        now: Long,
        onReply: () -> Unit,
    ): AwayModeAutoReplyEvaluator {
        val awayModeStore = AwayModePreferencesStore(database.appMetadataDao())
        awayModeStore.setEnabled(true, now)
        return AwayModeAutoReplyEvaluator(
            preferencesStore = awayModeStore,
            sendOutboundSms = { _, _, _, _ ->
                onReply()
                OutboundSmsResult.Sent(emptyList())
            },
            isUserUnlocked = { true },
            clockMillis = { now },
        )
    }

    private fun createVaultedSmsCoordinator(
        dispatcher: SmsNotificationDispatcher,
        privacyFilter: MessageNotificationPrivacyFilter,
        reconciler: TelephonySyncReconciler?,
    ): InboundMessagePostPersistenceCoordinator =
        InboundMessagePostPersistenceCoordinator(
            context = context,
            notificationDispatcher = dispatcher,
            backgroundInboxSorter = RecordingInboxSorter(),
            notificationPrivacyFilter = privacyFilter,
            telephonySyncReconciler = reconciler,
            threadTriageStateDao = database.threadTriageStateDao(),
            vaultTrashDao = database.vaultTrashDao(),
            isUserUnlocked = { true },
        )

    @Test
    fun `isThreadOrSenderMutedSuspend reconciles expired timed mutes and honors Direct Boot lock`() =
        runTest {
            val now = 1_750_000_230_000L
            seedTimedMuteWithTriageFlag(threadId = 7106L, mutedUntil = now - 10_000L, updatedAt = now - 60_000L)
            seedSnoozeWithTriageFlag(threadId = 7107L, snoozeUntil = now + 60_000L, updatedAt = now - 10_000L)

            val expiredMuted =
                isThreadOrSenderMutedSuspend(
                    threadTriageStateDaoProvider = { database.threadTriageStateDao() },
                    threadId = 7106L,
                    senderAddress = "+919800007106",
                    isUserUnlocked = { true },
                    appMetadataDaoProvider = { database.appMetadataDao() },
                    conversationNotificationPreferenceDaoProvider = { database.conversationNotificationPreferenceDao() },
                    nowMillis = { now },
                )
            assertFalse(expiredMuted)
            assertEquals(false, database.threadTriageStateDao().getByThreadKey("thread:7106")?.isMuted)

            val activeSnoozed =
                isThreadOrSenderMutedSuspend(
                    threadTriageStateDaoProvider = { database.threadTriageStateDao() },
                    threadId = 7107L,
                    senderAddress = "+919800007107",
                    isUserUnlocked = { true },
                    appMetadataDaoProvider = { database.appMetadataDao() },
                    conversationNotificationPreferenceDaoProvider = { database.conversationNotificationPreferenceDao() },
                    nowMillis = { now },
                )
            assertTrue(activeSnoozed)

            var daoTouched = false
            val lockedResult =
                isThreadOrSenderMutedSuspend(
                    threadTriageStateDaoProvider = {
                        daoTouched = true
                        database.threadTriageStateDao()
                    },
                    threadId = 7107L,
                    senderAddress = "+919800007107",
                    isUserUnlocked = { false },
                    appMetadataDaoProvider = {
                        daoTouched = true
                        database.appMetadataDao()
                    },
                    conversationNotificationPreferenceDaoProvider = {
                        daoTouched = true
                        database.conversationNotificationPreferenceDao()
                    },
                    nowMillis = { now },
                )
            assertFalse(lockedResult)
            assertFalse(daoTouched)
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
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files_${System.nanoTime()}"), EphemeralAesGcmKeyWrapper())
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

    private suspend fun assertThrowsCancellation(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected
        }
    }

    private data class RecordedSmsNotification(
        val messageUri: Uri?,
        val senderDisplayName: String?,
        val otpMetadata: OtpNotificationMetadata,
        val smartRepliesEnabled: Boolean,
        val isScamFlagged: Boolean,
        val routingOptions: IncomingNotificationRoutingOptions,
    )

    private data class RecordedMmsNotification(
        val mmsUri: Uri?,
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

    private class RecordingNotificationDispatcher(
        private val events: MutableList<String>? = null,
        private val onNotifySms: (() -> Unit)? = null,
        private val onNotifyMms: (() -> Unit)? = null,
        private val onNotifyDiscreet: (() -> Unit)? = null,
    ) : SmsNotificationDispatcher {
        val smsCalls = mutableListOf<RecordedSmsNotification>()
        val mmsCalls = mutableListOf<RecordedMmsNotification>()
        val discreetVaultCalls = mutableListOf<RecordedDiscreetVaultNotification>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            smartRepliesEnabled: Boolean,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            onNotifySms?.invoke()
            events?.add("notify_sms")
            smsCalls +=
                RecordedSmsNotification(
                    messageUri = messageUri,
                    senderDisplayName = senderDisplayName,
                    otpMetadata = otpMetadata,
                    smartRepliesEnabled = smartRepliesEnabled,
                    isScamFlagged = isScamFlagged,
                    routingOptions = routingOptions,
                )
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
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
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            onNotifyMms?.invoke()
            events?.add("notify_mms")
            mmsCalls +=
                RecordedMmsNotification(
                    mmsUri = mmsUri,
                    senderDisplayName = senderDisplayName,
                    otpMetadata = otpMetadata,
                    routingOptions = routingOptions,
                )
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

    private class RecordingInboxSorter(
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

    private class ConfigurableContactsResolver(
        private val hasPermission: () -> Boolean,
        private val contactsByAddress: Map<String, ContactSummary> = emptyMap(),
        private val onLookup: (() -> Unit)? = null,
    ) : ContactsResolver {
        var lookupCalls = 0

        override fun hasReadContactsPermission(): Boolean = hasPermission()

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
