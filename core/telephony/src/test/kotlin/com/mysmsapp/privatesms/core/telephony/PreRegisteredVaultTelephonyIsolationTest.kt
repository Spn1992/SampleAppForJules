@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAutoReplyEvaluator
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeEvaluationOutcome
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeInboundCandidate
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSkipReason
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultOutboundMmsCustodyHelper
import com.mysmsapp.privatesms.core.telephony.custody.shouldQuarantineUnknownSenderSuspend
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PreRegisteredVaultTelephonyIsolationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var preRegisteredStore: VaultPreRegisteredContactsStore
    private lateinit var membershipResolver: VaultMembershipResolver
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var zeroWriteSmsProvider: ZeroWriteSmsContentProvider
    private var clockMillis: Long = 1_735_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = database.vaultTrashDao()
        preRegisteredStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
        membershipResolver = VaultMembershipResolver(vaultDao, preRegisteredStore)
        attachmentCrypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("vault_isolation_crypto"),
                EphemeralAesGcmKeyWrapper(),
            )
        zeroWriteSmsProvider = Robolectric.setupContentProvider(ZeroWriteSmsContentProvider::class.java, "sms")
        zeroWriteSmsProvider.resetCounts()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun buildOutboundHandler(
        transport: SmsTransportGateway,
        dispatcher: SmsNotificationDispatcher = RecordingNotificationDispatcher(),
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = transport,
            notificationDispatcher = dispatcher,
            providerStore = TelephonySmsProviderStore(context, NoOpBackgroundInboxSorter()),
            smsRoleController = FakeSmsRoleController(),
            activeSimProvider = FakeDualSimProvider(),
            vaultTrashDaoProvider = { vaultDao },
            vaultMembershipResolverProvider = { membershipResolver },
            preRegisteredVaultContactsStoreProvider = { preRegisteredStore },
        )

    @Test
    fun `outbound SMS to pre-registered contact routes to VAULT_OWNED and never writes to Telephony Sms`() =
        runTest {
            assertTrue(
                preRegisteredStore
                    .registerContact(rawAddress = "+15550100001", displayName = "Private Contact", nowMillis = clockMillis)
                    .isSuccess,
            )
            assertTrue(vaultDao.getAllVaultedThreads().isEmpty())

            val transport = RecordingSmsTransportGateway()
            val handler = buildOutboundHandler(transport)

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+1 (555) 010-0001"),
                    body = "Confidential outbound message",
                    subId = 1,
                    timestampEpochMs = clockMillis,
                )

            assertTrue("Expected OutboundSmsResult.Sent, got $result", result is OutboundSmsResult.Sent)
            val sent = result as OutboundSmsResult.Sent
            assertTrue(
                "Expected vault URI, got ${sent.messageUris}",
                sent.messageUris
                    .single()
                    .toString()
                    .startsWith("privatevault://"),
            )
            assertEquals("Public Telephony.Sms must never be written", 0, zeroWriteSmsProvider.insertCount.get())
            assertEquals(1, transport.sentMessages.size)

            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            assertEquals(MessageProtocol.SMS, vaultRows.single().protocol)
        }

    @Test
    fun `direct vault SMS with threadId 0 registers recipient in pre-registered store so subsequent standard send stays vaulted`() =
        runTest {
            val transport = RecordingSmsTransportGateway()
            val handler = buildOutboundHandler(transport)

            val firstResult =
                handler.sendVaultSmsSuspend(
                    threadId = 0L,
                    recipient = "+15550100001",
                    displayTitle = "Direct Contact",
                    body = "Direct vault first text",
                    subId = 1,
                    timestampEpochMs = clockMillis,
                )
            assertTrue("Expected OutboundSmsResult.Sent, got $firstResult", firstResult is OutboundSmsResult.Sent)
            assertEquals(0, zeroWriteSmsProvider.insertCount.get())
            assertNull("Must never write thread_id=0 sentinel into vaulted_thread_rule", vaultDao.getVaultedThread(0L))
            assertTrue("+15550100001" in preRegisteredStore.getNormalizedAddressesStrict())

            val secondResult =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15550100001"),
                    body = "Follow-up from standard composer",
                    subId = 1,
                    timestampEpochMs = clockMillis + 1_000L,
                )
            assertTrue("Expected OutboundSmsResult.Sent, got $secondResult", secondResult is OutboundSmsResult.Sent)
            assertTrue(
                (secondResult as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
                    .toString()
                    .startsWith("privatevault://"),
            )
            assertEquals(0, zeroWriteSmsProvider.insertCount.get())
        }

    @Test
    fun `sending two direct vault MMS messages with threadId 0 preserves both contacts without colliding on thread_id 0`() =
        runTest {
            val sendReqA =
                VaultOutboundMmsCustodyHelper.buildSendReq(
                    recipient = "+15550100001",
                    textBody = "Direct MMS A",
                    preparedAttachments = emptyList(),
                    carrierConfig = MmsCarrierConfig(subscriptionId = 1),
                    requestedDeliveryReport = false,
                    transactionId = "vtx-direct-a",
                    timestampEpochMs = clockMillis,
                )
            val sendReqB =
                VaultOutboundMmsCustodyHelper.buildSendReq(
                    recipient = "+15550100002",
                    textBody = "Direct MMS B",
                    preparedAttachments = emptyList(),
                    carrierConfig = MmsCarrierConfig(subscriptionId = 1),
                    requestedDeliveryReport = false,
                    transactionId = "vtx-direct-b",
                    timestampEpochMs = clockMillis + 1_000L,
                )

            val persistedIdA =
                VaultOutboundMmsCustodyHelper.encryptAndPersistOutboundMms(
                    vaultDao = vaultDao,
                    attachmentCrypto = attachmentCrypto,
                    creatorPackageName = context.packageName,
                    threadId = 0L,
                    recipient = "+15550100001",
                    normalizedAddress = "+15550100001",
                    displayTitle = "Contact A",
                    preview = "Direct MMS A",
                    sendReq = sendReqA,
                    encodedSizeBytes = 128,
                    subId = 1,
                    simSlot = 0,
                    timestampEpochMs = clockMillis,
                    textOnly = true,
                    preRegisteredContactsStore = preRegisteredStore,
                )
            val persistedIdB =
                VaultOutboundMmsCustodyHelper.encryptAndPersistOutboundMms(
                    vaultDao = vaultDao,
                    attachmentCrypto = attachmentCrypto,
                    creatorPackageName = context.packageName,
                    threadId = 0L,
                    recipient = "+15550100002",
                    normalizedAddress = "+15550100002",
                    displayTitle = "Contact B",
                    preview = "Direct MMS B",
                    sendReq = sendReqB,
                    encodedSizeBytes = 128,
                    subId = 1,
                    simSlot = 0,
                    timestampEpochMs = clockMillis + 1_000L,
                    textOnly = true,
                    preRegisteredContactsStore = preRegisteredStore,
                )

            assertTrue(persistedIdA > 0L)
            assertTrue(persistedIdB > 0L)
            assertNull("Must never write thread_id=0 sentinel into vaulted_thread_rule", vaultDao.getVaultedThread(0L))
            assertTrue(vaultDao.getAllVaultedThreads().isEmpty())

            val registered = preRegisteredStore.getNormalizedAddressesStrict()
            assertTrue("+15550100001" in registered)
            assertTrue("+15550100002" in registered)
            assertTrue(membershipResolver.isThreadOrAddressVaulted(threadId = null, address = "+15550100001"))
            assertTrue(membershipResolver.isThreadOrAddressVaulted(threadId = null, address = "+15550100002"))
        }

    @Test
    fun `undownloaded MMS from pre-registered contact skips quarantine, skips public notification, and posts discreet vault alert`() =
        runTest {
            preRegisteredStore.registerContact(rawAddress = "+15550100001", nowMillis = clockMillis)

            val dispatcher = RecordingNotificationDispatcher()
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = vaultDao,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = null,
                    conversationNotificationPreferenceDao = null,
                    appMetadataDao = database.appMetadataDao(),
                )
            val quarantineEnabledPrefs =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersEnabled = true,
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpBackgroundInboxSorter(),
                    notificationPrivacyFilter = privacyFilter,
                    preferenceReader = quarantineEnabledPrefs,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    vaultTrashDao = vaultDao,
                    vaultMembershipResolver = membershipResolver,
                    isUserUnlocked = { true },
                )

            // Direct quarantine guard check
            val quarantined =
                shouldQuarantineUnknownSenderSuspend(
                    context = context,
                    preferenceReader = quarantineEnabledPrefs,
                    contactsResolver = EmptyContactsResolver,
                    senderAddress = "+1 (555) 010-0001",
                    trustedSenderDaoProvider = { database.trustedSenderDao() },
                    vaultTrashDaoProvider = { vaultDao },
                    vaultMembershipResolverProvider = { membershipResolver },
                    threadId = 700L,
                    isUserUnlocked = { true },
                )
            assertFalse("Pre-registered vault contact must never be quarantined", quarantined)

            // Undownloaded MMS (retryableDownloadPending = true) through full post-persistence coordinator
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/inbox/99"),
                    senderAddress = "+15550100001",
                    subject = "Confidential MMS",
                    previewText = "",
                    retryableDownloadPending = true,
                    subId = 1,
                    threadId = 700L,
                    receivedAtEpochMs = clockMillis,
                ),
            )

            assertEquals("Public MMS notification must be suppressed", 0, dispatcher.incomingMmsCount.get())
            assertEquals("Discreet vault notification must be posted", 1, dispatcher.discreetVaultCount.get())
            assertTrue(
                "No quarantine triage state may be written for pre-registered vault contact",
                database.threadTriageStateDao().getAll().isEmpty(),
            )
        }

    @Test
    fun `away mode auto-reply is suppressed for pre-registered vault contact with no vaulted_thread_rule`() =
        runTest {
            preRegisteredStore.registerContact(rawAddress = "+15550100001", nowMillis = clockMillis)
            val prefsStore = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
            prefsStore.setEnabled(true, nowMillis = clockMillis)
            prefsStore.setCooldownMinutes(30, nowMillis = clockMillis)
            prefsStore.setActivePreset(AwayModePreset.DRIVING, nowMillis = clockMillis)

            var outboundSent = false
            val evaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = prefsStore,
                    sendOutboundSms = { _, _, subId, _ ->
                        outboundSent = true
                        OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")), subId)
                    },
                    vaultTrashDao = vaultDao,
                    vaultMembershipResolver = membershipResolver,
                    clockMillis = { clockMillis + 5_000L },
                )

            val outcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+1 (555) 010-0001",
                        body = "Are you free?",
                        subId = 1,
                        threadId = 800L,
                        receivedAtEpochMs = clockMillis + 5_000L,
                        isSavedContact = true,
                    ),
                )

            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD), outcome)
            assertFalse("Away Mode must never send an auto-reply to a pre-registered vault contact", outboundSent)
        }

    @Test
    fun `inbox thread loader hidden filters hide drafts and MMS addressed to pre-registered vault contacts`() =
        runTest {
            preRegisteredStore.registerContact(rawAddress = "+15550100001", nowMillis = clockMillis)

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard =
                        TelephonyAccessGuard(
                            onboardingStateStore =
                                object : OnboardingStateStore {
                                    override val completionState: StateFlow<OnboardingCompletionState> =
                                        MutableStateFlow(OnboardingCompletionState.Completed)

                                    override suspend fun markOnboardingCompleted() = Unit
                                },
                            smsRoleController = FakeSmsRoleController(),
                        ),
                    vaultTrashDao = vaultDao,
                    vaultMembershipResolver = membershipResolver,
                )

            val filters = loader.loadPassHiddenFilters()
            assertTrue(filters.hiddenDraftFilter.isHidden(threadId = 900L, address = "+1 (555) 010-0001"))
            assertTrue(filters.vaultedMmsFilter.isVaulted(threadId = 900L, address = "+15550100001"))
            assertFalse(filters.hiddenDraftFilter.isHidden(threadId = 901L, address = "+15550109999"))
            assertFalse(filters.vaultedMmsFilter.isVaulted(threadId = 901L, address = "+15550109999"))
        }

    @Test
    fun `reconciler migrates legacy thread_id 0 sentinel row into pre-registered store and removes sentinel row`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 0L,
                    normalizedAddressKey = "+15550100001",
                    lockedAtMillis = clockMillis - 10_000L,
                ),
            )

            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("reconciler_mms_parts"))
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = attachmentCrypto,
                    clockMillis = { clockMillis },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clockMillis },
                    vaultMembershipResolver = membershipResolver,
                )

            val smsId = provider.seedSms(address = "+1 555-010-0001", body = "Message after legacy sentinel")
            val report = reconciler.reconcileWithProvider()

            assertNull("Legacy thread_id=0 sentinel row must be cleaned up", vaultDao.getVaultedThread(0L))
            assertTrue("+15550100001" in preRegisteredStore.getNormalizedAddressesStrict())
            assertEquals(1, report.autoVaultedIncomingMessages)
            assertNull(provider.readSmsEnvelope(smsId))
        }

    @Test
    fun `outbound custody fails closed on malformed pre-registered metadata and never writes to Telephony Sms`() =
        runTest {
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{broken-json",
                    createdAtEpochMillis = clockMillis,
                    updatedAtEpochMillis = clockMillis,
                ),
            )

            val transport = RecordingSmsTransportGateway()
            val handler = buildOutboundHandler(transport)

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15550109999"),
                    body = "Should fail closed",
                    subId = 1,
                    timestampEpochMs = clockMillis,
                )

            assertTrue("Expected OutboundSmsResult.Failed on malformed metadata, got $result", result is OutboundSmsResult.Failed)
            assertEquals(0, zeroWriteSmsProvider.insertCount.get())
            assertTrue(transport.sentMessages.isEmpty())
        }

    private class FakeSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeDualSimProvider : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    carrierName = "Carrier A",
                    displayName = "SIM 1",
                    isDefaultSms = true,
                ),
            )

        override fun getDefaultSmsSubscriptionId(): Int = 1
    }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        val sentMessages = mutableListOf<Pair<String, String>>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentMessages.add(destinationAddress to body)
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            sentMessages.add(destinationAddress to body)
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val incomingSmsCount = AtomicInteger(0)
        val incomingMmsCount = AtomicInteger(0)
        val discreetVaultCount = AtomicInteger(0)

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            incomingSmsCount.incrementAndGet()
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            incomingMmsCount.incrementAndGet()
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
            incomingMmsCount.incrementAndGet()
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) = Unit

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
        ) = Unit

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) = Unit

        override suspend fun notifyDiscreetVaultMessageSuspend(
            threadId: Long?,
            sender: String?,
            messageUri: Uri?,
            messageBody: String?,
            routingOptions: IncomingNotificationRoutingOptions,
        ): Boolean {
            discreetVaultCount.incrementAndGet()
            return true
        }
    }

    private class NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    class ZeroWriteSmsContentProvider : ContentProvider() {
        val insertCount = AtomicInteger(0)

        fun resetCounts() {
            insertCount.set(0)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            insertCount.incrementAndGet()
            return Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, "999")
        }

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
