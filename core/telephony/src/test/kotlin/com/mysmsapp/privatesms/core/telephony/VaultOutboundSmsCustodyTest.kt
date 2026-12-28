package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.manifest.QuickReplySendStatusReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VaultOutboundSmsCustodyTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var smsProvider: RecordingZeroWriteSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        vaultDao = database.vaultTrashDao()
        smsProvider = Robolectric.setupContentProvider(RecordingZeroWriteSmsProvider::class.java, "sms")
        smsProvider.resetCounts()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sendVaultSmsSuspend_persistsAtomicallyBeforeTransport_withZeroProviderWritesAndZeroFts() =
        runTest {
            var persistedBeforeDispatch = false
            val gateway =
                RecordingVaultSmsGateway(
                    onBeforeSend = {
                        // Golden Message Safety: row must ALREADY be in SQLCipher before radio dispatch.
                        val rows = runBlocking { vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED) }
                        persistedBeforeDispatch =
                            rows.size == 1 &&
                            rows.first().providerMessageId == null &&
                            rows.first().isOutbound == true
                    },
                )
            val dispatcher = RecordingVaultNotificationDispatcher()
            val handler = createHandler(gateway = gateway, dispatcher = dispatcher)

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Meet at 9pm confidential",
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                )

            assertTrue("Expected Sent result, got $result", result is OutboundSmsResult.Sent)
            assertTrue("Outbound SMS must be persisted in SQLCipher BEFORE transport dispatch", persistedBeforeDispatch)
            val sentUri = (result as OutboundSmsResult.Sent).messageUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(sentUri)
            assertNotNull("Expected privatevault://sms/<id> URI, got $sentUri", metaId)

            // Verify zero writes to Android's public Telephony.Sms provider
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
            assertEquals(0, smsProvider.deleteCount.get())

            // Verify SQLCipher state
            val meta = vaultDao.getMessageMetaById(metaId!!)
            assertNotNull(meta)
            assertEquals(MessageStorageState.VAULT_OWNED, meta!!.storageState)
            assertNull("Vault outbound SMS must have providerMessageId == null", meta.providerMessageId)
            assertEquals(true, meta.isOutbound)
            assertEquals(42L, meta.threadId)
            assertEquals(2, meta.subscriptionId)

            val envelope = vaultDao.getArchivedSms(metaId)
            assertNotNull(envelope)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, envelope!!.smsType)
            assertEquals("Meet at 9pm confidential", envelope.body)
            assertEquals(0L, envelope.originalProviderId)

            // Verify zero FTS entries
            val ftsMatches = vaultDao.searchProviderBackedMessages("confidential*")
            assertTrue("Vault outbound SMS must NEVER be indexed in message_search_fts", ftsMatches.isEmpty())

            // Verify PendingIntent carries internal vault URI and empty recipient (no PII)
            val sentPendingIntent = gateway.lastSentIntent
            assertNotNull(sentPendingIntent)
            val shadowIntent = Shadows.shadowOf(sentPendingIntent).savedIntent
            assertEquals(sentUri, shadowIntent.data)
            assertEquals("", shadowIntent.getStringExtra(QuickReplySendStatusReceiver.EXTRA_RECIPIENT))
        }

    @Suppress("LongMethod")
    @Test
    fun sendVaultSmsSuspend_singleAndMultipartCarrierOutcomes_updateSqlCipherAndDiscreetAlertOnly() =
        runTest {
            val gateway = RecordingVaultSmsGateway()
            val dispatcher = RecordingVaultNotificationDispatcher()
            val handler = createHandler(gateway = gateway, dispatcher = dispatcher)

            // 1. Multipart success (3 parts)
            val sentResult =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Part 1 + Part 2 + Part 3",
                    subId = 1,
                    timestampEpochMs = 1_760_000_000_000L,
                ) as OutboundSmsResult.Sent
            val uri1 = sentResult.messageUris.single()
            val metaId1 = VaultSmsUriContract.parseMessageMetaId(uri1)!!

            handler.onSendStatusResultSuspend(
                smsUri = uri1,
                recipient = "",
                partIndex = 0,
                totalParts = 3,
                resultCode = Activity.RESULT_OK,
                timestampEpochMs = 1_760_000_001_000L,
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, vaultDao.getArchivedSms(metaId1)!!.smsType)

            handler.onSendStatusResultSuspend(
                smsUri = uri1,
                recipient = "",
                partIndex = 1,
                totalParts = 3,
                resultCode = Activity.RESULT_OK,
                timestampEpochMs = 1_760_000_002_000L,
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, vaultDao.getArchivedSms(metaId1)!!.smsType)

            handler.onSendStatusResultSuspend(
                smsUri = uri1,
                recipient = "",
                partIndex = 2,
                totalParts = 3,
                resultCode = Activity.RESULT_OK,
                timestampEpochMs = 1_760_000_003_000L,
            )
            val sentEnvelope = vaultDao.getArchivedSms(metaId1)!!
            assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, sentEnvelope.smsType)
            assertEquals(1_760_000_003_000L, sentEnvelope.dateSentMillis)

            // 2. Carrier failure -> marks FAILED in SQLCipher and fires discreet vault alert (never public failed alert)
            val failSend =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Second secret reply",
                    subId = 1,
                    timestampEpochMs = 1_760_000_010_000L,
                ) as OutboundSmsResult.Sent
            val uri2 = failSend.messageUris.single()
            val metaId2 = VaultSmsUriContract.parseMessageMetaId(uri2)!!

            handler.onSendStatusResultSuspend(
                smsUri = uri2,
                recipient = "",
                partIndex = 0,
                totalParts = 2,
                resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                timestampEpochMs = 1_760_000_011_000L,
            )
            val failedEnvelope = vaultDao.getArchivedSms(metaId2)!!
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, failedEnvelope.smsType)
            assertEquals(SmsManager.RESULT_ERROR_NO_SERVICE, failedEnvelope.errorCode)
            assertEquals(1, dispatcher.discreetVaultCalls)
            assertEquals(0, dispatcher.publicFailedCalls)
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
        }

    @Test
    fun deliveryStatusReceiver_acceptsVaultUriAndUpdatesSqlCipherDeliveryStatus() =
        runTest {
            val gateway = RecordingVaultSmsGateway()
            val dispatcher = RecordingVaultNotificationDispatcher()
            val handler = createHandler(gateway = gateway, dispatcher = dispatcher)

            val sentResult =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Delivery tracked vault SMS",
                    subId = 1,
                    timestampEpochMs = 1_760_000_020_000L,
                ) as OutboundSmsResult.Sent
            val vaultUri = sentResult.messageUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(vaultUri)!!

            val receiver =
                SmsDeliveryStatusReceiver(
                    accessGuardOverride = createAllowAllAccessGuard(),
                    outboundHandlerOverride = handler,
                    asyncDispatcher = Dispatchers.Unconfined,
                )
            val intent =
                Intent().apply {
                    data = vaultUri
                    putExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, 0)
                    putExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, 1)
                }
            val pendingResult =
                ReflectionHelpers.callConstructor(
                    BroadcastReceiver.PendingResult::class.java,
                    ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, Activity.RESULT_OK),
                    ReflectionHelpers.ClassParameter.from(String::class.java, null),
                    ReflectionHelpers.ClassParameter.from(Bundle::class.java, null),
                    ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                    ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                    ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                    ReflectionHelpers.ClassParameter.from(IBinder::class.java, null),
                    ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                    ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                )
            ReflectionHelpers.setField(receiver, "mPendingResult", pendingResult)
            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            assertEquals(Telephony.Sms.STATUS_COMPLETE, vaultDao.getArchivedSms(metaId)!!.status)
            assertEquals(0, smsProvider.updateCount.get())
        }

    @Test
    fun retryVaultSmsSuspend_resetsFailedRowAndRedispachesWithoutProviderWrites() =
        runTest {
            val gateway = RecordingVaultSmsGateway(throwOnSend = true)
            val dispatcher = RecordingVaultNotificationDispatcher()
            val handler = createHandler(gateway = gateway, dispatcher = dispatcher)

            val initial =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Retryable vault reply",
                    subId = 1,
                    timestampEpochMs = 1_760_000_030_000L,
                )
            assertTrue(initial is OutboundSmsResult.Failed)
            val failedUri = (initial as OutboundSmsResult.Failed).failedUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(failedUri)!!
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, vaultDao.getArchivedSms(metaId)!!.smsType)
            assertEquals(1, dispatcher.discreetVaultCalls)
            assertEquals(0, dispatcher.publicFailedCalls)

            // Now allow transport to succeed and retry
            gateway.throwOnSend = false
            val retryResult = handler.retryVaultSmsSuspend(messageMetaId = metaId, subIdOverride = 2)
            assertTrue("Expected retry Sent, got $retryResult", retryResult is OutboundSmsResult.Sent)
            val retriedEnvelope = vaultDao.getArchivedSms(metaId)!!
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, retriedEnvelope.smsType)
            assertEquals(2, retriedEnvelope.subId)

            handler.onSendStatusResultSuspend(
                smsUri = failedUri,
                recipient = "",
                partIndex = 0,
                totalParts = 1,
                resultCode = Activity.RESULT_OK,
                timestampEpochMs = 1_760_000_035_000L,
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, vaultDao.getArchivedSms(metaId)!!.smsType)
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
            assertTrue(handler.inFlightVaultRetryIds.value.isEmpty())
        }

    @Test
    fun retryVaultSmsSuspend_rejectsNonFailedRowsEvenWithInactiveSim_andDaoRequiresFailedType() =
        runTest {
            val gateway = RecordingVaultSmsGateway()
            val handler = createHandler(gateway = gateway, dispatcher = RecordingVaultNotificationDispatcher())
            val nonFailedTypes =
                listOf(
                    Telephony.Sms.MESSAGE_TYPE_INBOX,
                    Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                    Telephony.Sms.MESSAGE_TYPE_SENT,
                )

            for (smsType in nonFailedTypes) {
                val seeded =
                    handler.sendVaultSmsSuspend(
                        threadId = 42L,
                        recipient = "+15551234567",
                        displayTitle = "Alex Secret",
                        body = "Non-failed type $smsType",
                        subId = 1,
                        timestampEpochMs = 1_760_000_000_000L,
                    ) as OutboundSmsResult.Sent
                val metaId = VaultSmsUriContract.parseMessageMetaId(seeded.messageUris.single())!!
                if (smsType != Telephony.Sms.MESSAGE_TYPE_OUTBOX) {
                    assertTrue(vaultDao.updateVaultOutboundSmsSendState(messageMetaId = metaId, smsType = smsType))
                }
                val callsBeforeRetry = gateway.sendCalls
                val retryResult = handler.retryVaultSmsSuspend(messageMetaId = metaId, subIdOverride = 999)
                assertTrue("Expected Failed for smsType=$smsType, got $retryResult", retryResult is OutboundSmsResult.Failed)
                assertEquals("Retry must not dispatch for smsType=$smsType", callsBeforeRetry, gateway.sendCalls)
                val claimedDirectly =
                    vaultDao.resetVaultOutboundSmsForRetry(
                        messageMetaId = metaId,
                        smsType = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                        subId = 1,
                        simSlot = 0,
                        timestampMillis = 1_760_000_099_000L,
                        deliveryStatus = Telephony.Sms.STATUS_NONE,
                    )
                assertFalse("DAO claim must reject non-failed smsType=$smsType", claimedDirectly)
                assertEquals(smsType, vaultDao.getArchivedSms(metaId)!!.smsType)
            }

            assertEquals(nonFailedTypes.size, gateway.sendCalls)
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
            assertTrue(handler.inFlightVaultRetryIds.value.isEmpty())
        }

    @Test
    fun retryVaultSmsSuspend_concurrentRetriesClaimAtomically_dispatchOnceAndTrackInFlightState() =
        runBlocking {
            val enteredDispatch = CountDownLatch(1)
            val releaseDispatch = CountDownLatch(1)
            var blockNextSend = false
            val gateway =
                RecordingVaultSmsGateway(
                    throwOnSend = true,
                    onBeforeSend = {
                        if (blockNextSend) {
                            enteredDispatch.countDown()
                            assertTrue(releaseDispatch.await(5, TimeUnit.SECONDS))
                        }
                    },
                )
            val handler = createHandler(gateway = gateway, dispatcher = RecordingVaultNotificationDispatcher())

            val initial =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Concurrent retry test",
                    subId = 1,
                    timestampEpochMs = 1_760_000_030_000L,
                ) as OutboundSmsResult.Failed
            val failedUri = initial.failedUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(failedUri)!!

            gateway.throwOnSend = false
            blockNextSend = true
            val firstAttempt = async(Dispatchers.IO) { handler.retryVaultSmsSuspend(messageMetaId = metaId) }
            assertTrue("First retry should enter transport dispatch", enteredDispatch.await(5, TimeUnit.SECONDS))
            assertTrue("In-flight set should contain active retry ID", metaId in handler.inFlightVaultRetryIds.value)

            val secondResult = handler.retryFailedSmsSuspend(smsUri = failedUri)
            assertTrue("Second concurrent retry must fail without dispatching, got $secondResult", secondResult is OutboundSmsResult.Failed)
            assertTrue("In-flight set must retain active retry ID until winner completes", metaId in handler.inFlightVaultRetryIds.value)

            releaseDispatch.countDown()
            val firstResult = firstAttempt.await()
            assertTrue("First retry should succeed, got $firstResult", firstResult is OutboundSmsResult.Sent)
            assertEquals(2, gateway.sendCalls)
            assertTrue("In-flight set must clear after retry completes", handler.inFlightVaultRetryIds.value.isEmpty())
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
        }

    @Test
    fun sendVaultSmsSuspend_blocksWhenDefaultSmsRoleMissing() =
        runTest {
            val gateway = RecordingVaultSmsGateway()
            val handler =
                createHandler(
                    gateway = gateway,
                    dispatcher = RecordingVaultNotificationDispatcher(),
                    holdsSmsRole = false,
                )

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Blocked when not default SMS",
                    subId = 1,
                )

            assertTrue(result is OutboundSmsResult.Failed)
            assertEquals(0, gateway.sendCalls)
            assertTrue(vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())
        }

    @Test
    fun sendVaultSmsSuspend_rejectsMultiParticipantAndGroupMmsRecipientsBeforePersisting() =
        runTest {
            val existingRule =
                VaultedThreadEntity(
                    threadId = 77L,
                    normalizedAddressKey = "+15550001111",
                    lockedAtMillis = 1_750_000_000_000L,
                )
            vaultDao.upsertVaultedThread(existingRule)

            val gateway = RecordingVaultSmsGateway()
            val handler = createHandler(gateway = gateway, dispatcher = RecordingVaultNotificationDispatcher())
            val invalidRecipients =
                listOf(
                    "+15551112222, +15553334444",
                    "+15551112222; +15553334444",
                    "Group MMS",
                    "group mms",
                )

            for (invalidRecipient in invalidRecipients) {
                val result =
                    handler.sendVaultSmsSuspend(
                        threadId = 77L,
                        recipient = invalidRecipient,
                        displayTitle = "Group Chat",
                        body = "Should be rejected",
                        subId = 1,
                        timestampEpochMs = 1_760_000_050_000L,
                    )
                assertTrue("Expected Failed for '$invalidRecipient', got $result", result is OutboundSmsResult.Failed)
                assertTrue((result as OutboundSmsResult.Failed).failedUris.isEmpty())
            }

            assertEquals(0, gateway.sendCalls)
            assertTrue(vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())
            assertEquals(existingRule, vaultDao.getVaultedThread(77L))
        }

    @Test
    fun sendVaultSmsSuspend_preservesExistingVaultedThreadRuleWithNonBlankAddressKey() =
        runTest {
            val originalRule =
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550009999",
                    lockedAtMillis = 1_750_000_000_000L,
                )
            vaultDao.upsertVaultedThread(originalRule)

            val gateway = RecordingVaultSmsGateway()
            val handler = createHandler(gateway = gateway, dispatcher = RecordingVaultNotificationDispatcher())

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Preserve existing rule",
                    subId = 1,
                    timestampEpochMs = 1_760_000_060_000L,
                )

            assertTrue("Expected Sent result, got $result", result is OutboundSmsResult.Sent)
            val storedRule = vaultDao.getVaultedThread(42L)
            assertEquals(originalRule, storedRule)

            // When an existing rule has a blank normalized_address_key, it should be populated.
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 43L,
                    normalizedAddressKey = "",
                    lockedAtMillis = 1_750_000_000_000L,
                ),
            )
            val blankRuleResult =
                handler.sendVaultSmsSuspend(
                    threadId = 43L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Backfill blank rule",
                    subId = 1,
                    timestampEpochMs = 1_760_000_070_000L,
                )
            assertTrue("Expected Sent result, got $blankRuleResult", blankRuleResult is OutboundSmsResult.Sent)
            assertEquals("+15551234567", vaultDao.getVaultedThread(43L)?.normalizedAddressKey)
        }

    @Test
    fun unvaultingVaultOriginatedOutboundSms_rematerializesCleanlyIntoTelephonySms() =
        runTest {
            val gateway = RecordingVaultSmsGateway()
            val handler = createHandler(gateway = gateway, dispatcher = RecordingVaultNotificationDispatcher())

            val sentResult =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Vault-originated outbound message",
                    subId = 1,
                    timestampEpochMs = 1_760_000_040_000L,
                ) as OutboundSmsResult.Sent
            val vaultUri = sentResult.messageUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(vaultUri)!!
            handler.onSendStatusResultSuspend(
                smsUri = vaultUri,
                recipient = "",
                partIndex = 0,
                totalParts = 1,
                resultCode = Activity.RESULT_OK,
                timestampEpochMs = 1_760_000_041_000L,
            )

            val tempRoot = File(context.cacheDir, "vault_outbound_test_${System.nanoTime()}").apply { mkdirs() }
            val providerMmsDir = File(tempRoot, "provider_mms").apply { mkdirs() }
            val attachmentsDir = File(tempRoot, "attachments").apply { mkdirs() }
            try {
                val fakeProviderGateway = AospSimulatingTelephonyProvider(providerMmsDir)
                val crypto = TinkStreamingAttachmentCrypto(attachmentsDir, EphemeralAesGcmKeyWrapper())
                val stateMachine =
                    VaultTrashStateMachine(
                        dao = vaultDao,
                        providerGateway = fakeProviderGateway,
                        attachmentCrypto = crypto,
                    )
                val restored = stateMachine.unvaultToInbox(listOf(metaId))
                assertEquals(1, restored.size)
                val allProviderSms = fakeProviderGateway.listAllSmsEnvelopes()
                assertEquals(1, allProviderSms.size)
                val reinserted = allProviderSms.single()
                assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, reinserted.smsType)
                assertEquals("Vault-originated outbound message", reinserted.body)
                assertEquals("+15551234567", reinserted.address)

                val updatedMeta = vaultDao.getMessageMetaById(metaId)!!
                assertEquals(MessageStorageState.PROVIDER_BACKED, updatedMeta.storageState)
                assertNotNull(updatedMeta.providerMessageId)
                assertEquals(true, updatedMeta.isOutbound)
            } finally {
                tempRoot.deleteRecursively()
            }
        }

    private fun createHandler(
        gateway: SmsTransportGateway,
        dispatcher: SmsNotificationDispatcher,
        holdsSmsRole: Boolean = true,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = dispatcher,
            providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter()),
            smsRoleController = FakeSmsRoleController(holdsSmsRole),
            activeSimProvider = FakeDualSimProvider(),
            vaultTrashDaoProvider = { vaultDao },
        )

    private fun createAllowAllAccessGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            smsRoleController = FakeSmsRoleController(true),
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit
                },
        )

    private class FakeSmsRoleController(
        private val held: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = held

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeDualSimProvider : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Carrier A", displayName = "SIM 1", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Carrier B", displayName = "SIM 2", isDefaultSms = false),
            )

        override fun getDefaultSmsSubscriptionId(): Int = 1
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class RecordingVaultSmsGateway(
        var throwOnSend: Boolean = false,
        private val onBeforeSend: (() -> Unit)? = null,
    ) : SmsTransportGateway {
        var sendCalls = 0
        var lastSentIntent: PendingIntent? = null
        var lastDeliveryIntent: PendingIntent? = null

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            onBeforeSend?.invoke()
            sendCalls++
            lastSentIntent = sentIntent
            if (throwOnSend) {
                throw IllegalStateException("Simulated radio failure")
            }
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            onBeforeSend?.invoke()
            sendCalls++
            lastSentIntent = sentIntentFactory(0, 1)
            lastDeliveryIntent = deliveryIntentFactory?.invoke(0, 1)
            if (throwOnSend) {
                throw IllegalStateException("Simulated radio failure")
            }
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class RecordingVaultNotificationDispatcher : SmsNotificationDispatcher {
        var discreetVaultCalls = 0
        var publicFailedCalls = 0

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
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) {
            publicFailedCalls++
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            publicFailedCalls++
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
        ) {
            publicFailedCalls++
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            publicFailedCalls++
        }

        override suspend fun notifyDiscreetVaultMessageSuspend(
            threadId: Long?,
            sender: String?,
            messageUri: Uri?,
            messageBody: String?,
            routingOptions: IncomingNotificationRoutingOptions,
        ): Boolean {
            discreetVaultCalls++
            return true
        }
    }

    class RecordingZeroWriteSmsProvider : ContentProvider() {
        val insertCount = AtomicInteger(0)
        val updateCount = AtomicInteger(0)
        val deleteCount = AtomicInteger(0)

        fun resetCounts() {
            insertCount.set(0)
            updateCount.set(0)
            deleteCount.set(0)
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
        ): Uri? {
            insertCount.incrementAndGet()
            return Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, "999")
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleteCount.incrementAndGet()
            return 1
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            updateCount.incrementAndGet()
            return 1
        }
    }
}
