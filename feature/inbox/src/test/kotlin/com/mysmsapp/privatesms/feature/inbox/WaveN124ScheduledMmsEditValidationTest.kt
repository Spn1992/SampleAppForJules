package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN124ScheduledMmsEditValidationTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun onEditScheduledMessage_allowsEmptyBodyWhenScheduledMmsHasAttachments() =
        runBlocking {
            val now = 1_750_000_000_000L
            val uuid = "11111111-1111-4111-8111-111111111111"
            val entity =
                buildScheduledEntity(
                    uuid = uuid,
                    bodyText = "",
                    scheduledFor = now + 3_600_000L,
                    isMms = true,
                    attachmentCount = 1,
                )
            database.scheduledMessageLedgerDao().upsertMessage(entity)

            val capturedUpdates = mutableListOf<Pair<String, String>>()
            val vm =
                createViewModel { scheduleUuid, scheduledFor, bodyText, nowEpoch ->
                    capturedUpdates += scheduleUuid to bodyText
                    ScheduledMessageWithParts(
                        message =
                            entity.copy(
                                scheduleUuid = scheduleUuid,
                                bodyText = bodyText,
                                scheduledForEpochMillis = scheduledFor,
                                updatedAtEpochMillis = nowEpoch,
                            ),
                        parts = emptyList(),
                    )
                }

            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, vm.uiState.value.pendingScheduledMessages.size)

            vm.onEditScheduledMessage(
                scheduleUuid = uuid,
                updatedBody = "   ",
                updatedEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(listOf(uuid to ""), capturedUpdates)
            assertNull(vm.uiState.value.mmsStatusMessage)
            assertNotNull(vm.uiState.value.actionFeedbackMessage)
            assertTrue(
                vm.uiState.value.actionFeedbackMessage!!
                    .contains("Scheduled message updated"),
            )
        }

    private fun buildScheduledEntity(
        uuid: String,
        bodyText: String,
        scheduledFor: Long,
        isMms: Boolean,
        attachmentCount: Int = 0,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = uuid,
            conversationId = 10L,
            recipientAddress = "+919820144120",
            recipientDisplayName = "Aarav",
            bodyText = bodyText,
            scheduledForEpochMillis = scheduledFor,
            exactAlarmGranted = true,
            state = ScheduledMessageState.SCHEDULED.name,
            attemptCount = 0,
            createdAtEpochMillis = scheduledFor - 3_600_000L,
            updatedAtEpochMillis = scheduledFor - 3_600_000L,
            isMms = isMms,
            attachmentCount = attachmentCount,
        )

    @Test
    fun onEditScheduledMessage_allowsEmptyBodyWhenScheduledMmsHasSubject() =
        runBlocking {
            val now = 1_750_000_000_000L
            val uuid = "22222222-2222-4222-8222-222222222222"
            database.scheduledMessageLedgerDao().upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = uuid,
                    conversationId = 10L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Aarav",
                    bodyText = "Initial caption",
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isMms = true,
                    mmsSubject = "Weekend Plan",
                    attachmentCount = 0,
                ),
            )

            val capturedUpdates = mutableListOf<Pair<String, String>>()
            val vm =
                createViewModel { scheduleUuid, scheduledFor, bodyText, nowEpoch ->
                    capturedUpdates += scheduleUuid to bodyText
                    ScheduledMessageWithParts(
                        message =
                            ScheduledMessageEntity(
                                scheduleUuid = scheduleUuid,
                                conversationId = 10L,
                                recipientAddress = "+919820144120",
                                recipientDisplayName = "Aarav",
                                bodyText = bodyText,
                                scheduledForEpochMillis = scheduledFor,
                                exactAlarmGranted = true,
                                state = ScheduledMessageState.SCHEDULED.name,
                                attemptCount = 0,
                                createdAtEpochMillis = nowEpoch,
                                updatedAtEpochMillis = nowEpoch,
                                isMms = true,
                                mmsSubject = "Weekend Plan",
                                attachmentCount = 0,
                            ),
                        parts = emptyList(),
                    )
                }

            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            shadowOf(Looper.getMainLooper()).idle()

            vm.onEditScheduledMessage(
                scheduleUuid = uuid,
                updatedBody = "",
                updatedEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(listOf(uuid to ""), capturedUpdates)
            assertNull(vm.uiState.value.mmsStatusMessage)
            assertNotNull(vm.uiState.value.actionFeedbackMessage)
        }

    @Test
    fun onEditScheduledMessage_postsVisibleErrorForPlainSmsWithEmptyBody() =
        runBlocking {
            val now = 1_750_000_000_000L
            val uuid = "33333333-3333-4333-8333-333333333333"
            database.scheduledMessageLedgerDao().upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = uuid,
                    conversationId = 10L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Aarav",
                    bodyText = "Plain SMS body",
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isMms = false,
                    mmsSubject = null,
                    attachmentCount = 0,
                ),
            )

            var updateInvocations = 0
            val vm =
                createViewModel { _, _, _, _ ->
                    updateInvocations += 1
                    null
                }

            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            shadowOf(Looper.getMainLooper()).idle()

            vm.onEditScheduledMessage(
                scheduleUuid = uuid,
                updatedBody = "   ",
                updatedEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, updateInvocations)
            assertEquals(
                context.getString(R.string.inbox_inline_scheduled_edit_empty_error),
                vm.uiState.value.mmsStatusMessage,
            )
            assertNull(vm.uiState.value.actionFeedbackMessage)
        }

    private fun createViewModel(
        updateScheduledMessageAction: suspend (String, Long, String, Long) -> ScheduledMessageWithParts?,
    ): LiveConversationViewModel {
        val outboundHandler =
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
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined),
            offlinePassbookRepository = OfflinePassbookRepository(database.passbookDao()),
            telephonyThreadRepository = FakeThreadRepo(),
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            appMetadataDao = database.appMetadataDao(),
            scheduledMessageLedgerDao = database.scheduledMessageLedgerDao(),
            appContext = context,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            updateScheduledMessageAction = updateScheduledMessageAction,
        )
    }

    private class FakeThreadRepo : TelephonyThreadRepository {
        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = emptyList()

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = emptyList(), hasMoreOlder = false)

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = 0,
                maxSmsId = 0L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun resolveThreadId(address: String): Long = 10L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }
}
