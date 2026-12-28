package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultMmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.NoOpMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VaultOutboundMmsCustodyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var cryptoRootDir: File
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var transferJournal: SharedPreferencesMmsTransferJournal
    private lateinit var mmsGateway: RecordingVaultMmsGateway
    private lateinit var mmsProvider: RecordingZeroWriteMmsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)
        mmsProvider = Robolectric.setupContentProvider(RecordingZeroWriteMmsContentProvider::class.java, "mms")
        mmsProvider.resetCounts()

        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        vaultDao = database.vaultTrashDao()
        cryptoRootDir = tempFolder.newFolder("vault_mms_crypto")
        attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRootDir, EphemeralAesGcmKeyWrapper())
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { System.currentTimeMillis() },
            )
        transferJournal = SharedPreferencesMmsTransferJournal(context)
        transferJournal.clearAll()
        stagingStore.clearAllStagedAndExportedFiles()
        mmsGateway = RecordingVaultMmsGateway()
    }

    @After
    fun tearDown() {
        MmsTransferResultReceiver.testCoordinatorOverride = null
        MmsTransferResultReceiver.testDispatcherOverride = null
        transferJournal.clearAll()
        stagingStore.clearAllStagedAndExportedFiles()
        database.close()
    }

    @Suppress("LongMethod")
    @Test
    fun sendVaultMmsSuspend_persistsAtomicallyAndEncryptsPartsBeforeDispatch_withZeroProviderWritesAndZeroFts() =
        runTest {
            var persistedBeforeDispatch = false
            var encryptedFileExistedBeforeDispatch = false
            mmsGateway.onBeforeSend = {
                val rows = runBlocking { vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED) }
                val meta = rows.singleOrNull()
                val parts = meta?.let { runBlocking { vaultDao.getArchivedMmsParts(it.messageMetaId) } }.orEmpty()
                val binaryPart = parts.firstOrNull { it.encryptedFileRelativePath != null }
                persistedBeforeDispatch =
                    meta != null &&
                    meta.protocol == MessageProtocol.MMS &&
                    meta.providerMessageId == null &&
                    meta.isOutbound == true &&
                    parts.isNotEmpty()
                encryptedFileExistedBeforeDispatch =
                    binaryPart?.encryptedFileRelativePath?.let { rel ->
                        File(cryptoRootDir, rel).exists()
                    } == true
            }

            val coordinator = createCoordinator()
            val handler = createHandler(coordinator = coordinator)
            val pdfBytes = "%PDF-1.4\nVault confidential contract\n%%EOF".toByteArray()

            val result =
                handler.sendVaultMmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    textBody = "Signed contract confidential",
                    attachments =
                        listOf(
                            MmsAttachmentInput(
                                contentType = "application/pdf",
                                bytes = pdfBytes,
                                filename = "contract.pdf",
                            ),
                        ),
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                )

            assertTrue("Expected Sent result, got $result", result is OutboundSmsResult.Sent)
            assertTrue("Vault MMS must be persisted in SQLCipher BEFORE radio dispatch", persistedBeforeDispatch)
            assertTrue("Binary attachment must be Tink-encrypted BEFORE radio dispatch", encryptedFileExistedBeforeDispatch)

            val sentUri = (result as OutboundSmsResult.Sent).messageUris.single()
            val metaId = VaultMmsUriContract.parseMessageMetaId(sentUri)
            assertNotNull("Expected privatevault://mms/<id> URI, got $sentUri", metaId)

            // Verify zero writes to Android Telephony.Mms
            assertEquals(0, mmsProvider.insertCount.get())
            assertEquals(0, mmsProvider.updateCount.get())
            assertEquals(0, mmsProvider.deleteCount.get())

            // Verify SQLCipher tables
            val meta = vaultDao.getMessageMetaById(metaId!!)
            assertNotNull(meta)
            assertEquals(MessageStorageState.VAULT_OWNED, meta!!.storageState)
            assertEquals(MessageProtocol.MMS, meta.protocol)
            assertNull(meta.providerMessageId)
            assertEquals(true, meta.isOutbound)
            assertEquals(1, meta.attachmentCount)

            val pdu = vaultDao.getArchivedMmsPdu(metaId)
            assertNotNull(pdu)
            assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, pdu!!.msgBox)

            val addrs = vaultDao.getArchivedMmsAddrs(metaId)
            assertTrue(addrs.any { it.address == "+15551234567" })

            val parts = vaultDao.getArchivedMmsParts(metaId)
            val binaryPart = parts.firstOrNull { it.contentType == "application/pdf" }
            assertNotNull(binaryPart)
            assertNotNull(binaryPart!!.encryptedFileRelativePath)
            val decryptedBytes =
                attachmentCrypto
                    .openDecryptingInputStream(
                        EncryptedAttachmentMetadata(
                            relativeFilePath = binaryPart.encryptedFileRelativePath!!,
                            plaintextSha256 = binaryPart.plaintextSha256!!,
                            ciphertextSha256 = binaryPart.ciphertextSha256!!,
                            plaintextByteSize = binaryPart.plaintextByteSize ?: 0L,
                            associatedData = binaryPart.associatedData!!,
                        ),
                    ).use { it.readBytes() }
            assertArrayEquals(pdfBytes, decryptedBytes)

            // Verify zero FTS entries
            val ftsMatches = vaultDao.searchProviderBackedMessages("confidential*")
            assertTrue("Vault outbound MMS must NEVER be indexed in message_search_fts", ftsMatches.isEmpty())

            // Verify staged cleartext PDU exists during in-flight dispatch
            assertEquals(1, mmsGateway.sentCalls.size)
            val activeTransfer = transferJournal.listAll().single()
            assertTrue(stagingStore.exists(activeTransfer.slotId))
        }

    @Test
    fun sendVaultMmsSuspend_compressesOversizedRasterImageToCarrierCap_andRejectsOverCapNonImageWithoutDbOrTinkWrites() =
        runTest {
            val carrierConfig =
                MmsCarrierConfig(subscriptionId = 1, maxMessageSizeBytes = 64 * 1024, maxImageWidth = 320, maxImageHeight = 320)
            val coordinator = createCoordinator(carrierConfig = carrierConfig)
            val handler = createHandler(coordinator = coordinator, carrierConfig = carrierConfig)

            // 1. Oversized non-image PDF (> 64 KiB) must be rejected cleanly with zero DB/Tink writes
            val oversizedPdf = ByteArray(100 * 1024) { 0x41 }
            val rejected =
                handler.sendVaultMmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "",
                    attachments =
                        listOf(
                            MmsAttachmentInput(
                                contentType = "application/pdf",
                                bytes = oversizedPdf,
                                filename = "huge.pdf",
                            ),
                        ),
                    subId = 1,
                )
            assertTrue("Expected Failed result for over-cap PDF, got $rejected", rejected is OutboundSmsResult.Failed)
            assertTrue(vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED).isEmpty())
            assertEquals(0, mmsGateway.sentCalls.size)
            assertTrue(transferJournal.listAll().isEmpty())

            // 2. Large raster bitmap should be compressed by MmsAttachmentPreparer to fit under 64 KiB cap
            val largeBitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
            val pngOut = ByteArrayOutputStream()
            largeBitmap.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
            largeBitmap.recycle()

            val sent =
                handler.sendVaultMmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "Photo",
                    attachments =
                        listOf(
                            MmsAttachmentInput(
                                contentType = "image/png",
                                bytes = pngOut.toByteArray(),
                                filename = "photo.png",
                            ),
                        ),
                    subId = 1,
                )
            assertTrue("Expected Sent result after raster compression, got $sent", sent is OutboundSmsResult.Sent)
            val metaId = VaultMmsUriContract.parseMessageMetaId((sent as OutboundSmsResult.Sent).messageUris.single())!!
            val pdu = vaultDao.getArchivedMmsPdu(metaId)!!
            assertTrue(
                "Prepared MMS size ${pdu.messageSize} should fit carrier cap",
                (pdu.messageSize ?: 0L) <= carrierConfig.maxMessageSizeBytes.toLong(),
            )
        }

    @Test
    fun vaultOutboundMms_pendingIntentResultReceiverSuccessAndFailure_updateSqlCipherAndUnlinkStagedPdu() =
        runTest {
            val coordinator = createCoordinator()
            MmsTransferResultReceiver.testCoordinatorOverride = coordinator
            val handler = createHandler(coordinator = coordinator)
            val audioBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04)

            // 1. Success path via MmsTransferResultReceiver -> MESSAGE_BOX_SENT + staged PDU deleted
            val sentRes =
                handler.sendVaultMmsSuspend(
                    threadId = 55L,
                    recipient = "+15559998888",
                    displayTitle = "Sam",
                    textBody = "",
                    attachments = listOf(MmsAttachmentInput("audio/mpeg", audioBytes, "note.mp3")),
                    subId = 1,
                ) as OutboundSmsResult.Sent
            val sentMetaId = VaultMmsUriContract.parseMessageMetaId(sentRes.messageUris.single())!!
            val sentCall = mmsGateway.sentCalls.last()
            val sentTransfer = transferJournal.listAll().single()
            assertTrue(stagingStore.exists(sentTransfer.slotId))

            val sendConfBytes =
                MmsPduCodec.encode(
                    SendConfPdu(
                        transactionId = "tx-vault-ok",
                        responseStatus = MmsResponseStatus.OK,
                        messageId = "srv-vault-1",
                    ),
                )
            sentCall.sentIntent!!.send(context, Activity.RESULT_OK, Intent().putExtra(SmsManager.EXTRA_MMS_DATA, sendConfBytes))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            MmsTransferResultReceiver.lastDispatchedJob?.join()

            val updatedPdu = vaultDao.getArchivedMmsPdu(sentMetaId)!!
            assertEquals(Telephony.Mms.MESSAGE_BOX_SENT, updatedPdu.msgBox)
            assertEquals(MmsResponseStatus.OK.wireOctet, updatedPdu.responseStatus)
            assertEquals("srv-vault-1", updatedPdu.messageIdHeader)
            assertFalse("Staged PDU must be unlinked immediately on callback", stagingStore.exists(sentTransfer.slotId))
            assertTrue("Journal entry must be removed on callback", transferJournal.listAll().isEmpty())
            assertEquals(0, mmsProvider.insertCount.get())
            assertEquals(0, mmsProvider.updateCount.get())

            // 2. Failure path -> MESSAGE_BOX_FAILED + staged PDU deleted
            val failRes =
                handler.sendVaultMmsSuspend(
                    threadId = 55L,
                    recipient = "+15559998888",
                    displayTitle = "Sam",
                    textBody = "Retry me",
                    attachments = listOf(MmsAttachmentInput("audio/mpeg", audioBytes, "note2.mp3")),
                    subId = 1,
                ) as OutboundSmsResult.Sent
            val failMetaId = VaultMmsUriContract.parseMessageMetaId(failRes.messageUris.single())!!
            val failCall = mmsGateway.sentCalls.last()
            val failTransfer = transferJournal.listAll().single()
            failCall.sentIntent!!.send(context, SmsManager.MMS_ERROR_IO_ERROR, Intent())
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            MmsTransferResultReceiver.lastDispatchedJob?.join()

            val failedPdu = vaultDao.getArchivedMmsPdu(failMetaId)!!
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, failedPdu.msgBox)
            assertFalse("Staged PDU must be unlinked immediately on failure", stagingStore.exists(failTransfer.slotId))
            assertTrue(transferJournal.listAll().isEmpty())
            assertEquals(0, mmsProvider.insertCount.get())
            assertEquals(0, mmsProvider.updateCount.get())
        }

    @Test
    fun sendVaultMmsSuspend_dispatchException_marksFailedAndUnlinksStagedPduImmediately() =
        runTest {
            mmsGateway.throwOnSend = SecurityException("Simulated radio failure")
            val coordinator = createCoordinator()
            val handler = createHandler(coordinator = coordinator)

            val result =
                handler.sendVaultMmsSuspend(
                    threadId = 60L,
                    recipient = "+15550001111",
                    displayTitle = "Taylor",
                    textBody = "Will fail on radio",
                    attachments = listOf(MmsAttachmentInput("application/pdf", byteArrayOf(1, 2, 3), "doc.pdf")),
                    subId = 1,
                )

            assertTrue("Expected Failed result on radio exception, got $result", result is OutboundSmsResult.Failed)
            assertTrue("Journal entry must be removed on dispatch exception", transferJournal.listAll().isEmpty())
            val stagingDir = File(context.cacheDir, "mms_pdu_staging")
            val remainingStagedFiles = stagingDir.listFiles().orEmpty()
            assertTrue("Staged PDU must be deleted immediately on dispatch exception", remainingStagedFiles.isEmpty())

            val rows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, rows.size)
            val failedPdu = vaultDao.getArchivedMmsPdu(rows.single().messageMetaId)!!
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, failedPdu.msgBox)
            assertEquals(0, mmsProvider.insertCount.get())
            assertEquals(0, mmsProvider.updateCount.get())
        }

    @Test
    fun retryVaultMessageSuspend_reReadsEncryptedPartsFromSqlCipherWithoutRePickingOrWritingToTelephonyMms() =
        runTest {
            val coordinator = createCoordinator()
            val handler = createHandler(coordinator = coordinator)
            val vcardBytes = "BEGIN:VCARD\nVERSION:3.0\nFN:Vault Contact\nEND:VCARD".toByteArray()

            // Initial send fails via radio exception
            mmsGateway.throwOnSend = IllegalStateException("Transient carrier outage")
            val firstAttempt =
                handler.sendVaultMmsSuspend(
                    threadId = 77L,
                    recipient = "+15554443333",
                    displayTitle = "Jordan",
                    textBody = "Contact card attached",
                    attachments = listOf(MmsAttachmentInput("text/vcard", vcardBytes, "contact.vcf")),
                    subId = 3,
                )
            assertTrue(firstAttempt is OutboundSmsResult.Failed)
            val metaId = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED).single().messageMetaId
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)

            // Retry succeeds via retryVaultMessageSuspend (which routes MMS rows to retryVaultMmsSuspend)
            mmsGateway.throwOnSend = null
            var decodedRetryPdu: SendReqPdu? = null
            mmsGateway.onBeforeSend = {
                val transfer = transferJournal.listAll().single()
                val pduBytes = stagingStore.readStagedPduBytes(transfer.slotId)
                decodedRetryPdu = (MmsPduCodec.decode(pduBytes) as? MmsDecodeResult.Success)?.pdu as? SendReqPdu
            }

            val retryResult = handler.retryVaultMessageSuspend(messageMetaId = metaId)
            assertTrue("Expected Sent on retry, got $retryResult", retryResult is OutboundSmsResult.Sent)
            assertNotNull("Retry must re-encode decrypted SendReqPdu", decodedRetryPdu)
            val vcardPart = decodedRetryPdu!!.parts.firstOrNull { it.contentType == "text/vcard" }
            assertNotNull("Decrypted vCard part must be present in retried SendReqPdu", vcardPart)
            assertArrayEquals(vcardBytes, vcardPart!!.payload)

            // Row transitioned back to OUTBOX during in-flight retry, zero writes to Telephony.Mms
            assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)
            assertEquals(0, mmsProvider.insertCount.get())
            assertEquals(0, mmsProvider.updateCount.get())
            assertEquals(0, mmsProvider.deleteCount.get())
        }

    @Test
    fun retryVaultMessageSuspend_dispatchException_marksFailedUnlinksStagedPduAndNotifiesDiscreetly() =
        runTest {
            val coordinator = createCoordinator()
            val notificationDispatcher = RecordingVaultNotificationDispatcher()
            val handler =
                createHandler(
                    coordinator = coordinator,
                    notificationDispatcher = notificationDispatcher,
                )

            // Initial send fails via radio exception so the vault MMS row starts in MESSAGE_BOX_FAILED
            mmsGateway.throwOnSend = IllegalStateException("Transient carrier outage")
            val firstAttempt =
                handler.sendVaultMmsSuspend(
                    threadId = 88L,
                    recipient = "+15556667777",
                    displayTitle = "Casey",
                    textBody = "Retry rejection test",
                    attachments = listOf(MmsAttachmentInput("application/pdf", byteArrayOf(4, 5, 6), "retry.pdf")),
                    subId = 2,
                )
            assertTrue("Expected initial Failed result, got $firstAttempt", firstAttempt is OutboundSmsResult.Failed)
            val metaId = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED).single().messageMetaId
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)
            notificationDispatcher.discreetVaultNotificationThreadIds.clear()

            // Retry triggers a dispatch exception -> Rejected -> MESSAGE_BOX_FAILED + cleanup + discreet notification
            mmsGateway.throwOnSend = SecurityException("Simulated retry radio failure")
            val retryResult = handler.retryVaultMessageSuspend(messageMetaId = metaId)

            assertTrue("Expected Failed result on retry radio exception, got $retryResult", retryResult is OutboundSmsResult.Failed)
            assertEquals(
                listOf(VaultMmsUriContract.buildUri(metaId)),
                (retryResult as OutboundSmsResult.Failed).failedUris,
            )
            assertTrue("Journal entry must be removed on retry dispatch exception", transferJournal.listAll().isEmpty())
            val stagingDir = File(context.cacheDir, "mms_pdu_staging")
            val remainingStagedFiles = stagingDir.listFiles().orEmpty()
            assertTrue("Staged PDU must be deleted immediately on retry dispatch exception", remainingStagedFiles.isEmpty())
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)
            assertEquals(listOf(88L), notificationDispatcher.discreetVaultNotificationThreadIds)
            assertEquals(0, mmsProvider.insertCount.get())
            assertEquals(0, mmsProvider.updateCount.get())
            assertEquals(0, mmsProvider.deleteCount.get())
        }

    private fun createCoordinator(carrierConfig: MmsCarrierConfig = MmsCarrierConfig(subscriptionId = 1)): DefaultMmsTransportCoordinator {
        val accessGuard =
            TelephonyAccessGuard(
                onboardingStateStore = StaticVaultTestOnboardingStore(),
                smsRoleController = StaticVaultTestRoleController(context.packageName),
            )
        return DefaultMmsTransportCoordinator(
            context = context,
            accessGuard = accessGuard,
            carrierConfigResolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig = carrierConfig
                },
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) = Unit
                },
            persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard),
            smsManagerGateway = mmsGateway,
            logger = TestNoOpAppLogger,
            transferJournal = transferJournal,
            lifecycleHooks = NoOpMmsTransferLifecycleHooks,
            vaultTrashDaoProvider = { vaultDao },
        )
    }

    private fun createHandler(
        coordinator: DefaultMmsTransportCoordinator,
        carrierConfig: MmsCarrierConfig = MmsCarrierConfig(subscriptionId = 1),
        notificationDispatcher: SmsNotificationDispatcher = NoOpVaultNotificationDispatcher(),
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = NoOpSmsTransportGateway(),
            notificationDispatcher = notificationDispatcher,
            providerStore =
                TelephonySmsProviderStore(
                    context,
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
                ),
            vaultTrashDaoProvider = { vaultDao },
            mmsTransportCoordinatorProvider = { coordinator },
            attachmentCryptoProvider = { attachmentCrypto },
            mmsCarrierConfigResolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig = carrierConfig
                },
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
        )
}

