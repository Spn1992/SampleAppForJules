package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class LiveConversationDraftAndStarTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundSmsCustodyHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundSmsCustodyHandler =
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
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `persists reply draft via telephony provider when SMS role held and restores on re-bind`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val roleController = fakeRoleController(held = true)

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            val uiStateBeforeTyping = vm1.uiState.value
            vm1.onReplyDraftChanged("I will call you back in 10 mins")

            assertEquals("I will call you back in 10 mins", fakeTelephonyRepo.draftsByThread[42L])
            assertEquals("I will call you back in 10 mins", vm1.replyDraftState.value.draft)
            assertTrue(vm1.replyDraftState.value.isDraftSaved)
            assertEquals(uiStateBeforeTyping, vm1.uiState.value)

            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertEquals("I will call you back in 10 mins", vm2.replyDraftState.value.draft)
            assertTrue(vm2.replyDraftState.value.isDraftSaved)
            assertEquals("I will call you back in 10 mins", vm2.uiState.value.replyDraft)
            assertTrue(vm2.uiState.value.isDraftSaved)
        }

    @Test
    fun `falls back to AppMetadataDao for reply draft when SMS role is not held`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val roleController = fakeRoleController(held = false)

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 55L)
            vm1.onReplyDraftChanged("Draft saved without default SMS role")

            assertNull(fakeTelephonyRepo.draftsByThread[55L])
            val expectedKey = LiveConversationViewModel.replyDraftMetadataKey(55L, "+919820144120")!!
            assertEquals(
                "Draft saved without default SMS role",
                db.appMetadataDao().getByKey(expectedKey)?.metadataValue,
            )

            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 55L)
            assertEquals("Draft saved without default SMS role", vm2.uiState.value.replyDraft)
            assertTrue(vm2.uiState.value.isDraftSaved)
        }

    @Test
    fun `toggleStarMessage persists starred message IDs in Room across ViewModel instances`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val roleController = fakeRoleController(held = true)

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.toggleStarMessage("sms:101")
            assertTrue(db.starredMessageDao().isStarred("sms:101"))

            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertTrue("sms:101" in vm2.uiState.value.starredMessageIds)

            vm2.toggleStarMessage("sms:101")
            assertFalse(db.starredMessageDao().isStarred("sms:101"))
        }

    @Test
    fun `batch unstar and undo-star call StarredMessageDao unstarAll instead of per-message unstar`() =
        runBlocking {
            val records =
                listOf(
                    ThreadSmsRecord(101L, 42L, "+919820144120", "Message 1", 1_765_000_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                    ThreadSmsRecord(102L, 42L, "+919820144120", "Message 2", 1_765_000_002_000L, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                    ThreadSmsRecord(103L, 42L, "+919820144120", "Message 3", 1_765_000_003_000L, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                )
            val repo = MultiThreadTelephonyRepository(mapOf(42L to records))
            val countingStarDao = CountingStarredMessageDao(db.starredMessageDao())
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = countingStarDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)

            // Batch star 3 messages
            vm.toggleMessageSelection("sms:101")
            vm.toggleMessageSelection("sms:102")
            vm.toggleMessageSelection("sms:103")
            vm.batchToggleStarSelectedMessages()
            assertEquals(setOf("sms:101", "sms:102", "sms:103"), db.starredMessageDao().getStarredMessageIds().toSet())

            // Undo batch star -> must call unstarAll once and never per-message unstar
            vm.undoLastAction()
            assertEquals(0, countingStarDao.singleUnstarCalls)
            assertEquals(1, countingStarDao.batchUnstarAllCalls)
            assertTrue(db.starredMessageDao().getStarredMessageIds().isEmpty())

            // Batch star again, then batch unstar -> must call unstarAll once and never per-message unstar
            vm.toggleMessageSelection("sms:101")
            vm.toggleMessageSelection("sms:102")
            vm.toggleMessageSelection("sms:103")
            vm.batchToggleStarSelectedMessages()
            countingStarDao.resetCounts()

            vm.toggleMessageSelection("sms:101")
            vm.toggleMessageSelection("sms:102")
            vm.toggleMessageSelection("sms:103")
            vm.batchToggleStarSelectedMessages()
            assertEquals(0, countingStarDao.singleUnstarCalls)
            assertEquals(1, countingStarDao.batchUnstarAllCalls)
            assertTrue(db.starredMessageDao().getStarredMessageIds().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `reportNotSpam persists trusted sender, deletes block rules, writes non-spam overrides, refreshes audit, and survives reload`() =
        runBlocking {
            val now = 1_765_500_000_000L
            val sender = "+919820144120"
            val spamRecords =
                listOf(
                    ThreadSmsRecord(
                        providerId = 201L,
                        threadId = 77L,
                        address = sender,
                        body = "URGENT: Your bank account KYC will be suspended today! Click http://bit.ly/fake-kyc immediately.",
                        timestampEpochMs = now - 2_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                    ThreadSmsRecord(
                        providerId = 202L,
                        threadId = 77L,
                        address = sender,
                        body = "Win free Rs 50,000 prize now! Verify PAN at http://bit.ly/claim-prize",
                        timestampEpochMs = now - 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                )
            db.blockRuleDao().upsertRules(
                listOf(
                    BlockRuleEntity("blk-sender", BlockRuleType.SENDER.name, sender, sender, now, now),
                    BlockRuleEntity("blk-number", "NUMBER", sender, "9820144120", now, now),
                ),
            )
            val repo = MultiThreadTelephonyRepository(mapOf(77L to spamRecords))

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    blockRuleDao = db.blockRuleDao(),
                    trustedSenderDao = db.trustedSenderDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.bindConversation(senderAddress = sender, threadId = 77L)
            vm1.reportNotSpam()

            assertFalse(vm1.uiState.value.isSpamThread)
            assertTrue(vm1.uiState.value.isMarkedNotSpam)
            assertTrue(db.trustedSenderDao().getAll().isNotEmpty())
            assertTrue(db.blockRuleDao().getAllRules().isEmpty())
            val nonSpamIds = db.singleMessageOverrideDao().getNonSpamMessageIds().toSet()
            assertTrue("sms:201" in nonSpamIds)
            assertTrue("sms:202" in nonSpamIds)
            assertTrue(db.classificationAuditDao().getByMessageId("sms:201")?.category != SmsCategory.SPAM.name)
            assertTrue(db.classificationAuditDao().getByMessageId("sms:202")?.category != SmsCategory.SPAM.name)

            // Reopen thread in a fresh ViewModel -> rescued state must persist across reload
            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    blockRuleDao = db.blockRuleDao(),
                    trustedSenderDao = db.trustedSenderDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = sender, threadId = 77L)
            assertFalse(vm2.uiState.value.isSpamThread)
            assertTrue(vm2.uiState.value.isMarkedNotSpam)
        }

    @Test
    fun `reportNotSpam in multi-select mode persists non-spam overrides for selected messages`() =
        runBlocking {
            val now = 1_765_500_000_000L
            val sender = "+919811100022"
            val records =
                listOf(
                    ThreadSmsRecord(301L, 88L, sender, "Regular chat message", now - 2_000L, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                    ThreadSmsRecord(302L, 88L, sender, "Another message", now - 1_000L, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                )
            val repo = MultiThreadTelephonyRepository(mapOf(88L to records))
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    blockRuleDao = db.blockRuleDao(),
                    trustedSenderDao = db.trustedSenderDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm.bindConversation(senderAddress = sender, threadId = 88L)
            vm.toggleMessageSelection("sms:302")
            vm.reportNotSpam()

            val nonSpamIds = db.singleMessageOverrideDao().getNonSpamMessageIds().toSet()
            assertTrue("sms:302" in nonSpamIds)
            assertFalse("sms:301" in nonSpamIds)
        }

    @Test
    fun `reportNotSpam unblocks rescued numeric sender in Android system blocklist only when sync enabled and uncovered`() =
        runBlocking {
            val now = 1_765_500_000_000L
            val numericSender = "+919820144120"
            val alphaSender = "VM-PROMO-P"
            val unblockedInSystem = mutableListOf<String>()
            val syncCoordinator = createRecordingSystemBlocklistCoordinator(unblockedInSystem)
            val repo =
                MultiThreadTelephonyRepository(
                    mapOf(
                        77L to
                            listOf(
                                ThreadSmsRecord(201L, 77L, numericSender, "Spam body", now, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                            ),
                        78L to
                            listOf(
                                ThreadSmsRecord(202L, 78L, alphaSender, "Promo body", now, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, true),
                            ),
                    ),
                )

            // Sync disabled -> no Android unblock call
            val vm = createRescueViewModel(repo = repo, syncCoordinator = syncCoordinator)
            vm.bindConversation(senderAddress = numericSender, threadId = 77L)
            vm.reportNotSpam()
            assertTrue(unblockedInSystem.isEmpty())

            // Sync enabled -> numeric sender unblocked in Android, alphanumeric sender skipped
            syncCoordinator.setSyncEnabled(true)
            db.blockRuleDao().upsertRule(
                BlockRuleEntity("blk-sender", BlockRuleType.SENDER.name, numericSender, numericSender, now, now),
            )
            vm.bindConversation(senderAddress = numericSender, threadId = 77L)
            vm.reportNotSpam()
            assertEquals(listOf(numericSender), unblockedInSystem)
            assertTrue(db.blockRuleDao().getAllRules().isEmpty())

            vm.bindConversation(senderAddress = alphaSender, threadId = 78L)
            vm.reportNotSpam()
            assertEquals(listOf(numericSender), unblockedInSystem)
        }

    private fun createRecordingSystemBlocklistCoordinator(unblockedSink: MutableList<String>): SystemBlocklistSyncCoordinator {
        val fakeProvider =
            object : SystemBlockedNumbersProvider {
                override fun isAvailable(): Boolean = true

                override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

                override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult = SystemBlocklistReadResult.Success(emptyList())

                override suspend fun blockNumber(number: String): SystemBlocklistWriteResult = SystemBlocklistWriteResult.Applied

                override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
                    unblockedSink.add(number)
                    return SystemBlocklistWriteResult.Applied
                }
            }
        return SystemBlocklistSyncCoordinator(
            systemBlockedNumbersProvider = fakeProvider,
            appMetadataDao = db.appMetadataDao(),
            blockRuleDao = db.blockRuleDao(),
        )
    }

    private fun createRescueViewModel(
        repo: TelephonyThreadRepository,
        syncCoordinator: SystemBlocklistSyncCoordinator,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            smsRoleController = fakeRoleController(held = true),
            appMetadataDao = db.appMetadataDao(),
            starredMessageDao = db.starredMessageDao(),
            blockRuleDao = db.blockRuleDao(),
            trustedSenderDao = db.trustedSenderDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            systemBlocklistSyncCoordinator = syncCoordinator,
        )

    @Test
    fun `bindConversation displays zero messages when TelephonyProvider is empty even if Passbook has rows`() =
        runBlocking {
            val sender = "AX-HDFCBK-S"
            offlinePassbookRepository.upsertSmsMessages(
                listOf(
                    com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                        smsId = "sms:9001",
                        senderAddress = sender,
                        body = "CONFIDENTIAL VAULTED BANK ALERT CANARY-9001",
                        timestampEpochMillis = 1_763_100_000_000L,
                        category = "TRANSACTIONS",
                    ),
                ),
            )

            val emptyTelephonyRepo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = emptyList()

                    override suspend fun resolveThreadId(address: String): Long? = null

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = emptyTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = sender, threadId = 900L)

            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )
        }

    @Test
    fun `switching conversations isolates SIM selection and persists per-thread manual choice`() =
        runBlocking {
            val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio", isDefaultSms = true)
            val sim2 =
                ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "Airtel", isDefaultSms = false)
            val simProvider = MutableActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSubId = 11)
            val multiThreadRepo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(
                            100L to listOf(testSmsRecord(1L, 100L, "+919820144100", subId = 22)),
                            200L to listOf(testSmsRecord(2L, 200L, "+919820144200", subId = 11)),
                            300L to
                                listOf(
                                    testSmsRecord(
                                        3L,
                                        300L,
                                        "+919820144300",
                                        subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                                    ),
                                ),
                        ),
                )

            val vm1 = createSimTestViewModel(multiThreadRepo, simProvider)

            // Thread 100 derives SIM 2 (subId 22) from its latest active message
            vm1.bindConversation(senderAddress = "+919820144100", threadId = 100L)
            assertEquals(22, vm1.uiState.value.selectedSubscriptionId)

            // Switching to Thread 200 resets SIM 2 and derives Thread 200's SIM 1 (subId 11)
            vm1.bindConversation(senderAddress = "+919820144200", threadId = 200L)
            assertEquals(11, vm1.uiState.value.selectedSubscriptionId)

            // User manually chooses SIM 2 for Thread 200 -> persisted in AppMetadataDao
            vm1.onSelectSim(22)
            assertEquals(22, vm1.uiState.value.selectedSubscriptionId)
            val thread200Key = LiveConversationViewModel.threadSimMetadataKey(200L, "+919820144200")!!
            assertEquals("22", db.appMetadataDao().getByKey(thread200Key)?.metadataValue)

            // Switching to Thread 300 (no active message subId) does NOT leak Thread 200's manual choice
            vm1.bindConversation(senderAddress = "+919820144300", threadId = 300L)
            assertEquals(11, vm1.uiState.value.selectedSubscriptionId)

            // Re-binding Thread 200 on a fresh ViewModel restores persisted SIM 2 over message history SIM 1
            val vm2 = createSimTestViewModel(multiThreadRepo, simProvider)
            vm2.bindConversation(senderAddress = "+919820144200", threadId = 200L)
            assertEquals(22, vm2.uiState.value.selectedSubscriptionId)
        }

    @Test
    fun `removed SIM and denied READ_PHONE_STATE fall back safely`() =
        runBlocking {
            val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio", isDefaultSms = true)
            val sim2 =
                ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "Airtel", isDefaultSms = false)
            val simProvider = MutableActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSubId = 11)

            // Persist a removed SIM (subId = 99) for thread 400
            val removedKey = LiveConversationViewModel.threadSimMetadataKey(400L, "+919820144400")!!
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = removedKey,
                    metadataValue = "99",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            val repo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(400L to listOf(testSmsRecord(4L, 400L, "+919820144400", subId = 99))),
                )

            val vm = createSimTestViewModel(repo, simProvider)

            // Removed persisted + history subId falls back to default SMS SIM (11)
            vm.bindConversation(senderAddress = "+919820144400", threadId = 400L)
            assertEquals(11, vm.uiState.value.selectedSubscriptionId)

            // Manually select SIM 2 (22), then physically remove SIM 2 and refresh -> falls back to SIM 1 (11)
            vm.onSelectSim(22)
            assertEquals(22, vm.uiState.value.selectedSubscriptionId)
            simProvider.sims = listOf(sim1)
            vm.refreshSimAndRoleState()
            assertEquals(11, vm.uiState.value.selectedSubscriptionId)

            // Denied READ_PHONE_STATE permission -> INVALID_SUBSCRIPTION_ID
            simProvider.hasPermission = false
            vm.refreshSimAndRoleState()
            assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, vm.uiState.value.selectedSubscriptionId)
            assertTrue(
                vm.uiState.value.availableSims
                    .isEmpty(),
            )
        }

    @Test
    fun `refreshSimAndRoleState after thread load derives thread SIM and updates outbound and MMS slot labels`() =
        runBlocking {
            val simProvider = MutableActiveSimProvider(hasPermission = false, sims = emptyList(), defaultSubId = 7)
            val repo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(
                            500L to
                                listOf(
                                    testSmsRecord(51L, 500L, "+919820144500", subId = 12, smsType = Telephony.Sms.MESSAGE_TYPE_SENT),
                                    testMmsRecord(52L, 500L, "+919820144500", subId = 12),
                                ),
                        ),
                )

            val vm = createSimTestViewModel(repo, simProvider)

            // Thread loads while READ_PHONE_STATE is not yet granted -> no modulo-2 slot guessing for subId 12
            vm.bindConversation(senderAddress = "+919820144500", threadId = 500L)
            val beforeSimLoad = vm.uiState.value
            assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, beforeSimLoad.selectedSubscriptionId)
            assertNull(beforeSimLoad.outboundMetaByMessageId["sms:51"]?.simLabel)
            assertNull(beforeSimLoad.mmsMetaByMessageId["mms:52"]?.simLabel)

            // Now active SIMs load where subId 12 is actually slot 1 (simSlotIndex = 0) and subId 7 is default slot 2
            simProvider.hasPermission = true
            simProvider.sims =
                listOf(
                    ActiveSimSlot(12, 0, "Jio", "Jio", isDefaultSms = false),
                    ActiveSimSlot(7, 1, "Airtel", "Airtel", isDefaultSms = true),
                )
            vm.refreshSimAndRoleState()

            // Derives subId 12 from thread history (not default subId 7) and updates both outbound & MMS labels to "SIM 1"
            val afterSimLoad = vm.uiState.value
            assertEquals(12, afterSimLoad.selectedSubscriptionId)
            assertEquals("SIM 1", afterSimLoad.outboundMetaByMessageId["sms:51"]?.simLabel)
            assertEquals("SIM 1", afterSimLoad.mmsMetaByMessageId["mms:52"]?.simLabel)
        }

    @Test
    fun `onSendReply preserves reply draft and surfaces failure message when send fails`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val failingHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway =
                        object : SmsTransportGateway {
                            override fun sendTextSms(
                                subId: Int,
                                destinationAddress: String,
                                body: String,
                                sentIntent: PendingIntent?,
                            ) {
                                error("Carrier transport offline")
                            }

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

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = failingHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            val draftText = "Please keep this draft if sending fails"
            vm.onReplyDraftChanged(draftText)

            vm.onSendReply()

            assertEquals(draftText, vm.replyDraftState.value.draft)
            assertTrue(vm.replyDraftState.value.isDraftSaved)
            assertEquals(draftText, fakeTelephonyRepo.draftsByThread[42L])
            val errorBanner = vm.uiState.value.mmsStatusMessage
            assertTrue(
                "Expected clear send failure feedback, got: $errorBanner",
                errorBanner != null && errorBanner.contains("draft was preserved", ignoreCase = true),
            )
            assertFalse(vm.uiState.value.isSendingReply)
        }

    @Test
    fun `onSendReply clears reply draft and persisted draft when send succeeds`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            vm.onReplyDraftChanged("Confirmed, see you at 5 PM")
            assertEquals("Confirmed, see you at 5 PM", fakeTelephonyRepo.draftsByThread[42L])

            vm.onSendReply()

            assertEquals("", vm.replyDraftState.value.draft)
            assertEquals("", vm.uiState.value.replyDraft)
            assertFalse(vm.replyDraftState.value.isDraftSaved)
            assertNull(fakeTelephonyRepo.draftsByThread[42L])
            assertNull(vm.uiState.value.mmsStatusMessage)
            assertFalse(vm.uiState.value.isSendingReply)
        }

    @Test
    fun `observeStarredMessages scopes to active thread and ignores stars in unrelated threads`() =
        runBlocking {
            val now = 1_765_600_000_000L
            db.starredMessageDao().starAll(
                listOf(
                    StarredMessageEntity("sms:101", now + 1),
                    StarredMessageEntity("sms:901", now + 2),
                ),
            )
            val repo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(
                            42L to
                                listOf(
                                    testSmsRecord(101L, 42L, "+919820144120", subId = 1),
                                    testSmsRecord(102L, 42L, "+919820144120", subId = 1),
                                ),
                            99L to
                                listOf(
                                    testSmsRecord(901L, 99L, "+919820144999", subId = 1),
                                    testSmsRecord(902L, 99L, "+919820144999", subId = 1),
                                ),
                        ),
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertEquals(setOf("sms:101"), vm.uiState.value.starredMessageIds)

            val uiEmissions = mutableListOf<ConversationMoveUiState>()
            val collectJob =
                launch(Dispatchers.Unconfined) {
                    vm.uiState.collect { uiEmissions += it }
                }
            val emissionsAfterBind = uiEmissions.size

            // Starring and unstarring in another thread must NOT emit a new UI state
            db.starredMessageDao().star(StarredMessageEntity("sms:902", now + 3))
            db.starredMessageDao().unstar("sms:901")
            assertEquals(emissionsAfterBind, uiEmissions.size)
            assertEquals(setOf("sms:101"), vm.uiState.value.starredMessageIds)

            // Starring in the active thread DOES update starredMessageIds
            db.starredMessageDao().star(StarredMessageEntity("sms:102", now + 4))
            assertEquals(setOf("sms:101", "sms:102"), vm.uiState.value.starredMessageIds)
            assertTrue(uiEmissions.size > emissionsAfterBind)
            collectJob.cancel()
        }

    @Test
    fun `loading older pages expands scoped starred observation to newly loaded messages`() =
        runBlocking {
            val now = 1_765_600_000_000L
            db.starredMessageDao().star(StarredMessageEntity("sms:101", now))
            val repo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(
                            42L to
                                listOf(
                                    testSmsRecord(101L, 42L, "+919820144120", subId = 1),
                                    testSmsRecord(102L, 42L, "+919820144120", subId = 1),
                                    testSmsRecord(103L, 42L, "+919820144120", subId = 1),
                                ),
                        ),
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    initialPageSize = 2,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)
            assertTrue(
                vm.uiState.value.starredMessageIds
                    .isEmpty(),
            )

            vm.loadOlderMessages()
            assertFalse(vm.uiState.value.hasMoreOlderMessages)
            assertEquals(setOf("sms:101"), vm.uiState.value.starredMessageIds)
        }

    @Test
    fun `switching threads resets starredMessageIds and drops stale emissions via bindGeneration guard`() =
        runBlocking {
            val thread1Flow = MutableSharedFlow<Set<String>>(replay = 1)
            val thread2Flow = MutableSharedFlow<Set<String>>(replay = 1)
            val controlledDao =
                ControlledStarredMessageDao(
                    delegate = db.starredMessageDao(),
                    flowsByFirstId =
                        mapOf(
                            "sms:101" to thread1Flow,
                            "sms:201" to thread2Flow,
                        ),
                )
            val repo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(
                            10L to listOf(testSmsRecord(101L, 10L, "+919820144110", subId = 1)),
                            20L to listOf(testSmsRecord(201L, 20L, "+919820144120", subId = 1)),
                        ),
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = controlledDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919820144110", threadId = 10L)
            thread1Flow.emit(setOf("sms:101"))
            assertEquals(setOf("sms:101"), vm.uiState.value.starredMessageIds)

            // Switch to thread 20 before thread2Flow emits -> starredMessageIds must be cleared immediately
            vm.bindConversation(senderAddress = "+919820144120", threadId = 20L)
            assertTrue(
                vm.uiState.value.starredMessageIds
                    .isEmpty(),
            )

            // Stale emission on thread 1's flow must NOT overwrite thread 2's state
            thread1Flow.emit(setOf("sms:101"))
            assertTrue(
                vm.uiState.value.starredMessageIds
                    .isEmpty(),
            )

            // Active thread 2 emission updates state
            thread2Flow.emit(setOf("sms:201"))
            assertEquals(setOf("sms:201"), vm.uiState.value.starredMessageIds)
        }

    @Test
    fun `loadUncachedThreadGallery resolves older unpaged starred IDs via getStarredMessageIdsFor`() =
        runBlocking {
            val now = 1_765_600_000_000L
            db.starredMessageDao().starAll(
                listOf(
                    StarredMessageEntity("sms:101", now + 1),
                    StarredMessageEntity("sms:103", now + 2),
                ),
            )
            val repo =
                MultiThreadTelephonyRepository(
                    recordsByThread =
                        mapOf(
                            42L to
                                listOf(
                                    testSmsRecord(101L, 42L, "+919820144120", subId = 1),
                                    testSmsRecord(102L, 42L, "+919820144120", subId = 1),
                                    testSmsRecord(103L, 42L, "+919820144120", subId = 1),
                                ),
                        ),
                )
            val countingStarDao = CountingStarredMessageDao(db.starredMessageDao())
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = countingStarDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    initialPageSize = 2,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)
            assertEquals(setOf("sms:103"), vm.uiState.value.starredMessageIds)

            vm.openThreadGallery()

            assertEquals(1, countingStarDao.getStarredMessageIdsForCalls)
            val galleryStarredIds =
                vm.uiState.value.threadGalleryContent.starred
                    .map { it.messageId }
                    .toSet()
            assertEquals(setOf("sms:101", "sms:103"), galleryStarredIds)
        }

    @Test
    fun `observeStarredMessages and loadUncachedThreadGallery execute DAO queries on ioDispatcher`() =
        runBlocking {
            val now = 1_765_600_000_000L
            db.starredMessageDao().starAll(
                listOf(
                    StarredMessageEntity("sms:101", now + 1),
                    StarredMessageEntity("sms:103", now + 2),
                ),
            )
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "test-starred-io-thread")
                }
            val testIoDispatcher = ioExecutor.asCoroutineDispatcher()
            try {
                val repo =
                    MultiThreadTelephonyRepository(
                        recordsByThread =
                            mapOf(
                                42L to
                                    listOf(
                                        testSmsRecord(101L, 42L, "+919820144120", subId = 1),
                                        testSmsRecord(102L, 42L, "+919820144120", subId = 1),
                                        testSmsRecord(103L, 42L, "+919820144120", subId = 1),
                                    ),
                            ),
                    )
                val recordingDao = ThreadRecordingStarredMessageDao(db.starredMessageDao())
                val vm =
                    createStarredTestViewModel(
                        repo = repo,
                        starredDao = recordingDao,
                        ioDispatcher = testIoDispatcher,
                        initialPageSize = 2,
                    )

                vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
                awaitUntilOnMainLooper { vm.uiState.value.starredMessageIds == setOf("sms:103") }
                assertTrue(
                    "Expected observeStarredMessageIdsFor to run on ioDispatcher, got: ${recordingDao.observeThreadNames}",
                    recordingDao.observeThreadNames.isNotEmpty() &&
                        recordingDao.observeThreadNames.all { it.startsWith("test-starred-io-thread") },
                )

                vm.openThreadGallery()
                awaitUntilOnMainLooper {
                    !vm.uiState.value.isThreadGalleryLoading &&
                        vm.uiState.value.threadGalleryContent.starred.size >= 2
                }
                assertTrue(
                    "Expected getStarredMessageIdsFor to run on ioDispatcher, got: ${recordingDao.getThreadNames}",
                    recordingDao.getThreadNames.isNotEmpty() &&
                        recordingDao.getThreadNames.all { it.startsWith("test-starred-io-thread") },
                )
            } finally {
                testIoDispatcher.close()
                ioExecutor.shutdownNow()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
        }

    private suspend fun awaitUntilOnMainLooper(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(10L)
            }
        }
    }

    private fun createStarredTestViewModel(
        repo: TelephonyThreadRepository,
        starredDao: StarredMessageDao,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        initialPageSize: Int = TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            smsRoleController = fakeRoleController(held = true),
            appMetadataDao = db.appMetadataDao(),
            starredMessageDao = starredDao,
            ioDispatcher = ioDispatcher,
            draftSaveDebounceMs = 0L,
            initialPageSize = initialPageSize,
        )

    private fun testMmsRecord(
        providerId: Long,
        threadId: Long,
        address: String,
        subId: Int,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = threadId,
            address = address,
            body = "MMS on sub $subId",
            timestampEpochMs = 1_763_100_050_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = subId,
            isRead = true,
            isMms = true,
            mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
            mmsContentLocation = "http://mms.carrier.local/dl/$providerId",
        )

    private fun createSimTestViewModel(
        repo: TelephonyThreadRepository,
        simProvider: ActiveSimProvider,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            activeSimProvider = simProvider,
            smsRoleController = fakeRoleController(held = true),
            appMetadataDao = db.appMetadataDao(),
            starredMessageDao = db.starredMessageDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )

    private fun testSmsRecord(
        providerId: Long,
        threadId: Long,
        address: String,
        subId: Int,
        smsType: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = threadId,
            address = address,
            body = "Test message $providerId",
            timestampEpochMs = 1_763_100_000_000L + providerId * 1_000L,
            smsType = smsType,
            subId = subId,
            isRead = true,
        )

    private fun fakeRoleController(held: Boolean): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = held

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private class FakeDraftTelephonyThreadRepository : TelephonyThreadRepository {
        val draftsByThread = mutableMapOf<Long, String>()

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> =
            listOf(
                ThreadSmsRecord(
                    providerId = 101L,
                    threadId = threadId,
                    address = fallbackAddress ?: "+919820144120",
                    body = "Hello there!",
                    timestampEpochMs = System.currentTimeMillis() - 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )

        override suspend fun resolveThreadId(address: String): Long? = 42L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = draftsByThread[threadId]

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean {
            if (body.isBlank()) {
                draftsByThread.remove(threadId)
            } else {
                draftsByThread[threadId] = body
            }
            return true
        }

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = if (draftsByThread.remove(threadId) != null) 1 else 0
    }

    private class MutableActiveSimProvider(
        var hasPermission: Boolean,
        var sims: List<ActiveSimSlot>,
        var defaultSubId: Int,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = hasPermission

        override fun getActiveSims(): List<ActiveSimSlot> = if (hasPermission) sims else emptyList()

        override fun getDefaultSmsSubscriptionId(): Int = defaultSubId
    }

    private class MultiThreadTelephonyRepository(
        private val recordsByThread: Map<Long, List<ThreadSmsRecord>>,
    ) : TelephonyThreadRepository {
        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = recordsByThread[threadId].orEmpty()

        override suspend fun resolveThreadId(address: String): Long? =
            recordsByThread.entries
                .firstOrNull { (_, records) -> records.any { it.address == address } }
                ?.key

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0
    }

    private class CountingStarredMessageDao(
        private val delegate: StarredMessageDao,
    ) : StarredMessageDao by delegate {
        var singleUnstarCalls: Int = 0
        var batchUnstarAllCalls: Int = 0
        var getStarredMessageIdsForCalls: Int = 0

        fun resetCounts() {
            singleUnstarCalls = 0
            batchUnstarAllCalls = 0
            getStarredMessageIdsForCalls = 0
        }

        override suspend fun unstar(messageId: String) {
            singleUnstarCalls++
            delegate.unstar(messageId)
        }

        override suspend fun unstarAll(messageIds: List<String>) {
            batchUnstarAllCalls++
            delegate.unstarAll(messageIds)
        }

        override suspend fun getStarredMessageIdsFor(messageIds: Collection<String>): Set<String> {
            getStarredMessageIdsForCalls++
            return delegate.getStarredMessageIdsFor(messageIds)
        }
    }

    private class ControlledStarredMessageDao(
        private val delegate: StarredMessageDao,
        private val flowsByFirstId: Map<String, Flow<Set<String>>>,
    ) : StarredMessageDao by delegate {
        override fun observeStarredMessageIdsFor(messageIds: Collection<String>): Flow<Set<String>> {
            val matchedFlow = messageIds.firstNotNullOfOrNull { flowsByFirstId[it] }
            return matchedFlow ?: delegate.observeStarredMessageIdsFor(messageIds)
        }
    }

    private class ThreadRecordingStarredMessageDao(
        private val delegate: StarredMessageDao,
    ) : StarredMessageDao by delegate {
        val observeThreadNames = CopyOnWriteArrayList<String>()
        val getThreadNames = CopyOnWriteArrayList<String>()

        override fun observeStarredMessageIdsFor(messageIds: Collection<String>): Flow<Set<String>> =
            delegate.observeStarredMessageIdsFor(messageIds).onStart {
                if (messageIds.isNotEmpty()) {
                    observeThreadNames += Thread.currentThread().name
                }
            }

        override suspend fun getStarredMessageIdsFor(messageIds: Collection<String>): Set<String> {
            getThreadNames += Thread.currentThread().name
            return delegate.getStarredMessageIdsFor(messageIds)
        }
    }
}
