package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VaultOutboundSmsSignatureTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var metadataDao: AppMetadataDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        vaultDao = database.vaultTrashDao()
        metadataDao = database.appMetadataDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sendVaultSmsSuspend_appendsSignatureOnceBeforeSimpleCharacterTransliteration() =
        runTest {
            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "— Café", 1_000L)
            metadataDao.upsertValue(
                TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED,
                "true",
                1_000L,
            )
            val gateway = CapturingVaultSmsGateway()
            val handler = createHandler(gateway)

            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    body = "Crème brûlée",
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                    includeSignature = true,
                )

            assertTrue(result is OutboundSmsResult.Sent)
            // è and é are native GSM-7 characters and preserved; û and — are transliterated to u and -.
            val expected = "Crème brulée\n- Café"
            assertEquals(listOf(expected), gateway.sentBodies)
            val metaId = VaultSmsUriContract.parseMessageMetaId((result as OutboundSmsResult.Sent).messageUris.single())!!
            assertEquals(expected, vaultDao.getArchivedSms(metaId)?.body)
        }

    @Test
    fun sendVaultSmsSuspend_omitsSignatureWhenHiddenForSessionOrDisabled() =
        runTest {
            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Secret Sig", 1_000L)
            val gateway = CapturingVaultSmsGateway()
            val handler = createHandler(gateway)

            val hiddenResult =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    body = "Discreet note",
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                    includeSignature = false,
                )
            assertTrue(hiddenResult is OutboundSmsResult.Sent)
            assertEquals(listOf("Discreet note"), gateway.sentBodies)

            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "false", 2_000L)
            val disabledResult =
                handler.sendVaultSmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    body = "Global off",
                    subId = 2,
                    timestampEpochMs = 1_760_000_001_000L,
                    includeSignature = true,
                )
            assertTrue(disabledResult is OutboundSmsResult.Sent)
            assertEquals(listOf("Discreet note", "Global off"), gateway.sentBodies)
        }

    @Test
    fun sendVaultSmsSuspend_respectsPerSimAndThreadOverrideWithoutDoubleAppending() =
        runTest {
            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.simSignatureKey(2), "-- Work SIM", 1_000L)
            val gateway = CapturingVaultSmsGateway()
            val handler = createHandler(gateway)

            handler.sendVaultSmsSuspend(
                threadId = 77L,
                recipient = "+15559990000",
                displayTitle = "Sam",
                body = "Already signed\n-- Work SIM",
                subId = 2,
                timestampEpochMs = 1_760_000_000_000L,
                includeSignature = true,
            )
            assertEquals(listOf("Already signed\n-- Work SIM"), gateway.sentBodies)

            val threadKey =
                PerThreadNotificationChannelManager
                    .candidateThreadKeys(threadId = 77L, sender = "+15559990000")
                    .first()
            metadataDao.upsertValue(
                SmsSignatureResolver.threadSignatureKey(threadKey),
                "custom:-- Thread Sig",
                2_000L,
            )
            handler.sendVaultSmsSuspend(
                threadId = 77L,
                recipient = "+15559990000",
                displayTitle = "Sam",
                body = "Hello",
                subId = 2,
                timestampEpochMs = 1_760_000_001_000L,
                includeSignature = true,
            )
            assertEquals("Hello\n-- Thread Sig", gateway.sentBodies.last())
        }

    @Test
    fun sendAndPersistSmsSuspend_vaultedRecipientKeepsUnsignedBodyVerbatim() =
        runTest {
            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L)
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15551234567",
                    lockedAtMillis = 1_000L,
                ),
            )
            val gateway = CapturingVaultSmsGateway()
            val handler = createHandler(gateway)

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15551234567"),
                    body = "Forwarded verbatim body",
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                    threadId = 42L,
                )

            assertTrue(result is OutboundSmsResult.Sent)
            assertEquals(listOf("Forwarded verbatim body"), gateway.sentBodies)
            val metaId = VaultSmsUriContract.parseMessageMetaId((result as OutboundSmsResult.Sent).messageUris.single())!!
            assertEquals("Forwarded verbatim body", vaultDao.getArchivedSms(metaId)?.body)
        }

    @Test
    fun sendAndPersistSmsSuspend_vaultedRecipientDoesNotDuplicatePreSignedBody() =
        runTest {
            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L)
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15551234567",
                    lockedAtMillis = 1_000L,
                ),
            )
            val gateway = CapturingVaultSmsGateway()
            val handler = createHandler(gateway)
            val preSignedBody = "Hello there\n-- Custom Sig"

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15551234567"),
                    body = preSignedBody,
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                    threadId = 42L,
                )

            assertTrue(result is OutboundSmsResult.Sent)
            assertEquals(listOf(preSignedBody), gateway.sentBodies)
            val metaId = VaultSmsUriContract.parseMessageMetaId((result as OutboundSmsResult.Sent).messageUris.single())!!
            assertEquals(preSignedBody, vaultDao.getArchivedSms(metaId)?.body)
        }

    @Test
    fun sendAndPersistSmsSuspend_vaultedRecipientAppliesSimpleCharacterTransliterationWithoutSignature() =
        runTest {
            metadataDao.upsertValue(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L)
            metadataDao.upsertValue(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "— Café", 1_000L)
            metadataDao.upsertValue(
                TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED,
                "true",
                1_000L,
            )
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15551234567",
                    lockedAtMillis = 1_000L,
                ),
            )
            val gateway = CapturingVaultSmsGateway()
            val handler = createHandler(gateway)

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15551234567"),
                    body = "Crème brûlée — today",
                    subId = 2,
                    timestampEpochMs = 1_760_000_000_000L,
                    threadId = 42L,
                )

            assertTrue(result is OutboundSmsResult.Sent)
            val expected = "Crème brulée - today"
            assertEquals(listOf(expected), gateway.sentBodies)
            val metaId = VaultSmsUriContract.parseMessageMetaId((result as OutboundSmsResult.Sent).messageUris.single())!!
            assertEquals(expected, vaultDao.getArchivedSms(metaId)?.body)
        }

    private fun createHandler(gateway: SmsTransportGateway): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = NoOpNotificationDispatcher(),
            providerStore = TelephonySmsProviderStore(context, NoOpSorter()),
            smsRoleController = AllowRoleController(),
            preferenceReader = TelephonyMetadataPreferenceReader(context = null, appMetadataDao = metadataDao),
            activeSimProvider = DualSimFixtureProvider(),
            vaultTrashDaoProvider = { vaultDao },
            appMetadataDaoProvider = { metadataDao },
        )

    private class CapturingVaultSmsGateway : SmsTransportGateway {
        val sentBodies = mutableListOf<String>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentBodies += body
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            sentBodies += body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class AllowRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class DualSimFixtureProvider : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    displayName = "Personal",
                    carrierName = "Carrier A",
                    isDefaultSms = true,
                ),
                ActiveSimSlot(
                    subscriptionId = 2,
                    simSlotIndex = 1,
                    displayName = "Work",
                    carrierName = "Carrier B",
                    isDefaultSms = false,
                ),
            )

        override fun getDefaultSmsSubscriptionId(): Int = 1
    }

    private class NoOpSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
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
