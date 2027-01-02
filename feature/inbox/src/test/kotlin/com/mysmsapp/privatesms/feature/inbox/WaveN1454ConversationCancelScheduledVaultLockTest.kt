package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1454ConversationCancelScheduledVaultLockTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var vaultAuth: VaultAuthSessionManager
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var viewModel: LiveConversationViewModel

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        dispatcher = buildDispatcher()
        viewModel =
            LiveConversationViewModel(
                scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                telephonyThreadRepository = emptyThreadRepository(),
                outboundSmsCustodyHandler = createOutboundHandler(),
                smsRoleController = grantedRoleController(),
                appMetadataDao = db.appMetadataDao(),
                starredMessageDao = db.starredMessageDao(),
                scheduledSmsRadioDispatcher = dispatcher,
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `onCancelScheduledMessage preserves vaulted row and reports failure while Vault is locked`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val vaultedUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            dispatcher.scheduleMessage(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                recipientDisplayName = "Secret",
                bodyText = "Vaulted scheduled message",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            viewModel.onCancelScheduledMessage(scheduleUuid = vaultedUuid, nowEpochMillis = now + 1_000L)

            assertNotNull(db.scheduledMessageLedgerDao().getWithParts(vaultedUuid))
            assertNull(viewModel.uiState.value.actionFeedbackMessage)
            assertEquals(
                "Couldn't update scheduled message. Please try again.",
                viewModel.uiState.value.mmsStatusMessage,
            )
        }

    @Test
    fun `onCancelScheduledMessage deletes vaulted row and reports canceled once Vault is unlocked`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val vaultedUuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            dispatcher.scheduleMessage(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                recipientDisplayName = "Secret",
                bodyText = "Vaulted scheduled message",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )
            vaultAuth.unlockVaultWithBiometricSuccess()

            viewModel.onCancelScheduledMessage(scheduleUuid = vaultedUuid, nowEpochMillis = now + 1_000L)

            assertNull(db.scheduledMessageLedgerDao().getWithParts(vaultedUuid))
            assertEquals("Scheduled message canceled.", viewModel.uiState.value.actionFeedbackMessage)
            assertNull(viewModel.uiState.value.mmsStatusMessage)
        }

    @Test
    fun `onCancelScheduledMessage deletes non-vaulted row while Vault is locked`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val publicUuid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            dispatcher.scheduleMessage(
                scheduleUuid = publicUuid,
                conversationId = 99L,
                recipientAddress = "+15550199999",
                recipientDisplayName = "Public",
                bodyText = "Public scheduled message",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            viewModel.onCancelScheduledMessage(scheduleUuid = publicUuid, nowEpochMillis = now + 1_000L)

            assertNull(db.scheduledMessageLedgerDao().getWithParts(publicUuid))
            assertEquals("Scheduled message canceled.", viewModel.uiState.value.actionFeedbackMessage)
            assertNull(viewModel.uiState.value.mmsStatusMessage)
        }

    private fun buildDispatcher(): ScheduledSmsRadioDispatcher {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(context)
        lateinit var coordinator: DirectBootScheduleCoordinator
        val created =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = noOpRadioTransport(),
                providerStore = TelephonySmsProviderStore(context, noOpInboxSorter()),
                smsRoleController = grantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                vaultTrashDaoProvider = Provider { db.vaultTrashDao() },
                vaultAuthSessionManager = vaultAuth,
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
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { created },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return created
    }

    private fun createOutboundHandler(): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway =
                object : SmsTransportGateway {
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
                },
            notificationDispatcher =
                object : SmsNotificationDispatcher {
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
                },
            backgroundInboxSorter = noOpInboxSorter(),
        )

    private fun emptyThreadRepository(): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> = emptyList()

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = 0

            override suspend fun resolveThreadId(address: String): Long? = null
        }

    private fun grantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun noOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun noOpRadioTransport(): SmsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) = Unit

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) = Unit
        }
}