private data class RecordedVaultMmsSendCall(
    val subId: Int,
    val contentUri: Uri,
    val sentIntent: PendingIntent?,
)

private class RecordingVaultMmsGateway : MmsSmsManagerGateway {
    val sentCalls = mutableListOf<RecordedVaultMmsSendCall>()
    var onBeforeSend: ((RecordedVaultMmsSendCall) -> Unit)? = null
    var throwOnSend: Throwable? = null

    override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

    override fun sendMultimediaMessage(
        subscriptionId: Int,
        contentUri: Uri,
        locationUrl: String?,
        configOverrides: Bundle?,
        sentIntent: PendingIntent?,
    ) {
        val call = RecordedVaultMmsSendCall(subscriptionId, contentUri, sentIntent)
        onBeforeSend?.invoke(call)
        throwOnSend?.let { throw it }
        sentCalls.add(call)
    }

    override fun downloadMultimediaMessage(
        subscriptionId: Int,
        locationUrl: String,
        contentUri: Uri,
        configOverrides: Bundle?,
        downloadedIntent: PendingIntent?,
    ) = Unit
}

class RecordingZeroWriteMmsContentProvider : ContentProvider() {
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
        return null
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        deleteCount.incrementAndGet()
        return 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        updateCount.incrementAndGet()
        return 0
    }
}

