package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1350ComposeVaultLockEnforcementTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun lockedVault_blocksVaultedScheduledMmsHydrationAndShowsGenericNotice() =
        runBlocking {
            val vaultedUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            insertScheduledMms(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipient = "+15550100123",
                body = "Top secret vaulted body",
                subject = "Top secret subject",
            )
            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

            val viewModel = buildViewModel(scheduleUuid = vaultedUuid, vaultAuth = vaultAuth)
            val state = viewModel.uiState.value

            assertEquals("", state.recipients)
            assertTrue(state.selectedRecipients.isEmpty())
            assertEquals("", state.body)
            assertEquals("", state.subject)
            assertTrue(state.scheduledMmsAttachments.isEmpty())
            assertNull(state.editingScheduleUuid)
            assertTrue(state.isStatusError)
            assertEquals(
                ComposeUiText.Resource(R.string.compose_schedule_load_unavailable_error),
                state.statusText,
            )
            val renderedMessage = context.getString(R.string.compose_schedule_load_unavailable_error).lowercase()
            assertFalse("Generic notice must not reveal vault membership", renderedMessage.contains("vault"))
            assertFalse("Generic notice must not reveal lock state", renderedMessage.contains("lock"))
        }

    @Test
    fun lockedVault_allowsNonVaultedScheduledMessageHydration() =
        runBlocking {
            val publicUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            insertScheduledMms(
                scheduleUuid = publicUuid,
                conversationId = 99L,
                recipient = "+15550199999",
                body = "Public scheduled body",
                subject = "Public subject",
            )
            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

            val viewModel = buildViewModel(scheduleUuid = publicUuid, vaultAuth = vaultAuth)
            val state = viewModel.uiState.value

            assertEquals("+15550199999", state.recipients)
            assertEquals("Public scheduled body", state.body)
            assertEquals("Public subject", state.subject)
            assertEquals(1, state.scheduledMmsAttachments.size)
            assertEquals(publicUuid, state.editingScheduleUuid)
        }

    @Test
    fun unlockedVault_allowsVaultedScheduledMessageHydration() =
        runBlocking {
            val vaultedUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            insertScheduledMms(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipient = "+15550100123",
                body = "Unlocked vaulted body",
                subject = "Unlocked vaulted subject",
            )
            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            vaultAuth.unlockVaultWithBiometricSuccess()

            val viewModel = buildViewModel(scheduleUuid = vaultedUuid, vaultAuth = vaultAuth)
            val state = viewModel.uiState.value

            assertEquals("+15550100123", state.recipients)
            assertEquals("Unlocked vaulted body", state.body)
            assertEquals("Unlocked vaulted subject", state.subject)
            assertEquals(1, state.scheduledMmsAttachments.size)
            assertEquals(vaultedUuid, state.editingScheduleUuid)
        }

    @Test
    fun lockedVault_failsClosedWhenVaultMembershipMetadataIsCorrupted() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            insertScheduledMms(
                scheduleUuid = scheduleUuid,
                conversationId = 77L,
                recipient = "+15550107777",
                body = "Ambiguous message body",
                subject = "Ambiguous subject",
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "corrupted-not-json",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), VaultPreRegisteredContactsStore(db.appMetadataDao()))

            val viewModel = buildViewModel(scheduleUuid = scheduleUuid, vaultAuth = vaultAuth, resolver = resolver)
            val state = viewModel.uiState.value

            assertEquals("", state.recipients)
            assertEquals("", state.body)
            assertEquals("", state.subject)
            assertTrue(state.scheduledMmsAttachments.isEmpty())
            assertNull(state.editingScheduleUuid)
            assertEquals(
                ComposeUiText.Resource(R.string.compose_schedule_load_unavailable_error),
                state.statusText,
            )
        }

    private suspend fun insertScheduledMms(
        scheduleUuid: String,
        conversationId: Long,
        recipient: String,
        body: String,
        subject: String,
    ) {
        val now = System.currentTimeMillis()
        val message =
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = conversationId,
                recipientAddress = recipient,
                recipientDisplayName = "Recipient",
                bodyText = body,
                isMms = true,
                mmsSubject = subject,
                scheduledForEpochMillis = now + 3_600_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val attachment =
            ScheduledMessageAttachmentEntity(
                attachmentUuid = UUID.randomUUID().toString(),
                scheduleUuid = scheduleUuid,
                sortOrder = 0,
                contentType = "image/jpeg",
                displayName = "photo.jpg",
                relativeFilePath = "photo.tink",
                plaintextByteSize = 1024L,
                plaintextSha256 = "abc123",
                ciphertextSha256 = "def456",
                associatedData = "aad",
                createdAtEpochMillis = now,
            )
        db.scheduledMessageLedgerDao().insertScheduledMessageWithPartsAndAttachments(
            message = message,
            parts = emptyList(),
            attachments = listOf(attachment),
        )
    }

    private fun buildViewModel(
        scheduleUuid: String,
        vaultAuth: VaultAuthSessionManager,
        resolver: VaultMembershipResolver? = null,
    ): ComposeViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(mapOf(ComposeDestination::scheduleUuid.name to scheduleUuid)),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = createNoOpCustodyHandler(),
            scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            vaultMembershipResolver = resolver,
            vaultAuthSessionManager = vaultAuth,
        )
    }

    private fun createNoOpCustodyHandler(): OutboundSmsCustodyHandler {
        val gateway =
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
            }
        val notifications =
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
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return OutboundSmsCustodyHandler(context, gateway, notifications, inboxSorter)
    }
}
