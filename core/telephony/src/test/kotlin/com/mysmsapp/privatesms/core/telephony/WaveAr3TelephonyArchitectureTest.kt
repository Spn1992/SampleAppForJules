package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsMessage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAr3TelephonyArchitectureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    // -------------------------------------------------------------------------
    // Finding 1: TelephonySyncReconciler fine-grained concurrency
    // -------------------------------------------------------------------------

    @Test
    fun `single-row reconcileWithProvider completes concurrently while full collection sync is blocked`() {
        val backingProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("ar3_mms"))
        val existingId = backingProvider.seedSms(address = "+919800000001", body = "Older SMS")
        val incomingId = backingProvider.seedSms(address = "+919800000002", body = "New inbound SMS")
        assertTrue(existingId > 0L && incomingId > existingId)

        val enteredFullScan = CountDownLatch(1)
        val releaseFullScan = CountDownLatch(1)
        val blockingGateway =
            object : TelephonyProviderGateway by backingProvider {
                override fun querySmsSyncDelta(
                    afterProviderId: Long,
                    limit: Int,
                ): ProviderSyncDelta {
                    enteredFullScan.countDown()
                    releaseFullScan.await(5, TimeUnit.SECONDS)
                    return backingProvider.querySmsSyncDelta(afterProviderId, limit)
                }
            }

        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("ar3_vault"), EphemeralAesGcmKeyWrapper())
        val stateMachine =
            VaultTrashStateMachine(
                dao = database.vaultTrashDao(),
                providerGateway = blockingGateway,
                attachmentCrypto = crypto,
                clockMillis = { 1_730_000_000_000L },
            )
        val reconciler =
            TelephonySyncReconciler(
                dao = database.vaultTrashDao(),
                providerGateway = blockingGateway,
                stateMachine = stateMachine,
                clockMillis = { 1_730_000_000_000L },
            )

        val executor = Executors.newFixedThreadPool(2)
        try {
            val fullScanFuture =
                executor.submit<SyncReconciliationReport> {
                    runBlocking { reconciler.reconcileWithProvider(triggeredUri = null) }
                }

            assertTrue("Full collection scan should enter provider query", enteredFullScan.await(5, TimeUnit.SECONDS))

            // Single-row fast path MUST NOT block on collectionSyncMutex
            val singleRowFuture =
                executor.submit<SyncReconciliationReport> {
                    runBlocking { reconciler.reconcileWithProvider(triggeredUri = "content://sms/$incomingId") }
                }
            val singleRowReport = singleRowFuture.get(2, TimeUnit.SECONDS)
            assertEquals(1, singleRowReport.importedProviderMessages)

            releaseFullScan.countDown()
            val fullReport = fullScanFuture.get(5, TimeUnit.SECONDS)
            assertTrue(fullReport.importedProviderMessages >= 1)
        } finally {
            releaseFullScan.countDown()
            executor.shutdownNow()
        }
    }

    // -------------------------------------------------------------------------
    // Finding 2: Batched contact lookup + selective ContentObserver invalidation
    // -------------------------------------------------------------------------

    @Test
    fun `AndroidContactsResolver uses chunked batch queries and selective observer invalidation`() {
        val deltaProvider =
            Robolectric.setupContentProvider(
                DeltaAwareContactsProvider::class.java,
                ContactsContract.AUTHORITY,
            )
        for (i in 1..75) {
            val digits = (9_200_000_000L + i).toString()
            deltaProvider.contactsById[i.toLong()] =
                DeltaContactRow(
                    id = i.toLong(),
                    displayName = "Batch Contact $i",
                    number = "+91$digits",
                    lookupKey = "lk-$i",
                    lastUpdatedMs = 1_000L,
                )
        }

        val resolver = AndroidContactsResolver(app)
        val addresses = (1..75).map { "+91${9_200_000_000L + it}" }
        val resolved = resolver.lookupBatchByPhoneNumbers(addresses)

        assertEquals(75, resolved.size)
        assertEquals("Batch Contact 1", resolved[addresses[0]]?.displayName)
        assertEquals("Batch Contact 75", resolved[addresses[74]]?.displayName)
        // 75 addresses with chunk size 50 => 2 batched Phone.CONTENT_URI queries, 0 PhoneLookup calls
        assertEquals(2, deltaProvider.phoneDataQueryCount.get())
        assertEquals(0, deltaProvider.phoneLookupQueryCount.get())

        // Modify ONLY contact #1 and notify with its specific contact URI
        deltaProvider.contactsById[1L] =
            deltaProvider.contactsById[1L]!!.copy(
                displayName = "Batch Contact 1 Edited",
                lastUpdatedMs = System.currentTimeMillis() + 10_000L,
            )
        val queriesBeforeNotify = deltaProvider.phoneDataQueryCount.get() + deltaProvider.phoneLookupQueryCount.get()
        app.contentResolver.notifyChange(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, 1L),
            null,
        )
        shadowOf(resolver.observerLooper).idleFor(Duration.ofMillis(500L))

        // Contact #75 MUST still be served from cache (0 provider queries)
        val unchanged = resolver.lookupByPhoneNumber(addresses[74])
        assertEquals("Batch Contact 75", unchanged?.displayName)
        assertEquals(
            queriesBeforeNotify,
            deltaProvider.phoneDataQueryCount.get() + deltaProvider.phoneLookupQueryCount.get(),
        )

        // Contact #1 WAS evicted and re-fetched with the updated name
        val updated = resolver.lookupByPhoneNumber(addresses[0])
        assertEquals("Batch Contact 1 Edited", updated?.displayName)
        assertTrue(deltaProvider.phoneLookupQueryCount.get() >= 1)
    }

    // -------------------------------------------------------------------------
    // Finding 3: Draft SMS ingestion in BackgroundInboxSorter
    // -------------------------------------------------------------------------

    @Test
    fun `BackgroundInboxSorter surfaces draft-only and mixed drafts in draftsByThreadKey without polluting unread or Passbook`() =
        runTest {
            val draftSmsProvider = Robolectric.setupContentProvider(DraftCapableSmsProvider::class.java, "sms")
            val now = 1_765_000_000_000L
            // Thread 10: normal inbox message + newer draft
            draftSmsProvider.addRow(
                id = 1L,
                threadId = 10L,
                address = "+919800001111",
                body = "Hey, are you free?",
                date = now - 5_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            draftSmsProvider.addRow(
                id = 2L,
                threadId = 10L,
                address = "+919800001111",
                body = "Almost done, call you in 5",
                date = now,
                read = 0,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )
            // Thread 20: draft-only thread
            draftSmsProvider.addRow(
                id = 3L,
                threadId = 20L,
                address = "+919800002222",
                body = "Unsent draft note",
                date = now - 1_000L,
                read = 0,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )

            val ingestedSmsIds = mutableListOf<String>()
            val recordingIngestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        ingestedSmsIds += messages.map { it.smsId }
                        return emptyMap()
                    }
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    batchIngestor = recordingIngestor,
                    contactsResolver = EmptyContactsResolver,
                )

            val threads = loader.loadThreadsReadOnly()
            val drafts = loader.draftsByThreadKey.value

            assertEquals(2, threads.size)
            assertEquals(2, drafts.size)

            val thread10 = threads.first { it.threadId == 10L }
            assertEquals(0, thread10.unreadCount)
            assertEquals("Almost done, call you in 5", drafts[thread10.threadKey]?.draftBody)

            val thread20 = threads.first { it.threadId == 20L }
            assertEquals(0, thread20.unreadCount)
            assertEquals("Unsent draft note", drafts[thread20.threadKey]?.draftBody)

            // Drafts must NOT be ingested into Passbook
            assertEquals(listOf("sms:1"), ingestedSmsIds)
        }

    // -------------------------------------------------------------------------
    // Finding 4: DeterministicScamDetector wired into InboundSmsPersistenceHandler
    // -------------------------------------------------------------------------

    @Test
    fun `InboundSmsPersistenceHandler flags scam SMS via DeterministicScamDetector and disables smart replies`() {
        Robolectric.setupContentProvider(SimpleInsertProvider::class.java, "sms")
        val dispatcher = ScamRecordingNotificationDispatcher()
        val handler =
            InboundSmsPersistenceHandler(
                context = app,
                notificationDispatcher = dispatcher,
                backgroundInboxSorter = NoOpInboxSorter(),
                notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                contactsResolver = EmptyContactsResolver,
            )

        // Personal mobile number impersonating HDFC Bank with shortened phishing link
        persistSms(
            handler = handler,
            sender = "+919811112222",
            body = "URGENT: Your HDFC Bank KYC is suspended. Update immediately at http://bit.ly/hdfc-kyc-verify",
            timestampMillis = 1_730_000_001_000L,
        )
        // Normal personal message
        persistSms(
            handler = handler,
            sender = "+919811113333",
            body = "See you at lunch around 1pm!",
            timestampMillis = 1_730_000_002_000L,
        )

        assertEquals(2, dispatcher.calls.size)
        assertTrue("Scam SMS must set isScamFlagged = true", dispatcher.calls[0].isScamFlagged)
        assertFalse("Scam SMS must disable smart replies", dispatcher.calls[0].smartRepliesEnabled)
        assertFalse("Benign personal SMS must not be flagged as scam", dispatcher.calls[1].isScamFlagged)
        assertTrue("Benign personal SMS keeps smart replies enabled", dispatcher.calls[1].smartRepliesEnabled)
    }

    // -------------------------------------------------------------------------
    // Finding 5: Unknown-sender quarantine routes SMS & MMS into PassbookDao + ThreadTriageStateDao
    // -------------------------------------------------------------------------

    @Test
    @Suppress("LongMethod")
    fun `unknown sender quarantine mutes notifications and persists quarantine metadata for SMS and MMS`() =
        runBlocking {
            Robolectric.setupContentProvider(SimpleInsertProvider::class.java, "sms")
            Robolectric.setupContentProvider(SimpleInsertProvider::class.java, "mms")
            val dispatcher = ScamRecordingNotificationDispatcher()
            val quarantinePrefs = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true)
            val contactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val smsHandler =
                InboundSmsPersistenceHandler(
                    context = app,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpInboxSorter(),
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    contactsResolver = contactsResolver,
                    preferenceReader = quarantinePrefs,
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                )
            persistSms(
                handler = smsHandler,
                sender = "+919877776666",
                body = "Hello unknown sender offer",
                timestampMillis = 1_730_000_010_000L,
            )

            val mmsHandler =
                InboundMmsPersistenceHandler(
                    context = app,
                    smsTransportGateway = NoOpSmsTransportGateway(),
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = false
                        },
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = app,
                            notificationDispatcher = dispatcher,
                            backgroundInboxSorter = NoOpInboxSorter(),
                            notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                            contactsResolver = contactsResolver,
                            preferenceReader = quarantinePrefs,
                            passbookDao = database.passbookDao(),
                            threadTriageStateDao = database.threadTriageStateDao(),
                        ),
                )
            val mmsPdu =
                MmsPduCodec.encode(
                    NotificationIndPdu(
                        transactionId = "txn-quarantine-1",
                        from = MmsAddress("+919877775555"),
                        subject = MmsEncodedText("Unknown MMS"),
                        contentLocation = "http://mms.example/q1",
                        messageSizeBytes = 2048L,
                        expirySeconds = 3600L,
                    ),
                )
            mmsHandler.persistAndDownloadInboundMmsSuspend(wapPushPduBytes = mmsPdu, subId = 1)

            // Notifications must be muted for both quarantined messages
            assertEquals(0, dispatcher.calls.size)
            assertEquals(0, dispatcher.mmsCalls.size)

            // Both SMS and MMS must be persisted in PassbookDao for feature/blocking quarantine inspection
            val storedMeta = database.passbookDao().getAllMessagesSnapshot()
            assertTrue(storedMeta.any { it.senderAddress == "+919877776666" })
            assertTrue(storedMeta.any { it.senderAddress == "+919877775555" })

            // Threads must be archived + muted in ThreadTriageStateDao
            val triageStates = database.threadTriageStateDao().getAll()
            assertTrue(triageStates.size >= 2)
            assertTrue(triageStates.all { it.isArchived && it.isMuted })
        }

    // -------------------------------------------------------------------------
    // Finding 6 (Sorter side): Skip finalizePassbookSnapshot on non-financial incremental sync
    // -------------------------------------------------------------------------

    @Test
    fun `incremental non-financial SMS sync skips finalizePassbookSnapshot while financial SMS triggers it`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(DraftCapableSmsProvider::class.java, "sms")
            val now = 1_765_000_000_000L
            smsProvider.addRow(
                id = 1L,
                threadId = 1L,
                address = "+919800001001",
                body = "Initial chat",
                date = now - 10_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )

            val finalizeCalls = AtomicInteger(0)
            val scorer = JointSmsScorer()
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> =
                        messages.associate { sms ->
                            val decision =
                                scorer.classify(
                                    IncomingSms(
                                        messageId = sms.smsId,
                                        sender = sms.senderAddress,
                                        body = sms.body,
                                        timestampEpochMs = sms.timestampEpochMs,
                                    ),
                                )
                            sms.smsId to decision
                        }

                    override suspend fun finalizePassbookSnapshot() {
                        finalizeCalls.incrementAndGet()
                    }
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    batchIngestor = ingestor,
                    contactsResolver = EmptyContactsResolver,
                )

            // Initial full scan always finalizes once
            loader.loadThreadsReadOnly()
            assertEquals(1, finalizeCalls.get())

            // Incremental non-financial personal SMS should skip finalizePassbookSnapshot
            smsProvider.addRow(
                id = 2L,
                threadId = 1L,
                address = "+919800001001",
                body = "Are we still on for coffee?",
                date = now - 5_000L,
                read = 0,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            loader.loadThreadsReadOnly()
            assertEquals(1, finalizeCalls.get())

            // Incremental financial SMS MUST trigger finalizePassbookSnapshot
            smsProvider.addRow(
                id = 3L,
                threadId = 2L,
                address = "VM-HDFCBK",
                body = "Rs.500 debited from A/c XX1234",
                date = now,
                read = 0,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            loader.loadThreadsReadOnly()
            assertEquals(2, finalizeCalls.get())
        }

    // -------------------------------------------------------------------------
    // Finding 7: ContactDisplayNameCache & TelephonyTimeFormatters
    // -------------------------------------------------------------------------

    @Test
    fun `ContactDisplayNameCache caches hits and misses, invalidates on generation change, and clears on revocation`() {
        val permission = AtomicBoolean(true)
        val lookupCount = AtomicInteger(0)
        val names = mutableMapOf("+919800001111" to "Alice", "+919800002222" to "Bob")
        val resolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = permission.get()

                override fun lookupByPhoneNumber(address: String): ContactSummary? {
                    lookupCount.incrementAndGet()
                    val name = names[address] ?: return null
                    return ContactSummary(displayName = name, phoneNumber = address)
                }

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        val cache = ContactDisplayNameCache(maxEntries = 2)
        assertEquals("Alice", resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache)["+919800001111"])
        assertEquals("Alice", resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache)["+919800001111"])
        assertEquals(1, lookupCount.get())

        // Negative miss is also cached
        assertNull(resolver.resolveDisplayNamesBatchCached(listOf("+919999999999"), cache)["+919999999999"])
        assertNull(resolver.resolveDisplayNamesBatchCached(listOf("+919999999999"), cache)["+919999999999"])
        assertEquals(2, lookupCount.get())

        // Generation invalidation clears stale entries
        cache.syncGeneration(currentGeneration = 2L)
        assertEquals(0, cache.size)
        names["+919800001111"] = "Alice Updated"
        assertEquals(
            "Alice Updated",
            resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache)["+919800001111"],
        )
        assertEquals(3, lookupCount.get())

        // Permission revocation immediately returns empty and clears cache
        permission.set(false)
        assertTrue(resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache).isEmpty())
        assertEquals(0, cache.size)
    }

    @Test
    fun `TelephonyTimeFormatters formats time-only and date-time consistently`() {
        // 2026-11-15T14:30:00Z
        val epochMillis = 1_794_753_000_000L
        val timeOnly = TelephonyTimeFormatters.formatTimeOnly(epochMillis, ZoneOffset.UTC, Locale.US)
        val dateTime = TelephonyTimeFormatters.formatDateTime(epochMillis, ZoneOffset.UTC, Locale.US)

        assertTrue("Expected formatted time, got: $timeOnly", timeOnly.contains("2:30"))
        assertTrue(
            "Expected formatted date-time to include month and time, got: $dateTime",
            dateTime.contains("Nov") && dateTime.contains("2:30"),
        )
    }

    // -------------------------------------------------------------------------
    // Helpers & Fakes
    // -------------------------------------------------------------------------

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState =
                        MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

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

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )

    private fun persistSms(
        handler: InboundSmsPersistenceHandler,
        sender: String,
        body: String,
        timestampMillis: Long,
    ) {
        val message = build3gppSmsMessage(sender, body)
        assertNotNull(message)
        kotlinx.coroutines.runBlocking {
            handler.persistInboundSmsSuspend(
                messages = arrayOf(message),
                subId = 1,
                receivedAtEpochMs = timestampMillis,
            )
        }
    }

    private fun build3gppSmsMessage(
        sender: String,
        body: String,
    ): SmsMessage {
        val out = ByteArrayOutputStream()
        out.write(0x00)
        out.write(0x04)
        val isNumeric = sender.all { it.isDigit() || it == '+' }
        if (isNumeric) {
            val digits = sender.filter { it.isDigit() }
            out.write(digits.length)
            out.write(if (sender.startsWith("+")) 0x91 else 0x81)
            var i = 0
            while (i < digits.length) {
                val low = digits[i].digitToInt()
                val high = if (i + 1 < digits.length) digits[i + 1].digitToInt() else 0x0F
                out.write((high shl 4) or low)
                i += 2
            }
        } else {
            val septets = sender.map { it.code and 0x7F }
            out.write((septets.size * 7 + 3) / 4)
            out.write(0xD0)
            out.write(packGsm7Bit(septets))
        }
        out.write(0x00)
        out.write(0x08)
        out.write(byteArrayOf(0x62, 0x21, 0x70, 0x01, 0x51, 0x03, 0x00))
        val ucs2 = body.toByteArray(Charsets.UTF_16BE)
        out.write(ucs2.size)
        out.write(ucs2)
        return SmsMessage.createFromPdu(out.toByteArray(), "3gpp")
    }

    private fun packGsm7Bit(septets: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        var bitBuffer = 0
        var bitCount = 0
        for (septet in septets) {
            bitBuffer = bitBuffer or ((septet and 0x7F) shl bitCount)
            bitCount += 7
            while (bitCount >= 8) {
                out.write(bitBuffer and 0xFF)
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }
        if (bitCount > 0) out.write(bitBuffer and 0xFF)
        return out.toByteArray()
    }

    data class RecordedSmsNotification(
        val sender: String,
        val isScamFlagged: Boolean,
        val smartRepliesEnabled: Boolean,
        val category: SmsCategory?,
    )

    class ScamRecordingNotificationDispatcher : SmsNotificationDispatcher {
        val calls = mutableListOf<RecordedSmsNotification>()
        val mmsCalls = mutableListOf<String>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            calls += RecordedSmsNotification(sender, isScamFlagged = false, smartRepliesEnabled = true, category = null)
        }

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
        ) {
            calls += RecordedSmsNotification(sender, isScamFlagged, smartRepliesEnabled, category)
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            mmsCalls += sender.orEmpty()
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class NoOpSmsTransportGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    class SimpleInsertProvider : ContentProvider() {
        private var nextId = 1L

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = ContentUris.withAppendedId(uri, nextId++)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))

        override fun getType(uri: Uri): String? = null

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

    data class DeltaContactRow(
        val id: Long,
        val displayName: String,
        val number: String,
        val lookupKey: String,
        val lastUpdatedMs: Long,
    )

    class DeltaAwareContactsProvider : ContentProvider() {
        val contactsById = LinkedHashMap<Long, DeltaContactRow>()
        val phoneDataQueryCount = AtomicInteger(0)
        val phoneLookupQueryCount = AtomicInteger(0)

        override fun onCreate(): Boolean = true

        @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val uriStr = uri.toString()
            return when {
                uriStr.startsWith(ContactsContract.PhoneLookup.CONTENT_FILTER_URI.toString()) -> {
                    phoneLookupQueryCount.incrementAndGet()
                    val digits =
                        uri.lastPathSegment
                            .orEmpty()
                            .filter { it.isDigit() }
                            .takeLast(10)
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
                    contactsById.values.firstOrNull { it.number.filter { c -> c.isDigit() }.takeLast(10) == digits }?.let { row ->
                        cursor.addRow(arrayOf<Any?>(row.displayName, row.number, null, row.lookupKey, 2, null))
                    }
                    cursor
                }
                uriStr.startsWith(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                        .toString(),
                ) -> {
                    phoneDataQueryCount.incrementAndGet()
                    val argDigits =
                        selectionArgs
                            ?.mapNotNull { it.filter { c -> c.isDigit() }.takeLast(10).takeIf { d -> d.isNotEmpty() } }
                            ?.toSet()
                            .orEmpty()
                    val cursor =
                        MatrixCursor(
                            arrayOf(
                                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                ContactsContract.CommonDataKinds.Phone.NUMBER,
                                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                                ContactsContract.CommonDataKinds.Phone.TYPE,
                                ContactsContract.CommonDataKinds.Phone.LABEL,
                                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                            ),
                        )
                    for (row in contactsById.values) {
                        val rowDigits = row.number.filter { it.isDigit() }.takeLast(10)
                        if (argDigits.isEmpty() || rowDigits in argDigits) {
                            cursor.addRow(arrayOf<Any?>(row.displayName, row.number, null, 2, null, row.lookupKey))
                        }
                    }
                    cursor
                }
                uriStr.startsWith(ContactsContract.DeletedContacts.CONTENT_URI.toString()) -> {
                    MatrixCursor(arrayOf(ContactsContract.DeletedContacts.CONTACT_ID))
                }
                uriStr.startsWith(ContactsContract.Contacts.CONTENT_URI.toString()) -> {
                    val cursor =
                        MatrixCursor(
                            arrayOf(
                                ContactsContract.Contacts.LOOKUP_KEY,
                                ContactsContract.Contacts.DISPLAY_NAME,
                            ),
                        )
                    if (selection?.contains("${ContactsContract.Contacts._ID} = ?") == true) {
                        val targetId = selectionArgs?.firstOrNull()?.toLongOrNull()
                        contactsById[targetId]?.let { row ->
                            cursor.addRow(arrayOf(row.lookupKey, row.displayName))
                        }
                    } else if (selection?.contains(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP) == true) {
                        val sinceMs = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                        for (row in contactsById.values) {
                            if (row.lastUpdatedMs >= sinceMs) {
                                cursor.addRow(arrayOf(row.lookupKey, row.displayName))
                            }
                        }
                    }
                    cursor
                }
                else -> MatrixCursor(projection ?: arrayOf(BaseColumns._ID))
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

    class DraftCapableSmsProvider : ContentProvider() {
        private val rows = ArrayList<Array<Any?>>()

        @Suppress("LongParameterList")
        fun addRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            date: Long,
            read: Int,
            type: Int,
        ) {
            rows += arrayOf(id, threadId, address, body, date, date, read, type, -1)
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