private class StaticVaultTestOnboardingStore : OnboardingStateStore {
    override val completionState: StateFlow<OnboardingCompletionState> =
        MutableStateFlow(OnboardingCompletionState.Completed)

    override suspend fun markOnboardingCompleted() = Unit
}

private class StaticVaultTestRoleController(
    override val packageName: String,
) : SmsRoleController {
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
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

private open class NoOpVaultNotificationDispatcher : SmsNotificationDispatcher {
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
    ) = Unit

    override fun cancelThreadNotification(notificationId: Int) = Unit
}

private class RecordingVaultNotificationDispatcher : NoOpVaultNotificationDispatcher() {
    val discreetVaultNotificationThreadIds = mutableListOf<Long?>()

    override suspend fun notifyDiscreetVaultMessageSuspend(
        threadId: Long?,
        sender: String?,
        messageUri: Uri?,
        messageBody: String?,
        routingOptions: IncomingNotificationRoutingOptions,
    ): Boolean {
        discreetVaultNotificationThreadIds.add(threadId)
        return true
    }
}

private object TestNoOpAppLogger : AppLogger {
    override fun info(
        tag: String,
        event: String,
    ) = Unit

    override fun warn(
        tag: String,
        event: String,
    ) = Unit

    override fun error(
        tag: String,
        event: String,
        throwableClass: String?,
    ) = Unit
}
