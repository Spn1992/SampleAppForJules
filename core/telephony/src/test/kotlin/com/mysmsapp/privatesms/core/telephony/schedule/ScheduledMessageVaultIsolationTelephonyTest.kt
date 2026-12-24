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
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.AospSimulatingTelephonyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ScheduledMessageCleanupHook
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
@Suppress("LongMethod", "LongParameterList", "LargeClass")
class ScheduledMessageVaultIsolationTelephonyTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var notificationManager: NotificationManager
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

        filesRoot = File(context.filesDir, "vault_sched_telephony_${UUID.randomUUID()}").apply { mkdirs() }
        dbFile = File(context.cacheDir, "vault_sched_telephony_${System.nanoTime()}.db").apply { delete() }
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
        attachmentCrypto = TinkStreamingAttachmentCrypto(filesRoot, PassthroughKeyWrapper())
        attachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto)

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
            }

        val notificationHelper = ScheduleNotificationHelper(context)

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
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        filesRoot.deleteRecursively()
    }

    @Test
    fun lockToVault_cancelsVaultedPendingScheduledSmsAndMmsRemovesTriggersAndDeletesStagedAttachments() =
        runTest {
            val now = System.currentTimeMillis()
            val providerDir = File(filesRoot, "provider_mms").apply { mkdirs() }
            val provider = AospSimulatingTelephonyProvider(providerDir)
            provider.seedSms(address = "+15550100123", body = "Secret conversation message")

            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = attachmentCrypto,
                    scheduledMessageCleanupHook =
                        ScheduledMessageCleanupHook { threadIds, normalizedAddresses ->
                            dispatcher.cancelScheduledMessagesForVaultedConversations(
                                threadIds = threadIds,
                                normalizedAddresses = normalizedAddresses,
                            )
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                )
            reconciler.reconcileWithProvider()
            val activeMetas = database.vaultTrashDao().getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            assertEquals(1, activeMetas.size)
            val threadId = activeMetas.single().threadId

            // 1. Pending scheduled SMS for vaulted thread
            val vaultedSmsBundle =
                dispatcher.scheduleMessage(
                    conversationId = threadId,
                    recipientAddress = "+15550100123",
                    recipientDisplayName = "Secret Contact",
                    bodyText = "Vaulted pending SMS",
                    scheduledForEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                )
            val vaultedSmsUuid = vaultedSmsBundle.message.scheduleUuid

            // 2. Pending scheduled MMS (formatted phone variant) with real staged encrypted attachment
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                        MmsAttachmentInput(
                            contentType = "image/png",
                            bytes = "SECRET-MMS-BYTES".encodeToByteArray(),
                            filename = "secret.png",
                        )
                }
            val vaultedMmsBundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 0L,
                    recipientAddresses = listOf("+1 (555) 010-0123"),
                    recipientDisplayName = "Secret Contact",
                    bodyText = "Vaulted pending MMS",
                    attachments = listOf(DraftMmsAttachment("content://picker/secret", "image/png", "secret.png", 16L)),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                )
            val vaultedMmsUuid = vaultedMmsBundle.message.scheduleUuid
            val stagedFile = File(filesRoot, vaultedMmsBundle.orderedAttachments.single().relativeFilePath)
            assertTrue("Staged MMS file must exist before vault lock", stagedFile.exists())

            // 3. Public control scheduled SMS
            val publicBundle =
                dispatcher.scheduleMessage(
                    conversationId = 99L,
                    recipientAddress = "+15550199999",
                    recipientDisplayName = "Public Control",
                    bodyText = "Public pending SMS",
                    scheduledForEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                )
            val publicUuid = publicBundle.message.scheduleUuid

            // Transition thread to VAULT_OWNED
            stateMachine.lockToVault(listOf(activeMetas.single().messageMetaId))

            assertNull(
                "Vaulted scheduled SMS must be removed from ledger on vault lock",
                database.scheduledMessageLedgerDao().getWithParts(vaultedSmsUuid),
            )
            assertNull(
                "Vaulted scheduled MMS must be removed from ledger on vault lock",
                database.scheduledMessageLedgerDao().getWithParts(vaultedMmsUuid),
            )
            val remainingTriggers =
                directBootIndexStore
                    .readEntries()
                    .filter { it.itemType == DirectBootItemType.SCHEDULED_SMS }
                    .map { it.scheduleUuid }
                    .toSet()
            assertFalse("Vaulted SMS Direct Boot trigger must be removed", vaultedSmsUuid in remainingTriggers)
            assertFalse("Vaulted MMS Direct Boot trigger must be removed", vaultedMmsUuid in remainingTriggers)
            assertFalse("Staged MMS attachment file must be deleted on vault lock", stagedFile.exists())

            // Public control must remain untouched
            assertEquals(
                ScheduledMessageState.SCHEDULED.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(publicUuid)!!
                    .message.state,
            )
            assertTrue("Public control Direct Boot trigger must remain intact", publicUuid in remainingTriggers)
        }

    @Test
    fun dispatchDueMessage_blocksVaultedSmsAndGroupMmsWithoutSendingOrPostingNotifications() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            val vaultedSmsUuid = "44444444-4444-4444-8444-444444444444"
            seedScheduledMessage(
                scheduleUuid = vaultedSmsUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                scheduledForEpochMillis = now - 5_000L,
                now = now - 10_000L,
            )
            val vaultedFormattedSmsUuid = "55555555-5555-4555-8555-555555555555"
            seedScheduledMessage(
                scheduleUuid = vaultedFormattedSmsUuid,
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-0123",
                groupRecipientsJson = null,
                scheduledForEpochMillis = now - 5_000L,
                now = now - 10_000L,
            )
            val vaultedGroupMmsUuid = "66666666-6666-4666-8666-666666666666"
            seedScheduledMessage(
                scheduleUuid = vaultedGroupMmsUuid,
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                isMms = true,
                scheduledForEpochMillis = now - 5_000L,
                now = now - 10_000L,
            )

            assertFalse(dispatcher.dispatchDueMessage(vaultedSmsUuid))
            assertFalse(dispatcher.dispatchDueMessage(vaultedFormattedSmsUuid))
            assertFalse(dispatcher.dispatchDueMessage(vaultedGroupMmsUuid))

            assertEquals("Vaulted SMS must never invoke SMS radio", 0, smsSentCount.get())
            assertEquals("Vaulted Group MMS must never invoke MMS transport", 0, mmsSentCount.get())
            assertTrue(
                "Vaulted scheduled dispatch must post zero outcome alerts",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
            for (uuid in listOf(vaultedSmsUuid, vaultedFormattedSmsUuid, vaultedGroupMmsUuid)) {
                val bundle = database.scheduledMessageLedgerDao().getWithParts(uuid)!!
                assertEquals("Vaulted message must never be claimed for dispatch", 0, bundle.message.attemptCount)
                assertNull("Vaulted message must never be written to TelephonyProvider", bundle.message.providerMessageUri)
                assertNull("Vaulted MMS must never have providerMmsId", bundle.message.providerMmsId)
            }
        }

    @Test
    fun cancelScheduledMessagesForVaultedConversations_dismissesPreviouslyPostedOutcomeAlerts() =
        runTest {
            val now = System.currentTimeMillis()
            val bundle =
                dispatcher.scheduleMessage(
                    conversationId = 42L,
                    recipientAddress = "+15550100123",
                    recipientDisplayName = "Secret Contact",
                    bodyText = "Vaulted scheduled SMS",
                    scheduledForEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                )
            val scheduleUuid = bundle.message.scheduleUuid

            val notificationHelper = ScheduleNotificationHelper(context)
            assertTrue(
                "Pre-existing outcome alert should be posted before vaulting",
                notificationHelper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = scheduleUuid,
                    succeeded = false,
                    summaryText = "Delivery failed",
                    isVaultedConversation = false,
                ),
            )
            assertFalse(
                "Pre-existing outcome alert should be visible before vaulting",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )

            val cancelledCount =
                dispatcher.cancelScheduledMessagesForVaultedConversations(
                    threadIds = listOf(42L),
                    normalizedAddresses = listOf("+15550100123"),
                    nowEpochMillis = now + 1_000L,
                )
            assertEquals(1, cancelledCount)
            assertTrue(
                "Cancelling vaulted scheduled messages must dismiss existing outcome alert notifications",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun submitClaimedMmsLocked_cleansUpStagedAttachmentsRowAndNotificationWhenVaultedMidDispatch() =
        runTest {
            val now = System.currentTimeMillis()
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                        MmsAttachmentInput(
                            contentType = "image/png",
                            bytes = "SECRET-RACE-MMS".encodeToByteArray(),
                            filename = "race.png",
                        )
                }
            val mmsBundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 42L,
                    recipientAddresses = listOf("+15550100123"),
                    recipientDisplayName = "Secret Contact",
                    bodyText = "Vaulted mid-dispatch MMS",
                    attachments = listOf(DraftMmsAttachment("content://picker/race", "image/png", "race.png", 15L)),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = now - 1_000L,
                    nowEpochMillis = now - 60_000L,
                )
            val scheduleUuid = mmsBundle.message.scheduleUuid
            val stagedFile = File(filesRoot, mmsBundle.orderedAttachments.single().relativeFilePath)
            assertTrue("Staged MMS attachment must exist before dispatch", stagedFile.exists())

            val notificationHelper = ScheduleNotificationHelper(context)
            assertTrue(
                notificationHelper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = scheduleUuid,
                    succeeded = false,
                    summaryText = "Previous alert",
                    isVaultedConversation = false,
                ),
            )
            assertFalse(shadowOf(notificationManager).allNotifications.isEmpty())

            // Simulate conversation being vaulted between dispatchDueMessageLocked and submitClaimedMmsLocked.
            val vaultLookupCalls = AtomicInteger(0)
            val realVaultDao = database.vaultTrashDao()
            val racingVaultDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    com.mysmsapp.privatesms.core.database.VaultTrashDao::class.java.classLoader,
                    arrayOf(com.mysmsapp.privatesms.core.database.VaultTrashDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getAllVaultedThreads" -> {
                            error("ScheduledSmsRadioDispatcher must not call getAllVaultedThreads() during single-message dispatch")
                        }
                        "isThreadOrNormalizedAddressesVaulted",
                        "existsVaultedThreadByIdOrNormalizedAddress",
                        "existsVaultedThreadByIdOrNormalizedAddressesChunk",
                        "existsVaultedThreadById",
                        "existsVaultedThreadByNormalizedAddress",
                        "existsVaultedThreadByNormalizedAddressesChunk",
                        -> {
                            vaultLookupCalls.getAndIncrement() > 0
                        }
                        else -> method.invoke(realVaultDao, *(args ?: emptyArray()))
                    }
                } as com.mysmsapp.privatesms.core.database.VaultTrashDao

            val racingDispatcher =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = true

                            override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
                        },
                    smsRadioTransport = createCountingSmsTransport(),
                    providerStore = TelephonySmsProviderStore(context, createNoOpInboxSorter()),
                    smsRoleController = createGrantedRoleController(),
                    coordinatorProvider = Provider { coordinator },
                    ioDispatcher = Dispatchers.Unconfined,
                    mmsTransportCoordinatorProvider = Provider { createCountingMmsTransport() },
                    scheduledMmsAttachmentStore = attachmentStore,
                    vaultTrashDaoProvider = Provider { racingVaultDao },
                )

            assertFalse(racingDispatcher.dispatchDueMessage(scheduleUuid))
            assertEquals("Vaulted MMS must never invoke MMS transport", 0, mmsSentCount.get())
            assertNull(
                "Claimed vaulted MMS row must be deleted instead of left in SENDING",
                database.scheduledMessageLedgerDao().getWithParts(scheduleUuid),
            )
            assertFalse("Staged MMS attachment file must be deleted on vaulted abort", stagedFile.exists())
            assertTrue(
                "Pre-existing outcome alert notification must be dismissed on vaulted abort",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun scheduleAndUpdate_vaultedSmsFormattedAndGroupMms_neverArmDirectBootOrPostLockedBootAlerts() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            // 1. scheduleMessage for vaulted thread
            val vaultedThreadSms =
                dispatcher.scheduleMessage(
                    conversationId = 42L,
                    recipientAddress = "+15550100123",
                    recipientDisplayName = "Secret Contact",
                    bodyText = "Vaulted thread SMS",
                    scheduledForEpochMillis = now + 10_000L,
                    nowEpochMillis = now,
                )

            // 2. scheduleMessage for formatted vaulted number with conversation_id = 0
            val vaultedFormattedSms =
                dispatcher.scheduleMessage(
                    conversationId = 0L,
                    recipientAddress = "+1 (555) 010-0123",
                    recipientDisplayName = "Secret Formatted",
                    bodyText = "Vaulted formatted SMS",
                    scheduledForEpochMillis = now + 10_000L,
                    nowEpochMillis = now,
                )

            // 3. scheduleMmsMessage for Group MMS containing a vaulted member
            val vaultedGroupMms =
                dispatcher.scheduleMmsMessage(
                    conversationId = 77L,
                    recipientAddresses = listOf("+15550199999", "+1 (555) 010-0123"),
                    recipientDisplayName = "Group With Secret",
                    bodyText = "Vaulted group MMS",
                    scheduledForEpochMillis = now + 10_000L,
                    nowEpochMillis = now,
                )

            assertTrue(
                "Vaulted scheduleMessage/scheduleMmsMessage must add zero Direct Boot entries",
                directBootIndexStore.readEntries().isEmpty(),
            )

            // 4. Pre-arm a trigger for a schedule that is now vaulted, then call updateScheduledMessage
            val previouslyPublicUuid = vaultedThreadSms.message.scheduleUuid
            directBootIndexStore.upsertEntry(
                entry =
                    com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry(
                        scheduleUuid = previouslyPublicUuid,
                        triggerEpochMillis = now + 10_000L,
                        itemType = DirectBootItemType.SCHEDULED_SMS,
                    ),
                nowEpochMillis = now,
            )
            assertEquals(1, directBootIndexStore.readEntries().size)

            dispatcher.updateScheduledMessage(
                scheduleUuid = previouslyPublicUuid,
                scheduledForEpochMillis = now + 20_000L,
                bodyText = "Updated vaulted SMS",
                nowEpochMillis = now + 1_000L,
            )
            dispatcher.updateScheduledMessage(
                scheduleUuid = vaultedFormattedSms.message.scheduleUuid,
                scheduledForEpochMillis = now + 20_000L,
                bodyText = "Updated formatted vaulted SMS",
                nowEpochMillis = now + 1_000L,
            )
            dispatcher.updateScheduledMessage(
                scheduleUuid = vaultedGroupMms.message.scheduleUuid,
                scheduledForEpochMillis = now + 20_000L,
                bodyText = "Updated vaulted group MMS",
                nowEpochMillis = now + 1_000L,
            )

            assertTrue(
                "updateScheduledMessage for vaulted messages must clear prior Direct Boot entries and add zero new ones",
                directBootIndexStore.readEntries().isEmpty(),
            )

            // 5. Simulate locked boot past the trigger timestamp -> zero pre-unlock alerts posted
            val lockedCoordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = ScheduleNotificationHelper(context),
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = true

                            override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
                        },
                    userUnlockedChecker =
                        object : UserUnlockedChecker {
                            override fun isUserUnlocked(): Boolean = false
                        },
                    fallbackWorkScheduler = createNoOpFallbackScheduler(),
                    reminderDaoProvider = Provider { error("SQLCipher must not be opened while locked") },
                    ledgerDaoProvider = Provider { error("SQLCipher must not be opened while locked") },
                    radioDispatcherProvider = Provider { dispatcher },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            lockedCoordinator.reconcileAll(
                reason = ReconcileReason.LOCKED_BOOT_COMPLETED,
                nowEpochMillis = now + 60_000L,
            )
            assertTrue(
                "Locked boot must post zero pre-unlock alerts for vaulted schedules",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )

            // 6. Unlocked reconcile must also exclude all vaulted schedules (formatted & group MMS)
            coordinator.reconcileAll(
                reason = ReconcileReason.APP_STARTUP,
                nowEpochMillis = now + 60_000L,
            )
            assertEquals("Unlocked reconcile must not dispatch vaulted SMS", 0, smsSentCount.get())
            assertEquals("Unlocked reconcile must not dispatch vaulted MMS", 0, mmsSentCount.get())
            assertTrue(
                "Unlocked reconcile must keep DirectBootTriggerIndexStore empty for vaulted schedules",
                directBootIndexStore.readEntries().isEmpty(),
            )
        }

    @Test
    fun reconcileInFlightRadioMessages_vaultedSendingSmsAndMms_marksNeedsAttentionSkipsProviderAndSuppressesAlert() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            // Seed a vaulted in-flight SMS (formatted address, conversation_id = 0) with a providerMessageUri
            val vaultedSmsUuid = "77777777-7777-4777-8777-777777777777"
            database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = vaultedSmsUuid,
                        conversationId = 0L,
                        recipientAddress = "+1 (555) 010-0123",
                        recipientDisplayName = "Secret Contact",
                        bodyText = "In-flight vaulted SMS",
                        scheduledForEpochMillis = now - 60_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SENDING.name,
                        attemptCount = 1,
                        providerMessageUri = "content://sms/9001",
                        createdAtEpochMillis = now - 120_000L,
                        updatedAtEpochMillis = now - 60_000L,
                    ),
                parts =
                    listOf(
                        ScheduledMessagePartEntity(
                            scheduleUuid = vaultedSmsUuid,
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = 19,
                            state = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                            requestCode = vaultedSmsUuid.hashCode(),
                            attemptCount = 1,
                            dispatchedAtEpochMillis = now - 60_000L,
                            createdAtEpochMillis = now - 120_000L,
                            updatedAtEpochMillis = now - 60_000L,
                        ),
                    ),
            )

            // Seed a vaulted in-flight Group MMS with a providerMmsId
            val vaultedMmsUuid = "88888888-8888-4888-8888-888888888888"
            database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = vaultedMmsUuid,
                        conversationId = 77L,
                        recipientAddress = "+15550199999",
                        recipientDisplayName = "Secret Group",
                        groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                        isMms = true,
                        bodyText = "In-flight vaulted MMS",
                        scheduledForEpochMillis = now - 60_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SENDING.name,
                        attemptCount = 1,
                        providerMmsId = 9002L,
                        createdAtEpochMillis = now - 120_000L,
                        updatedAtEpochMillis = now - 60_000L,
                    ),
                parts =
                    listOf(
                        ScheduledMessagePartEntity(
                            scheduleUuid = vaultedMmsUuid,
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = 19,
                            state = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                            requestCode = vaultedMmsUuid.hashCode(),
                            attemptCount = 1,
                            dispatchedAtEpochMillis = now - 60_000L,
                            createdAtEpochMillis = now - 120_000L,
                            updatedAtEpochMillis = now - 60_000L,
                        ),
                    ),
            )

            // Install a coordinator whose radioDispatcherProvider throws if TelephonyProvider outbox mutation is attempted
            val providerMutationAttempted = AtomicInteger(0)
            val guardingCoordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = ScheduleNotificationHelper(context),
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = true

                            override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
                        },
                    userUnlockedChecker =
                        object : UserUnlockedChecker {
                            override fun isUserUnlocked(): Boolean = true
                        },
                    fallbackWorkScheduler = createNoOpFallbackScheduler(),
                    reminderDaoProvider = Provider { database.reminderScheduleDao() },
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    radioDispatcherProvider =
                        Provider {
                            providerMutationAttempted.incrementAndGet()
                            dispatcher
                        },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            // Trigger reboot recovery
            guardingCoordinator.reconcileAll(
                reason = ReconcileReason.BOOT_COMPLETED,
                nowEpochMillis = now,
            )

            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(vaultedSmsUuid)!!
                    .message.state,
            )
            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(vaultedMmsUuid)!!
                    .message.state,
            )
            assertEquals(
                "Vaulted in-flight recovery must never invoke TelephonyProvider outbox failure mutations",
                0,
                providerMutationAttempted.get(),
            )
            assertTrue(
                "Vaulted in-flight recovery must post zero status-bar notifications",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )

            // Also verify timeout recovery path (APP_STARTUP past grace window) for vaulted SENDING SMS
            val vaultedTimeoutUuid = "99999999-9999-4999-8999-999999999999"
            database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = vaultedTimeoutUuid,
                        conversationId = 42L,
                        recipientAddress = "+15550100123",
                        recipientDisplayName = "Secret Timeout",
                        bodyText = "Timed-out vaulted SMS",
                        scheduledForEpochMillis = now - 600_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SENDING.name,
                        attemptCount = 1,
                        providerMessageUri = "content://sms/9003",
                        createdAtEpochMillis = now - 600_000L,
                        updatedAtEpochMillis = now - 600_000L,
                    ),
                parts =
                    listOf(
                        ScheduledMessagePartEntity(
                            scheduleUuid = vaultedTimeoutUuid,
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = 21,
                            state = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                            requestCode = vaultedTimeoutUuid.hashCode(),
                            attemptCount = 1,
                            dispatchedAtEpochMillis = now - 600_000L,
                            createdAtEpochMillis = now - 600_000L,
                            updatedAtEpochMillis = now - 600_000L,
                        ),
                    ),
            )
            guardingCoordinator.reconcileAll(
                reason = ReconcileReason.APP_STARTUP,
                nowEpochMillis = now,
            )
            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(vaultedTimeoutUuid)!!
                    .message.state,
            )
            assertEquals(0, providerMutationAttempted.get())
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun cancelScheduledMessagesForVaultedConversations_cancelsAllNonSentStatesAndGroupMmsWhilePreservingManyHistoricalSentRows() =
        runTest {
            val now = System.currentTimeMillis()
            val dao = database.scheduledMessageLedgerDao()
            val vaultedThreadId = 42L
            val vaultedAddress = "+15550100123"

            // Seed 500 historical SENT rows (including vaulted and public threads) with parts
            val sentHistoryUuids = ArrayList<String>(500)
            for (index in 1..500) {
                val isVaultedHistory = index % 10 == 0
                val uuid = UUID.randomUUID().toString()
                sentHistoryUuids += uuid
                seedScheduledMessage(
                    scheduleUuid = uuid,
                    conversationId = if (isVaultedHistory) vaultedThreadId else 1_000L + index,
                    recipientAddress = if (isVaultedHistory) vaultedAddress else "+1555020${index.toString().padStart(4, '0')}",
                    groupRecipientsJson = null,
                    state = ScheduledMessageState.SENT,
                    scheduledForEpochMillis = now - 86_400_000L - index * 1_000L,
                    now = now - 86_400_000L - index * 1_000L,
                )
            }

            // Seed one vaulted message in every non-sent state (matched by both thread ID and address -> must deduplicate)
            val nonSentStates = ScheduledMessageState.entries.filter { it != ScheduledMessageState.SENT }
            val nonSentUuids =
                nonSentStates.mapIndexed { index, state ->
                    val uuid = UUID.randomUUID().toString()
                    seedScheduledMessage(
                        scheduleUuid = uuid,
                        conversationId = vaultedThreadId,
                        recipientAddress = vaultedAddress,
                        groupRecipientsJson = null,
                        state = state,
                        scheduledForEpochMillis = now + 60_000L + index * 1_000L,
                        now = now,
                    )
                    uuid
                }

            // Seed a Group MMS whose conversation_id and primary recipient are public, but a group member is vaulted
            val vaultedGroupMmsUuid = UUID.randomUUID().toString()
            seedScheduledMessage(
                scheduleUuid = vaultedGroupMmsUuid,
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson =
                    ScheduledMessageRecipientsCodec.encode(
                        listOf("+15550199999", "+1 (555) 010-0123"),
                    ),
                isMms = true,
                state = ScheduledMessageState.SCHEDULED,
                scheduledForEpochMillis = now + 120_000L,
                now = now,
            )

            // Seed a public control SCHEDULED message that must remain untouched
            val publicControlUuid = UUID.randomUUID().toString()
            seedScheduledMessage(
                scheduleUuid = publicControlUuid,
                conversationId = 99L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                scheduledForEpochMillis = now + 180_000L,
                now = now,
            )

            // Guard that cancelScheduledMessagesForVaultedConversations never falls back to getAllWithParts()
            val guardedDao =
                object : com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao by dao {
                    override suspend fun getAllWithParts(): List<com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts> =
                        error("cancelScheduledMessagesForVaultedConversations must not call getAllWithParts()")
                }
            val guardedDispatcher =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { guardedDao },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = ScheduleNotificationHelper(context),
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = true

                            override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
                        },
                    smsRadioTransport = createCountingSmsTransport(),
                    providerStore = TelephonySmsProviderStore(context, createNoOpInboxSorter()),
                    smsRoleController = createGrantedRoleController(),
                    coordinatorProvider = Provider { coordinator },
                    ioDispatcher = Dispatchers.Unconfined,
                    mmsTransportCoordinatorProvider = Provider { createCountingMmsTransport() },
                    scheduledMmsAttachmentStore = attachmentStore,
                    vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
                )

            val expectedCancelledUuids = nonSentUuids + vaultedGroupMmsUuid
            val cancelledCount =
                guardedDispatcher.cancelScheduledMessagesForVaultedConversations(
                    threadIds = listOf(vaultedThreadId),
                    normalizedAddresses = listOf("+1 (555) 010-0123"),
                    nowEpochMillis = now + 5_000L,
                )

            assertEquals(
                "All non-sent states and vaulted group MMS should cancel once each",
                expectedCancelledUuids.size,
                cancelledCount,
            )
            for (uuid in expectedCancelledUuids) {
                assertNull("Cancelled vaulted message $uuid must be deleted", dao.getWithParts(uuid))
            }
            assertEquals(
                "Public control message must remain SCHEDULED",
                ScheduledMessageState.SCHEDULED.name,
                dao.getWithParts(publicControlUuid)!!.message.state,
            )
            // Verify historical SENT rows (including vaulted ones) were preserved
            assertEquals(
                ScheduledMessageState.SENT.name,
                dao.getWithParts(sentHistoryUuids[9])!!.message.state,
            )
            assertEquals(
                ScheduledMessageState.SENT.name,
                dao.getWithParts(sentHistoryUuids.last())!!.message.state,
            )
            assertEquals(501, dao.getAllWithParts().size)
        }

    private suspend fun seedScheduledMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        groupRecipientsJson: String?,
        isMms: Boolean = false,
        state: ScheduledMessageState = ScheduledMessageState.SCHEDULED,
        scheduledForEpochMillis: Long,
        now: Long,
    ) {
        val body = "Scheduled body $scheduleUuid"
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
                        state = ScheduledMessagePartState.QUEUED.name,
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
                    recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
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
