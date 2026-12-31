package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VaultOutboundSmsStorageGuardsTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var realVaultDao: VaultTrashDao
    private lateinit var smsProvider: VaultOutboundSmsCustodyTest.RecordingZeroWriteSmsProvider
    private lateinit var trackerStore: SharedPreferencesOutboundSmsTrackerStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        realVaultDao = database.vaultTrashDao()
        smsProvider =
            Robolectric.setupContentProvider(
                VaultOutboundSmsCustodyTest.RecordingZeroWriteSmsProvider::class.java,
                "sms",
            )
        smsProvider.resetCounts()
        trackerStore = SharedPreferencesOutboundSmsTrackerStore(context)
        trackerStore.clearAll()
    }

    @After
    fun tearDown() {
        trackerStore.clearAll()
        database.close()
    }

    @Test
    fun sendVaultSmsSuspend_catchesPersistStorageError_returnsFailedWithEmptyUrisAndZeroProviderWrites() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao).apply { insertError = IOException("SQLCipher disk I/O error") }
            val gateway = RecordingGateway()
            val handler = createHandler(dao = faultDao, gateway = gateway)

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Unsent confidential draft",
                    subId = 1,
                )

            assertTrue("Expected Failed result, got $result", result is OutboundSmsResult.Failed)
            val failed = result as OutboundSmsResult.Failed
            assertTrue("Expected empty failedUris so draft is preserved", failed.failedUris.isEmpty())
            assertNotNull("Expected mapped failureDetails", failed.failureDetails)
            assertEquals(SmsSendFailureReason.GENERIC_FAILURE, failed.failureDetails?.reason)
            assertEquals(0, gateway.sendCalls)
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
        }

    @Test
    fun sendVaultSmsSuspend_catchesPersistStorageErrorOnInactiveSim_returnsInactiveSimFailureWithEmptyUris() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao).apply { insertError = IllegalStateException("SQLCipher locked") }
            val handler = createHandler(dao = faultDao, activeSims = emptyList())

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Draft on inactive SIM",
                    subId = 99,
                )

            assertTrue("Expected Failed result, got $result", result is OutboundSmsResult.Failed)
            val failed = result as OutboundSmsResult.Failed
            assertTrue(failed.failedUris.isEmpty())
            assertEquals(SmsSendFailureReason.INACTIVE_SIM, failed.failureDetails?.reason)
            assertEquals(0, smsProvider.insertCount.get())
        }

    @Test
    fun sendVaultSmsSuspend_rethrowsCancellationExceptionFromPersist() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao).apply { insertError = CancellationException("cancelled") }
            val handler = createHandler(dao = faultDao)

            var caughtCancellation = false
            try {
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Will cancel",
                    subId = 1,
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException to propagate", caughtCancellation)
        }

    @Test
    fun sendVaultSmsSuspend_catchesUpdateStateErrorAfterDispatchFailure_andPersistsTrackerDetails() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao).apply { updateSendStateError = IOException("SQLCipher busy") }
            val gateway = RecordingGateway(throwOnSend = true)
            val handler = createHandler(dao = faultDao, gateway = gateway)

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Dispatch fails and update fails",
                    subId = 1,
                )

            assertTrue(result is OutboundSmsResult.Failed)
            val failed = result as OutboundSmsResult.Failed
            assertEquals(1, failed.failedUris.size)
            assertEquals(SmsSendFailureReason.GENERIC_FAILURE, failed.failureDetails?.reason)
            val recorded = handler.getRecordedSendFailure(failed.failedUris.single())
            assertEquals(SmsSendFailureReason.GENERIC_FAILURE, recorded?.reason)
            assertEquals(0, smsProvider.insertCount.get())
        }

    @Test
    fun retryVaultSmsSuspend_catchesDaoReadAndResetExceptions_andPreservesTrackerOnResetFailure() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao)
            val gateway = RecordingGateway(throwOnSend = true)
            val handler = createHandler(dao = faultDao, gateway = gateway)

            val initial =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Retry storage failure test",
                    subId = 1,
                ) as OutboundSmsResult.Failed
            val failedUri = initial.failedUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(failedUri)!!

            // 1. getMessageMetaById throws
            faultDao.getMetaError = IOException("meta read failed")
            val metaReadFailure = handler.retryVaultSmsSuspend(metaId)
            assertTrue(metaReadFailure is OutboundSmsResult.Failed)
            assertNotNull((metaReadFailure as OutboundSmsResult.Failed).failureDetails)
            faultDao.getMetaError = null

            // 2. getArchivedSms throws
            faultDao.getArchivedError = IOException("archived read failed")
            val archivedReadFailure = handler.retryVaultSmsSuspend(metaId)
            assertTrue(archivedReadFailure is OutboundSmsResult.Failed)
            assertNotNull((archivedReadFailure as OutboundSmsResult.Failed).failureDetails)
            faultDao.getArchivedError = null

            // 3. resetVaultOutboundSmsForRetry throws -> returns Failed and preserves tracker failure details
            val previousDetails = SmsSendFailureDetails(reason = SmsSendFailureReason.NO_SERVICE, resultCode = 4)
            trackerStore.saveSendFailure(failedUri.toString(), previousDetails)
            faultDao.resetRetryError = IOException("reset write failed")
            val resetFailure = handler.retryVaultSmsSuspend(metaId)
            assertTrue(resetFailure is OutboundSmsResult.Failed)
            assertNotNull((resetFailure as OutboundSmsResult.Failed).failureDetails)
            assertEquals(previousDetails, handler.getRecordedSendFailure(failedUri))
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
            assertTrue(handler.inFlightVaultRetryIds.value.isEmpty())
        }

    @Test
    fun retryVaultSmsSuspend_whenAtomicClaimReturnsFalse_skipsDispatchPreservesTrackerAndClearsInFlightIds() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao)
            val gateway = RecordingGateway(throwOnSend = true)
            val handler = createHandler(dao = faultDao, gateway = gateway)

            val initial =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex Secret",
                    body = "Lost atomic claim test",
                    subId = 1,
                ) as OutboundSmsResult.Failed
            val failedUri = initial.failedUris.single()
            val metaId = VaultSmsUriContract.parseMessageMetaId(failedUri)!!
            val previousDetails = SmsSendFailureDetails(reason = SmsSendFailureReason.NO_SERVICE, resultCode = 4)
            trackerStore.saveSendFailure(failedUri.toString(), previousDetails)

            faultDao.forceResetRetryResult = false
            val retryResult = handler.retryVaultSmsSuspend(metaId)

            assertTrue("Expected Failed when claim returns false, got $retryResult", retryResult is OutboundSmsResult.Failed)
            assertEquals(1, gateway.sendCalls)
            assertEquals(previousDetails, handler.getRecordedSendFailure(failedUri))
            assertTrue(handler.inFlightVaultRetryIds.value.isEmpty())
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
        }

    @Test
    fun retryVaultSmsSuspend_rethrowsCancellationExceptionFromDao() =
        runTest {
            val faultDao = FaultyVaultDao(realVaultDao).apply { getMetaError = CancellationException("cancelled") }
            val handler = createHandler(dao = faultDao)

            var caughtCancellation = false
            try {
                handler.retryVaultSmsSuspend(messageMetaId = 77L)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException to propagate", caughtCancellation)
            assertTrue("Expected inFlightVaultRetryIds cleared on cancellation", handler.inFlightVaultRetryIds.value.isEmpty())
        }

    private fun createHandler(
        dao: VaultTrashDao,
        gateway: SmsTransportGateway = RecordingGateway(),
        activeSims: List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    carrierName = "Carrier A",
                    displayName = "SIM 1",
                    isDefaultSms = true,
                ),
            ),
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = NoOpNotificationDispatcher(),
            providerStore = TelephonySmsProviderStore(context, NoOpSorter()),
            smsRoleController = AllowAllRoleController(),
            activeSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> = activeSims

                    override fun getDefaultSmsSubscriptionId(): Int = activeSims.firstOrNull()?.subscriptionId ?: -1
                },
            trackerStore = trackerStore,
            vaultTrashDaoProvider = { dao },
        )

    private class FaultyVaultDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        var insertError: Throwable? = null
        var getMetaError: Throwable? = null
        var getArchivedError: Throwable? = null
        var resetRetryError: Throwable? = null
        var forceResetRetryResult: Boolean? = null
        var updateSendStateError: Throwable? = null

        override suspend fun insertVaultOutboundSmsAtomic(
            meta: MessageMetaEntity,
            smsEnvelope: ArchivedSmsEnvelopeEntity,
            vaultedThread: VaultedThreadEntity?,
        ): Long {
            insertError?.let { throw it }
            return delegate.insertVaultOutboundSmsAtomic(meta, smsEnvelope, vaultedThread)
        }

        override suspend fun getMessageMetaById(messageMetaId: Long): MessageMetaEntity? {
            getMetaError?.let { throw it }
            return delegate.getMessageMetaById(messageMetaId)
        }

        override suspend fun getArchivedSms(messageMetaId: Long): ArchivedSmsEnvelopeEntity? {
            getArchivedError?.let { throw it }
            return delegate.getArchivedSms(messageMetaId)
        }

        override suspend fun resetVaultOutboundSmsForRetry(
            messageMetaId: Long,
            smsType: Int,
            subId: Int,
            simSlot: Int?,
            timestampMillis: Long,
            deliveryStatus: Int,
            bodyOverride: String?,
        ): Boolean {
            resetRetryError?.let { throw it }
            forceResetRetryResult?.let { return it }
            return delegate.resetVaultOutboundSmsForRetry(
                messageMetaId = messageMetaId,
                smsType = smsType,
                subId = subId,
                simSlot = simSlot,
                timestampMillis = timestampMillis,
                deliveryStatus = deliveryStatus,
                bodyOverride = bodyOverride,
            )
        }

        override suspend fun updateVaultOutboundSmsSendState(
            messageMetaId: Long,
            smsType: Int,
            dateSentMillis: Long?,
            errorCode: Int,
            updatedAtMillis: Long,
        ): Boolean {
            updateSendStateError?.let { throw it }
            return delegate.updateVaultOutboundSmsSendState(
                messageMetaId = messageMetaId,
                smsType = smsType,
                dateSentMillis = dateSentMillis,
                errorCode = errorCode,
                updatedAtMillis = updatedAtMillis,
            )
        }
    }

    private class AllowAllRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class NoOpSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class RecordingGateway(
        private val throwOnSend: Boolean = false,
    ) : SmsTransportGateway {
        var sendCalls = 0

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sendCalls++
            if (throwOnSend) {
                throw IllegalStateException("Simulated dispatch failure")
            }
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            sendCalls++
            sentIntentFactory(0, 1)
            if (throwOnSend) {
                throw IllegalStateException("Simulated dispatch failure")
            }
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class NoOpNotificationDispatcher : SmsNotificationDispatcher {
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
        ): Boolean = true
    }
}
