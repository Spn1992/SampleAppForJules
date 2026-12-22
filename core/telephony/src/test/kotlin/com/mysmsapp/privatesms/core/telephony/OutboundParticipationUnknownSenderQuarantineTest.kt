package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutboundParticipationUnknownSenderQuarantineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    @Suppress("LongMethod")
    fun fullSnapshot_preservesOutboundStartedAndOutboundRepliedThreadsWhileQuarantiningInboundOnlyAndDrafts() =
        runTest {
            val smsRows =
                CopyOnWriteArrayList(
                    listOf(
                        // Thread 10: user sent outbound SMS to unsaved number
                        FakeSmsRow(
                            id = 1L,
                            threadId = 10L,
                            address = "+919999111001",
                            body = "Hey, are you free?",
                            dateMs = 1_700_000_010_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_SENT,
                        ),
                        // Thread 20: user sent earlier SMS, unsaved recipient later replied inbound
                        FakeSmsRow(
                            id = 2L,
                            threadId = 20L,
                            address = "+919999111002",
                            body = "Confirming appointment",
                            dateMs = 1_700_000_020_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_SENT,
                        ),
                        FakeSmsRow(
                            id = 3L,
                            threadId = 20L,
                            address = "+919999111002",
                            body = "Yes, see you at 5pm",
                            dateMs = 1_700_000_030_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        ),
                        // Thread 30: inbound-only unsolicited SMS from unsaved number
                        FakeSmsRow(
                            id = 4L,
                            threadId = 30L,
                            address = "+919999111003",
                            body = "Unsolicited loan offer",
                            dateMs = 1_700_000_040_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        ),
                        // Thread 40: inbound SMS + unsent draft (draft must NOT count as outbound participation)
                        FakeSmsRow(
                            id = 5L,
                            threadId = 40L,
                            address = "+919999111004",
                            body = "Who is this?",
                            dateMs = 1_700_000_050_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        ),
                        FakeSmsRow(
                            id = 6L,
                            threadId = 40L,
                            address = "+919999111004",
                            body = "Unsent draft reply",
                            dateMs = 1_700_000_060_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
                        ),
                    ),
                )
            registerFakeSmsProvider(smsRows)

            val summaryDao = InMemoryInboxThreadSummaryDao()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = alwaysAuthorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    contactsResolver = UnsavedOnlyContactsResolver,
                    preferenceReader =
                        TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    inboxThreadSummaryDao = summaryDao,
                )

            val visible = loader.loadThreadsReadOnly()
            assertEquals(
                setOf("+919999111001", "+919999111002"),
                visible.map { it.senderAddress }.toSet(),
            )

            val persistedByKey = summaryDao.getAll().associateBy { it.threadKey }
            assertEquals(true, persistedByKey["thread:10"]?.hasOutboundMessage)
            assertEquals(true, persistedByKey["thread:10"]?.latestMessageIsOutbound)
            assertEquals(true, persistedByKey["thread:20"]?.hasOutboundMessage)
            assertEquals(false, persistedByKey["thread:20"]?.latestMessageIsOutbound)
            assertEquals(false, persistedByKey["thread:30"]?.hasOutboundMessage)
            assertEquals(false, persistedByKey["thread:40"]?.hasOutboundMessage)
        }

    @Test
    @Suppress("LongMethod")
    fun incrementalSnapshot_unquarantinesThreadWhenUserRepliesAndKeepsVisibleOnSubsequentInboundReply() =
        runTest {
            val smsRows =
                CopyOnWriteArrayList(
                    listOf(
                        // Initially inbound-only unknown sender (quarantined)
                        FakeSmsRow(
                            id = 10L,
                            threadId = 100L,
                            address = "+919999222001",
                            body = "Hello from delivery driver",
                            dateMs = 1_700_000_100_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        ),
                        // Another inbound-only unknown sender that stays quarantined
                        FakeSmsRow(
                            id = 11L,
                            threadId = 101L,
                            address = "+919999222002",
                            body = "Random spam text",
                            dateMs = 1_700_000_101_000L,
                            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        ),
                    ),
                )
            registerFakeSmsProvider(smsRows)

            val summaryDao = InMemoryInboxThreadSummaryDao()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = alwaysAuthorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    contactsResolver = UnsavedOnlyContactsResolver,
                    preferenceReader =
                        TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    inboxThreadSummaryDao = summaryDao,
                )

            // Initial full snapshot quarantines both inbound-only unknown threads
            assertTrue(loader.loadThreadsReadOnly().isEmpty())

            // Incremental update 1: user sends a new outbound thread AND replies to thread 100
            smsRows +=
                FakeSmsRow(
                    id = 12L,
                    threadId = 100L,
                    address = "+919999222001",
                    body = "Please leave it at the gate",
                    dateMs = 1_700_000_200_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_SENT,
                )
            smsRows +=
                FakeSmsRow(
                    id = 13L,
                    threadId = 102L,
                    address = "+919999222003",
                    body = "Starting a brand new chat",
                    dateMs = 1_700_000_210_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_SENT,
                )

            val afterOutbound = loader.loadThreadsReadOnly()
            assertEquals(
                setOf("+919999222001", "+919999222003"),
                afterOutbound.map { it.senderAddress }.toSet(),
            )

            // Incremental update 2: both unsaved recipients reply inbound; threads MUST remain visible
            smsRows +=
                FakeSmsRow(
                    id = 14L,
                    threadId = 100L,
                    address = "+919999222001",
                    body = "Dropped off at the gate",
                    dateMs = 1_700_000_300_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            smsRows +=
                FakeSmsRow(
                    id = 15L,
                    threadId = 102L,
                    address = "+919999222003",
                    body = "Got it, thanks!",
                    dateMs = 1_700_000_310_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )

            val afterReplies = loader.loadThreadsReadOnly()
            assertEquals(
                setOf("+919999222001", "+919999222003"),
                afterReplies.map { it.senderAddress }.toSet(),
            )
            assertFalse(afterReplies.any { it.senderAddress == "+919999222002" })
        }

    @Test
    fun hydratedPreMigrationOutboundSummary_staysVisibleAcrossIncrementalInboundReply() =
        runTest {
            val smsRows = CopyOnWriteArrayList<FakeSmsRow>()
            registerFakeSmsProvider(smsRows)

            val summaryDao = InMemoryInboxThreadSummaryDao()
            summaryDao.upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:200",
                        threadId = 200L,
                        latestMessageRowId = 50L,
                        latestMessageIsMms = false,
                        senderAddress = "+919999333001",
                        snippet = "Legacy outbound message before v36",
                        timestampEpochMs = 1_700_000_050_000L,
                        latestMessageIsRead = true,
                        subId = 1,
                        mmsDownloadState = "NOT_APPLICABLE",
                        unreadCount = 0,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = 1_700_000_050_000L,
                        latestMessageIsOutbound = true,
                        hasOutboundMessage = null,
                    ),
                ),
            )

            val watermarkStore =
                InMemoryTelephonySyncWatermarkStore(
                    initialSmsId = 50L,
                    initialBaselineHydrationCompleted = true,
                )
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = alwaysAuthorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    watermarkStore = watermarkStore,
                    contactsResolver = UnsavedOnlyContactsResolver,
                    preferenceReader =
                        TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    inboxThreadSummaryDao = summaryDao,
                )

            // Hydrated legacy row with latestMessageIsOutbound = true and hasOutboundMessage = null is visible
            val hydrated = loader.loadThreadsReadOnly()
            assertEquals(listOf("+919999333001"), hydrated.map { it.senderAddress })

            // Recipient sends an inbound reply; restored outbound participation keeps the thread visible
            smsRows +=
                FakeSmsRow(
                    id = 51L,
                    threadId = 200L,
                    address = "+919999333001",
                    body = "Replying to your message",
                    dateMs = 1_700_000_060_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            val afterReply = loader.loadThreadsReadOnly()
            assertEquals(listOf("+919999333001"), afterReply.map { it.senderAddress })
            assertEquals(true, summaryDao.getAll().single { it.threadKey == "thread:200" }.hasOutboundMessage)
        }

    private fun alwaysAuthorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore = CompletedOnboardingStore,
            smsRoleController = HeldSmsRoleController,
        )

    private object CompletedOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

        override val completionState = state.asStateFlow()

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override fun isOnboardingCompletedSync(): Boolean = true

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private object HeldSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private object UnsavedOnlyContactsResolver : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = true

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private class InMemoryInboxThreadSummaryDao : InboxThreadSummaryDao {
        private val rows = LinkedHashMap<String, InboxThreadSummaryEntity>()

        override suspend fun getAll(): List<InboxThreadSummaryEntity> = rows.values.sortedByDescending { it.timestampEpochMs }

        override suspend fun countAll(): Int = rows.size

        override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) {
            for (summary in summaries) {
                rows[summary.threadKey] = summary
            }
        }

        override suspend fun updateUnreadCount(
            threadKey: String,
            unreadCount: Int,
            updatedAtEpochMs: Long,
        ) {
            val existing = rows[threadKey] ?: return
            rows[threadKey] =
                existing.copy(
                    unreadCount = unreadCount,
                    latestMessageIsRead = if (unreadCount == 0) true else existing.latestMessageIsRead,
                    updatedAtEpochMs = updatedAtEpochMs,
                )
        }

        override suspend fun clearAll() {
            rows.clear()
        }
    }

    private data class FakeSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val dateMs: Long,
        val type: Int,
    )

    private fun registerFakeSmsProvider(rows: List<FakeSmsRow>) {
        val provider =
            object : ContentProvider() {
                override fun onCreate(): Boolean = true

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols =
                        arrayOf(
                            Telephony.Sms._ID,
                            Telephony.Sms.THREAD_ID,
                            Telephony.Sms.ADDRESS,
                            Telephony.Sms.BODY,
                            Telephony.Sms.DATE,
                            Telephony.Sms.READ,
                            Telephony.Sms.TYPE,
                        )
                    val cursor = MatrixCursor(cols)
                    if (uri.toString().startsWith(Telephony.Sms.CONTENT_URI.toString())) {
                        for (row in rows) {
                            cursor.addRow(
                                arrayOf<Any>(
                                    row.id,
                                    row.threadId,
                                    row.address,
                                    row.body,
                                    row.dateMs,
                                    1,
                                    row.type,
                                ),
                            )
                        }
                    }
                    return cursor
                }

                override fun getType(uri: Uri): String? = null

                override fun insert(
                    uri: Uri,
                    values: ContentValues?,
                ): Uri? = null

                override fun delete(
                    uri: Uri,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int = 0

                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int = 0
            }
        ShadowContentResolver.registerProviderInternal("sms", provider)
    }
}
