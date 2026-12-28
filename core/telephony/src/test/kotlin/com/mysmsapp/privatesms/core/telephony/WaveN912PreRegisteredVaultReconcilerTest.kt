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
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN912PreRegisteredVaultReconcilerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var preRegisteredStore: VaultPreRegisteredContactsStore
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private lateinit var zeroWriteSmsProvider: RecordingZeroWriteSmsProvider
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
        dao = database.vaultTrashDao()
        preRegisteredStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        val crypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("vault_files"),
                EphemeralAesGcmKeyWrapper(),
            )
        stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { clockMillis },
                preRegisteredVaultContactsStore = preRegisteredStore,
            )
        zeroWriteSmsProvider = Robolectric.setupContentProvider(RecordingZeroWriteSmsProvider::class.java, "sms")
        zeroWriteSmsProvider.resetCounts()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `reconcileDispatched auto-vaults incoming SMS and MMS for pre-registered contact with zero FTS exposure`() =
        runTest {
            assertTrue(
                preRegisteredStore
                    .registerContact(
                        rawAddress = "+91 98765-43210",
                        displayName = "Sensitive Contact",
                        nowMillis = clockMillis,
                    ).isSuccess,
            )

            val smsId = provider.seedSms(address = "09876543210", body = "First confidential text")
            val mmsId =
                provider.seedGroupMms(
                    subject = "Confidential scan",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, "+919876543210", MmsAddressEntry.PDU_HEADER_FROM),
                            MmsAddressEntry(1, "insert-address-token", MmsAddressEntry.PDU_HEADER_TO),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Encrypted MMS body",
                            ),
                        ),
                )

            val report = reconciler.reconcileWithProvider()
            assertEquals(2, report.autoVaultedIncomingMessages)

            assertNull(provider.readSmsEnvelope(smsId))
            assertNull(provider.readMmsRecord(mmsId))

            val vaulted = dao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(2, vaulted.size)
            assertTrue(
                vaulted.any {
                    it.protocol == MessageProtocol.SMS &&
                        SenderAddressNormalizer.DEFAULT.normalize(it.address) == "+919876543210"
                },
            )
            assertTrue(vaulted.any { it.protocol == MessageProtocol.MMS })
            assertTrue(dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).isEmpty())
            assertTrue(dao.searchProviderBackedMessages("confidential*").isEmpty())
        }

    @Test
    fun `reconcileSingleRow auto-vaults single SMS and MMS matching pre-registered private contact`() =
        runTest {
            preRegisteredStore.registerContact(rawAddress = "+1 (415) 555-0199", nowMillis = clockMillis)

            val smsId = provider.seedSms(address = "+14155550199", body = "Single row secret SMS")
            val smsReport = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$smsId")
            assertEquals(1, smsReport.autoVaultedIncomingMessages)
            assertNull(provider.readSmsEnvelope(smsId))

            val mmsId =
                provider.seedGroupMms(
                    subject = "Single row secret MMS",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, "+1 415-555-0199", MmsAddressEntry.PDU_HEADER_FROM),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Hidden attachment",
                            ),
                        ),
                )
            val mmsReport = reconciler.reconcileWithProvider(triggeredUri = "content://mms/$mmsId")
            assertEquals(1, mmsReport.autoVaultedIncomingMessages)
            assertNull(provider.readMmsRecord(mmsId))

            assertEquals(2, dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)
            assertTrue(dao.searchProviderBackedMessages("secret*").isEmpty())
        }

    @Test
    fun `removing pre-registered contact rule stops future auto-vaulting without deleting vaulted messages`() =
        runTest {
            preRegisteredStore.registerContact(rawAddress = "+919811122233", nowMillis = clockMillis)
            assertTrue(preRegisteredStore.removeContact("+919811122233", nowMillis = clockMillis + 1_000L))

            val publicSmsId = provider.seedSms(address = "+919811122233", body = "Regular inbox message")
            val report = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$publicSmsId")

            assertEquals(0, report.autoVaultedIncomingMessages)
            assertNotNull(provider.readSmsEnvelope(publicSmsId))
            val publicRows = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            assertEquals(1, publicRows.size)
            assertEquals("+919811122233", SenderAddressNormalizer.DEFAULT.normalize(publicRows.single().address))
        }

    @Test
    fun `sendVaultSmsSuspend with threadId 0 locks outbound message into VAULT_OWNED without public provider writes`() =
        runTest {
            val gateway = RecordingVaultSmsGateway()
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = gateway,
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter()),
                    smsRoleController = FakeSmsRoleController(),
                    activeSimProvider = FakeDualSimProvider(),
                    vaultTrashDaoProvider = { dao },
                )

            val saved = preRegisteredStore.registerContact(rawAddress = "+91 98765-00011", displayName = "Dr. Patel")
            val contact = saved.contact!!
            val result =
                handler.sendVaultSmsSuspend(
                    threadId = 0L,
                    recipient = contact.normalizedAddress,
                    displayTitle = contact.displayTitle,
                    body = "First private message",
                    timestampEpochMs = clockMillis,
                )

            assertTrue(result is OutboundSmsResult.Sent)
            assertEquals(0, zeroWriteSmsProvider.insertCount.get())
            assertEquals(0, zeroWriteSmsProvider.updateCount.get())
            assertEquals(0, zeroWriteSmsProvider.deleteCount.get())
            assertEquals("+919876500011", gateway.lastRecipient)
            assertEquals("First private message", gateway.lastBody)

            val vaulted = dao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaulted.size)
            assertEquals(0L, vaulted.single().threadId)
            assertNull(vaulted.single().providerMessageId)
            assertEquals("+919876500011", SenderAddressNormalizer.DEFAULT.normalize(vaulted.single().address))
            val archivedSms = dao.getArchivedSms(vaulted.single().messageMetaId)
            assertNotNull(archivedSms)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, archivedSms!!.smsType)
            assertTrue(dao.searchProviderBackedMessages("private*").isEmpty())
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

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class RecordingVaultSmsGateway : SmsTransportGateway {
        var lastRecipient: String? = null
        var lastBody: String? = null

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            lastRecipient = destinationAddress
            lastBody = body
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            lastRecipient = destinationAddress
            lastBody = body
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
