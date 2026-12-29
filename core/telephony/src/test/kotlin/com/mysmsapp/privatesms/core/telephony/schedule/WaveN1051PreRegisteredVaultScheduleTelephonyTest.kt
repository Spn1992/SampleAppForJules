package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN1051PreRegisteredVaultScheduleTelephonyTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var notificationManager: NotificationManager
    private lateinit var vaultMembershipResolver: VaultMembershipResolver
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private val smsSentCount = AtomicInteger(0)
    private val mmsSentCount = AtomicInteger(0)

    @Before
    fun setUp() {
        smsSentCount.set(0)
        mmsSentCount.set(0)
        context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        filesRoot = File(context.filesDir, "wave_n1051_telephony_${UUID.randomUUID()}").apply { mkdirs() }
        dbFile = File(context.cacheDir, "wave_n1051_telephony_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        notificationManager = context.getSystemService(NotificationManager::class.java)
        shadowOf(notificationManager).setNotificationsEnabled(true)

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val attachmentCrypto = TinkStreamingAttachmentCrypto(filesRoot, PassthroughKeyWrapper())
        attachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto)

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
            }

        val notificationHelper = ScheduleNotificationHelper(context)
        vaultMembershipResolver =
            VaultMembershipResolver(
                vaultTrashDao = database.vaultTrashDao(),
                appMetadataDao = database.appMetadataDao(),
            )

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createCountingSmsTransport(),
                providerStore = TelephonySmsProviderStore(context, createNoOpInboxSorter()),
                smsRoleController = createGrantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { createCountingMmsTransport() },
                scheduledMmsAttachmentStore = attachmentStore,
                vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
                vaultMembershipResolverProvider = Provider { vaultMembershipResolver },
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler = createNoOpFallbackScheduler(),
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
                vaultMembershipResolverProvider = Provider { vaultMembershipResolver },
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        filesRoot.deleteRecursively()
    }

    @Test
    fun radioDispatcher_blocksPreRegisteredVaultSingleAndGroupRecipientsAndFailsClosedOnCorruptedJson() =
        runTest {
            val now = 1_767_000_000_000L
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550109999", displayName = "PreReg Secret", nowMillis = now)

            val preregSingleUuid = "11111111-1111-4111-8111-111111111111"
            val preregGroupUuid = "22222222-2222-4222-8222-222222222222"
            val publicControlUuid = "33333333-3333-4333-8333-333333333333"
            val corruptedControlUuid = "44444444-4444-4444-8444-444444444444"

            // 1. Pre-registered single SMS (formatted variant, no vaulted_thread_rule row)
            seedScheduledMessage(
                scheduleUuid = preregSingleUuid,
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-9999",
                groupRecipientsJson = null,
                isMms = false,
                scheduledForEpochMillis = now - 5_000L,
                now = now - 60_000L,
            )
            // 2. Pre-registered group MMS (one recipient is pre-registered)
            seedScheduledMessage(
                scheduleUuid = preregGroupUuid,
                conversationId = 0L,
                recipientAddress = "+15550199111",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199111", "+1-555-010-9999")),
                isMms = true,
                scheduledForEpochMillis = now - 5_000L,
                now = now - 60_000L,
            )
            // 3. Public control SMS
            seedScheduledMessage(
                scheduleUuid = publicControlUuid,
                conversationId = 88L,
                recipientAddress = "+15550199111",
                groupRecipientsJson = null,
                isMms = false,
                scheduledForEpochMillis = now - 5_000L,
                now = now - 60_000L,
            )

            val singleDispatched = dispatcher.dispatchDueMessage(preregSingleUuid, nowEpochMillis = now)
            val groupDispatched = dispatcher.dispatchDueMessage(preregGroupUuid, nowEpochMillis = now)
            assertEquals("Pre-registered single SMS must return false", false, singleDispatched)
            assertEquals("Pre-registered group MMS must return false", false, groupDispatched)
            assertEquals("Pre-registered single SMS must not dispatch", 0, smsSentCount.get())
            assertEquals("Pre-registered group MMS must not dispatch", 0, mmsSentCount.get())
            assertTrue(
                "No notifications may be posted for suppressed pre-registered Vault schedules",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )

            val publicDispatched = dispatcher.dispatchDueMessage(publicControlUuid, nowEpochMillis = now)
            assertTrue("Public control SMS must still dispatch", publicDispatched)
            assertEquals("Public control SMS must still dispatch", 1, smsSentCount.get())

            // Corrupt pre-registered store JSON -> fail closed on dispatch
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = now + 1_000L,
                    updatedAtEpochMillis = now + 1_000L,
                ),
            )
            seedScheduledMessage(
                scheduleUuid = corruptedControlUuid,
                conversationId = 89L,
                recipientAddress = "+15550199111",
                groupRecipientsJson = null,
                isMms = false,
                scheduledForEpochMillis = now - 1_000L,
                now = now - 30_000L,
            )
            dispatcher.dispatchDueMessage(corruptedControlUuid, nowEpochMillis = now + 2_000L)
            assertEquals(
                "Corrupted pre-registered Vault JSON must fail closed and suppress radio dispatch",
                1,
                smsSentCount.get(),
            )
        }

    @Test
    fun directBootCoordinator_reconcileInFlight_cancelsPreRegisteredVaultAndFailsClosedOnCorruptedJson() =
        runTest {
            val baseNow = 1_767_100_000_000L
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550108888", displayName = "PreReg InFlight", nowMillis = baseNow)

            val preregInFlightUuid = "55555555-5555-4555-8555-555555555555"
            val publicInFlightUuid = "66666666-6666-4666-8666-666666666666"
            val corruptedInFlightUuid = "77777777-7777-4777-8777-777777777777"

            // Seed in-flight timed-out pre-registered Vault SMS (no vaulted_thread_rule row)
            seedScheduledMessage(
                scheduleUuid = preregInFlightUuid,
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-8888",
                groupRecipientsJson = null,
                isMms = false,
                state = ScheduledMessageState.SENDING,
                partState = ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                scheduledForEpochMillis = baseNow - 600_000L,
                now = baseNow - 600_000L,
            )
            // Seed in-flight timed-out public SMS
            seedScheduledMessage(
                scheduleUuid = publicInFlightUuid,
                conversationId = 99L,
                recipientAddress = "+15550199222",
                groupRecipientsJson = null,
                isMms = false,
                state = ScheduledMessageState.SENDING,
                partState = ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                scheduledForEpochMillis = baseNow - 600_000L,
                now = baseNow - 600_000L,
            )

            coordinator.reconcileAll(reason = ReconcileReason.BOOT_COMPLETED, nowEpochMillis = baseNow)

            val preregRow = database.scheduledMessageLedgerDao().getWithParts(preregInFlightUuid)
            assertNotNull(preregRow)
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, preregRow!!.message.state)
            val publicRow = database.scheduledMessageLedgerDao().getWithParts(publicInFlightUuid)
            assertNotNull(publicRow)
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, publicRow!!.message.state)
            assertEquals(
                "Only the public interrupted in-flight schedule may post a notification; pre-registered Vault must be suppressed",
                1,
                shadowOf(notificationManager).allNotifications.size,
            )

            // Now corrupt pre-registered JSON and verify reconciliation fails closed without surfacing notifications
            notificationManager.cancelAll()
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{invalid-json",
                    createdAtEpochMillis = baseNow + 1_000L,
                    updatedAtEpochMillis = baseNow + 1_000L,
                ),
            )
            seedScheduledMessage(
                scheduleUuid = corruptedInFlightUuid,
                conversationId = 100L,
                recipientAddress = "+15550199333",
                groupRecipientsJson = null,
                isMms = false,
                state = ScheduledMessageState.SENDING,
                partState = ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                scheduledForEpochMillis = baseNow - 600_000L,
                now = baseNow - 600_000L,
            )

            coordinator.reconcileAll(reason = ReconcileReason.BOOT_COMPLETED, nowEpochMillis = baseNow + 2_000L)

            val reconciledCorrupted = database.scheduledMessageLedgerDao().getWithParts(corruptedInFlightUuid)
            assertNotNull(reconciledCorrupted)
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, reconciledCorrupted!!.message.state)
            assertTrue(
                "No failure notifications may be emitted when Vault snapshot fails to load",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Suppress("LongParameterList")
    private suspend fun seedScheduledMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        groupRecipientsJson: String?,
        isMms: Boolean,
        state: ScheduledMessageState = ScheduledMessageState.SCHEDULED,
        partState: ScheduledMessagePartState = ScheduledMessagePartState.QUEUED,
        scheduledForEpochMillis: Long,
        now: Long,
    ) {
        val body = "Body for $scheduleUuid"
        database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = conversationId,
                    recipientAddress = recipientAddress,
                    recipientDisplayName = recipientAddress,
                    groupRecipientsJson = groupRecipientsJson,
                    isMms = isMms,
                    bodyText = body,
                    scheduledForEpochMillis = scheduledForEpochMillis,
                    exactAlarmGranted = true,
                    state = state.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = body.length,
                        state = partState.name,
                        requestCode = scheduleUuid.hashCode(),
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
    }

    private fun createCountingSmsTransport(): SmsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) {
                smsSentCount.incrementAndGet()
            }

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) {
                smsSentCount.incrementAndGet()
            }
        }

    private fun createCountingMmsTransport(): MmsTransportCoordinator =
        object : MmsTransportCoordinator {
            private val nextMmsId = AtomicLong(500L)
            override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

            override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                mmsSentCount.incrementAndGet()
                val id = nextMmsId.incrementAndGet()
                return MmsSubmissionResult.InFlight(
                    transferId = "tx-$id",
                    mmsId = id,
                    stagedContentUri = Uri.parse("content://mms/staged/$id"),
                    slotId = "slot-0",
                )
            }

            override fun handleInboundWapPush(
                rawPduBytes: ByteArray,
                subscriptionId: Int,
                autoDownload: Boolean,
            ): InboundWapPushOutcome = InboundWapPushOutcome.Rejected(unusedError())

            override fun retryDownloadNotification(
                notificationMmsId: Long,
                contentLocation: String,
                transactionId: String,
                subscriptionId: Int,
            ): MmsSubmissionResult = MmsSubmissionResult.Rejected(unusedError())

            override fun retryFailedOutboundMms(
                mmsId: Long,
                subscriptionIdOverride: Int?,
            ): MmsSubmissionResult = MmsSubmissionResult.Rejected(unusedError())

            override fun onPendingIntentResult(
                transferId: String,
                resultCode: Int,
                responseData: ByteArray?,
                httpStatusCode: Int,
            ) = Unit

            private fun unusedError(): MmsUiErrorState =
                MmsUiErrorState(
                    code = MmsErrorCode.UNSPECIFIED_FAILURE,
                    title = "Unused",
                    userMessage = "unused",
                    canRetry = false,
                )
        }

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createGrantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun createNoOpFallbackScheduler(): FallbackWorkScheduler =
        object : FallbackWorkScheduler {
            override fun scheduleInexactFallbackWork(
                uniqueKey: String,
                delayMillis: Long,
            ) = Unit

            override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
        }

    private class PassthroughKeyWrapper : MasterKeyWrapper {
        override fun wrap(
            plaintextKey: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = plaintextKey.copyOf()

        override fun unwrap(
            wrappedBlob: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = wrappedBlob.copyOf()
    }
}
