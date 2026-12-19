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
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationScheduledEditTransliterationTest {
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
    fun `onEditScheduledMessage transliterates body when simpleCharactersEnabled is true and preserves raw when false`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val uuid = "66666666-6666-4666-8666-666666666666"
            val capturedBodies = mutableListOf<String>()

            val vm =
                createViewModel { scheduleUuid, scheduledFor, bodyText, nowEpoch ->
                    capturedBodies += bodyText
                    ScheduledMessageWithParts(
                        message =
                            ScheduledMessageEntity(
                                scheduleUuid = scheduleUuid,
                                conversationId = 10L,
                                recipientAddress = "+919820144120",
                                recipientDisplayName = "Aarav",
                                bodyText = bodyText,
                                subId = 1,
                                simLabel = "SIM 1",
                                scheduledForEpochMillis = scheduledFor,
                                exactAlarmGranted = true,
                                state = ScheduledMessageState.SCHEDULED.name,
                                attemptCount = 0,
                                createdAtEpochMillis = nowEpoch,
                                updatedAtEpochMillis = nowEpoch,
                            ),
                        parts = emptyList(),
                    )
                }

            val rawBody = "A".repeat(66) + "😊…"

            vm.setSimpleCharactersEnabled(true)
            vm.onEditScheduledMessage(
                scheduleUuid = uuid,
                updatedBody = rawBody,
                updatedEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )
            shadowOf(Looper.getMainLooper()).idle()

            val expectedTransliterated = "A".repeat(66) + "😊..."
            assertEquals(1, capturedBodies.size)
            assertEquals(expectedTransliterated, capturedBodies[0])
            val slices = SmsSegmentSplitter.split(capturedBodies[0])
            assertEquals(2, slices.size)
            assertTrue(slices.all { it.text.length <= 67 })

            vm.setSimpleCharactersEnabled(false)
            vm.onEditScheduledMessage(
                scheduleUuid = uuid,
                updatedBody = rawBody,
                updatedEpochMillis = now + 10_800_000L,
                nowEpochMillis = now,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(2, capturedBodies.size)
            assertEquals(rawBody, capturedBodies[1])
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
