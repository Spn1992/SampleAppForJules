package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultMmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1100VaultMmsFailureLocalizationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var trackerStore: SharedPreferencesOutboundSmsTrackerStore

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
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        vaultDao = database.vaultTrashDao()
        attachmentCrypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("wave_n1100_crypto"),
                EphemeralAesGcmKeyWrapper(),
            )
        trackerStore = SharedPreferencesOutboundSmsTrackerStore(context)
        trackerStore.clearAll()
    }

    @After
    fun tearDown() {
        trackerStore.clearAll()
        database.close()
    }

    @Test
    fun sendVaultMmsSuspend_populatesMmsFailureStateForSizeCapAndMmscRejection() =
        runTest {
            val tinyCapHandler = createHandler(maxMessageSizeBytes = 128)
            val oversizedResult =
                tinyCapHandler.sendVaultMmsSuspend(
                    threadId = 10L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "Oversized payload body",
                    attachments = listOf(MmsAttachmentInput("application/pdf", ByteArray(2048) { 0x41 }, "large.pdf")),
                    subId = 1,
                ) as OutboundSmsResult.Failed
            assertTrue(oversizedResult.failedUris.isEmpty())
            val oversizedMmsError = requireNotNull(oversizedResult.mmsFailureState)
            assertEquals(MmsErrorCode.PAYLOAD_TOO_LARGE, oversizedMmsError.code)
            assertFalse(oversizedMmsError.canRetry)
            assertNotEquals(0, oversizedMmsError.messageResId)

            val permanentError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_MMS_DISABLED_BY_CARRIER)
            val rejectingHandler = createHandler(rejectedError = permanentError)
            val rejectedResult =
                rejectingHandler.sendVaultMmsSuspend(
                    threadId = 10L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "Carrier disabled MMS",
                    attachments = listOf(MmsAttachmentInput("application/pdf", "%PDF-1.4\n%%EOF".toByteArray(), "doc.pdf")),
                    subId = 1,
                ) as OutboundSmsResult.Failed
            assertEquals(1, rejectedResult.failedUris.size)
            assertEquals(permanentError, rejectedResult.mmsFailureState)
            assertFalse(rejectedResult.mmsFailureState!!.canRetry)
        }

    @Test
    fun sendVaultMmsSuspend_populatesLocalizedGuardDetailsForAllCustodyGuards() =
        runTest {
            val pdf = listOf(MmsAttachmentInput("application/pdf", "%PDF-1.4\n%%EOF".toByteArray(), "doc.pdf"))
            val cases =
                listOf(
                    createHandler(isDefaultSmsRoleHeld = false) to Pair("+15551234567", pdf),
                    createHandler() to Pair("+15551234567", emptyList()),
                    createHandler() to Pair("+15551234567, +15557654321", pdf),
                    createHandler(includeVaultDao = false) to Pair("+15551234567", pdf),
                    createHandler(includeCoordinator = false) to Pair("+15551234567", pdf),
                    createHandler(includeCrypto = false) to Pair("+15551234567", pdf),
                    createHandler(includeCarrierResolver = false) to Pair("+15551234567", pdf),
                )
            for ((handler, input) in cases) {
                val failed =
                    handler.sendVaultMmsSuspend(
                        threadId = 10L,
                        recipient = input.first,
                        displayTitle = "Alex",
                        textBody = null,
                        attachments = input.second,
                        subId = 1,
                    ) as OutboundSmsResult.Failed
                assertNotNull("Expected failureDetails for ${failed.reason}", failed.failureDetails)
                assertNotEquals("Expected non-zero messageResId for ${failed.reason}", 0, failed.failureDetails!!.messageResId)
                assertTrue(failed.failureDetails!!.resolveMessage(context).isNotBlank())
            }
        }

    @Test
    fun retryVaultMmsSuspend_populatesMmsFailureStateForSizeCapAndMmscRejection() =
        runTest {
            val initialError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED)
            val initialHandler = createHandler(rejectedError = initialError)
            val firstAttempt =
                initialHandler.sendVaultMmsSuspend(
                    threadId = 11L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "Retryable vaulted MMS",
                    attachments = listOf(MmsAttachmentInput("application/pdf", ByteArray(512) { 0x42 }, "retry.pdf")),
                    subId = 1,
                ) as OutboundSmsResult.Failed
            val metaId = VaultMmsUriContract.parseMessageMetaId(firstAttempt.failedUris.single())!!

            val tinyCapRetry = createHandler(maxMessageSizeBytes = 128).retryVaultMmsSuspend(metaId) as OutboundSmsResult.Failed
            val tinyCapMmsError = requireNotNull(tinyCapRetry.mmsFailureState)
            assertEquals(MmsErrorCode.PAYLOAD_TOO_LARGE, tinyCapMmsError.code)
            assertFalse(tinyCapMmsError.canRetry)

            val http503 = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, httpStatusCode = 503)
            val rejectedRetry = createHandler(rejectedError = http503).retryVaultMmsSuspend(metaId) as OutboundSmsResult.Failed
            assertEquals(http503, rejectedRetry.mmsFailureState)
            assertTrue(rejectedRetry.mmsFailureState!!.canRetry)
        }

    @Test
    fun retryVaultMmsSuspend_populatesLocalizedGuardDetailsForGuardsAndDecryptFailure() =
        runTest {
            val initialError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED)
            val initial =
                createHandler(rejectedError = initialError).sendVaultMmsSuspend(
                    threadId = 12L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "Vaulted doc",
                    attachments = listOf(MmsAttachmentInput("application/pdf", "%PDF-1.4\n%%EOF".toByteArray(), "doc.pdf")),
                    subId = 1,
                ) as OutboundSmsResult.Failed
            val metaId = VaultMmsUriContract.parseMessageMetaId(initial.failedUris.single())!!

            val wrongKeyCrypto =
                TinkStreamingAttachmentCrypto(
                    tempFolder.newFolder("wave_n1100_wrong_key"),
                    EphemeralAesGcmKeyWrapper(),
                )
            val guardHandlers =
                listOf(
                    createHandler(isDefaultSmsRoleHeld = false) to metaId,
                    createHandler(includeVaultDao = false) to metaId,
                    createHandler(includeCoordinator = false) to metaId,
                    createHandler(includeCrypto = false) to metaId,
                    createHandler(includeCarrierResolver = false) to metaId,
                    createHandler() to 999_999L,
                    createHandler(cryptoOverride = wrongKeyCrypto) to metaId,
                )
            for ((handler, targetId) in guardHandlers) {
                val failed = handler.retryVaultMmsSuspend(targetId) as OutboundSmsResult.Failed
                assertNotNull("Expected failureDetails for ${failed.reason}", failed.failureDetails)
                assertNotEquals("Expected non-zero messageResId for ${failed.reason}", 0, failed.failureDetails!!.messageResId)
                assertTrue(failed.failureDetails!!.resolveMessage(context).isNotBlank())
            }

            vaultDao.updateVaultOutboundMmsSendState(
                messageMetaId = metaId,
                msgBox = Telephony.Mms.MESSAGE_BOX_SENT,
                responseStatus = null,
                serverMessageId = null,
                updatedAtMillis = System.currentTimeMillis(),
            )
            val ineligible = createHandler().retryVaultMmsSuspend(metaId) as OutboundSmsResult.Failed
            assertEquals(R.string.vault_mms_error_retry_ineligible, ineligible.failureDetails?.messageResId)
        }

    @Suppress("LongParameterList")
    private fun createHandler(
        isDefaultSmsRoleHeld: Boolean = true,
        includeVaultDao: Boolean = true,
        includeCoordinator: Boolean = true,
        includeCrypto: Boolean = true,
        includeCarrierResolver: Boolean = true,
        maxMessageSizeBytes: Int = 300_000,
        rejectedError: MmsUiErrorState? = null,
        cryptoOverride: TinkStreamingAttachmentCrypto? = null,
    ): OutboundSmsCustodyHandler {
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
                    rejectedError?.let { MmsSubmissionResult.Rejected(it) } ?: error("unused")

                override fun handleInboundWapPush(
                    rawPduBytes: ByteArray,
                    subscriptionId: Int,
                    autoDownload: Boolean,
                ) = error("unused")

                override fun retryDownloadNotification(
                    notificationMmsId: Long,
                    contentLocation: String,
                    transactionId: String,
                    subscriptionId: Int,
                ) = error("unused")

                override fun retryFailedOutboundMms(
                    mmsId: Long,
                    subscriptionIdOverride: Int?,
                ) = error("unused")

                override suspend fun dispatchVaultOutboundPduSuspend(
                    messageMetaId: Long,
                    subscriptionId: Int,
                    transactionId: String,
                    encodedBytes: ByteArray,
                    partCount: Int,
                ): MmsSubmissionResult =
                    rejectedError?.let { MmsSubmissionResult.Rejected(it) }
                        ?: MmsSubmissionResult.InFlight(
                            transferId = "tx-$messageMetaId",
                            mmsId = messageMetaId,
                            stagedContentUri =
                                FileProvider.getUriForFile(
                                    context,
                                    MmsPduFileProvider.authorityFor(context),
                                    File(context.cacheDir, "dummy-$messageMetaId.pdu").apply { writeBytes(encodedBytes) },
                                ),
                            slotId = "0",
                        )

                override fun onPendingIntentResult(
                    transferId: String,
                    resultCode: Int,
                    responseData: ByteArray?,
                    httpStatusCode: Int,
                ) = Unit
            }
        val carrierResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = maxMessageSizeBytes,
                    )
            }
        return OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = NoOpWaveN1100SmsGateway(),
            notificationDispatcher = NoOpWaveN1100NotificationDispatcher(),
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
            smsRoleController = WaveN1100RoleController(context.packageName, isDefaultSmsRoleHeld),
            logger = NoOpWaveN1100Logger,
            trackerStore = trackerStore,
            activeSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getDefaultSmsSubscriptionId(): Int = 1

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 1,
                                simSlotIndex = 0,
                                displayName = "SIM 1",
                                carrierName = "TestCarrier",
                                isDefaultSms = true,
                            ),
                        )
                },
            vaultTrashDaoProvider = if (includeVaultDao) ({ vaultDao }) else null,
            mmsTransportCoordinatorProvider = if (includeCoordinator) ({ coordinator }) else null,
            attachmentCryptoProvider = if (includeCrypto) ({ cryptoOverride ?: attachmentCrypto }) else null,
            mmsCarrierConfigResolver = if (includeCarrierResolver) carrierResolver else null,
        )
    }
}

private class WaveN1100RoleController(
    override val packageName: String,
    private val roleHeld: Boolean,
) : SmsRoleController {
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = roleHeld

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

private class NoOpWaveN1100SmsGateway : SmsTransportGateway {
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

private class NoOpWaveN1100NotificationDispatcher : SmsNotificationDispatcher {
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

private object NoOpWaveN1100Logger : AppLogger {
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
