package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationForwardFanOutDispatcherTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dispatch_runsTargetsConcurrentlyUpToConfiguredBound() =
        runTest {
            val active = AtomicInteger(0)
            val peakConcurrency = AtomicInteger(0)
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } coAnswers {
                val current = active.incrementAndGet()
                peakConcurrency.accumulateAndGet(current, ::maxOf)
                try {
                    delay(100L)
                    OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
                } finally {
                    active.decrementAndGet()
                }
            }

            val targets = (1..6).map { index -> smsChat(index) }
            val startTime = currentTime
            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = "Parallel hello",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    maxConcurrentTargets = 2,
                )
            val elapsedMs = currentTime - startTime

            assertEquals(6, result.totalCount)
            assertEquals(6, result.sentCount)
            assertEquals(0, result.failedCount)
            assertEquals(2, peakConcurrency.get())
            assertEquals(300L, elapsedMs)
        }

    @Test
    fun dispatch_handlesPartialFailuresVaultBlocksAndEmptyRecipientsConcurrently() =
        runTest {
            vaultThread(threadId = 4L, address = "+15550000004")
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
            val smsHandler = mockMixedSmsHandler()
            val mmsCoordinator = mockMixedMmsCoordinator()

            val targets =
                listOf(
                    smsChat(1),
                    smsChat(2),
                    smsChat(3),
                    smsChat(4),
                    ForwardRecentChatItem("thread:5", 5L, listOf("  "), "Empty", null, false, 5L),
                    groupChat(6, "+15550000010", "+15550000011"),
                    groupChat(7, "+15550000012", "+15550000013"),
                )

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = "Mixed batch",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = true,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    maxConcurrentTargets = 3,
                )

            assertEquals(7, result.totalCount)
            assertEquals(2, result.sentCount)
            assertEquals(5, result.failedCount)
            assertEquals(1, result.blockedByVaultCount)
        }

    @Test
    fun dispatch_propagatesCancellationCleanlyWhenCancelledMidDispatch() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val observedCancellation = CompletableDeferred<Boolean>()
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } coAnswers {
                started.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                    OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
                } catch (ce: CancellationException) {
                    observedCancellation.complete(true)
                    throw ce
                }
            }

            var caughtCancellation = false
            val job =
                launch {
                    try {
                        ConversationForwardFanOutDispatcher.dispatch(
                            targets = listOf(smsChat(1), smsChat(2)),
                            body = "Cancel me",
                            attachmentUris = emptyList(),
                            subId = 1,
                            isPrivateVaultLocked = false,
                            outboundSmsCustodyHandler = smsHandler,
                            vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                            ioDispatcher = StandardTestDispatcher(testScheduler),
                            maxConcurrentTargets = 2,
                        )
                    } catch (ce: CancellationException) {
                        caughtCancellation = true
                        throw ce
                    }
                }

            started.await()
            job.cancel()
            job.join()

            assertTrue(caughtCancellation)
            assertTrue(observedCancellation.await())
        }

    @Test
    fun dispatch_hoistsGroupMmsCarrierCheckOnceAcrossMultipleGroupsWhenSupported() =
        runTest {
            val carrierCheckCalls = AtomicInteger(0)
            val checkedSubIds = mutableListOf<Int>()
            val targets = multiGroupBatch()

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = "Group hello",
                    attachmentUris = emptyList(),
                    subId = 7,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = mockSuccessSmsHandler(),
                    mmsTransportCoordinator = mockSuccessMmsCoordinator(),
                    isGroupMmsCarrierSupported = { effectiveSubId ->
                        carrierCheckCalls.incrementAndGet()
                        checkedSubIds += effectiveSubId
                        true
                    },
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertEquals(4, result.sentCount)
            assertEquals(0, result.failedCount)
            assertEquals(1, carrierCheckCalls.get())
            assertEquals(listOf(7), checkedSubIds)
        }

    @Test
    fun dispatch_hoistsGroupMmsCarrierCheckOnceAndFailsOnlyGroupsWhenUnsupported() =
        runTest {
            val carrierCheckCalls = AtomicInteger(0)
            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = multiGroupBatch(),
                    body = "Group unsupported",
                    attachmentUris = emptyList(),
                    subId = 7,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = mockSuccessSmsHandler(),
                    mmsTransportCoordinator = mockSuccessMmsCoordinator(),
                    isGroupMmsCarrierSupported = {
                        carrierCheckCalls.incrementAndGet()
                        false
                    },
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertEquals(1, result.sentCount)
            assertEquals(3, result.failedCount)
            assertEquals(1, carrierCheckCalls.get())
        }

    @Test
    fun dispatch_skipsGroupMmsCarrierCheckForSingleRecipientSmsAndMmsTargets() =
        runTest {
            val carrierCheckCalls = AtomicInteger(0)
            val smsHandler = mockSuccessSmsHandler()
            val mmsCoordinator = mockSuccessMmsCoordinator()
            val attachmentLoader = mockPhotoAttachmentLoader()
            val singleTargets = listOf(smsChat(1), smsChat(2))

            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
            val smsResult =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = singleTargets,
                    body = "SMS only",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    isGroupMmsCarrierSupported = {
                        carrierCheckCalls.incrementAndGet()
                        true
                    },
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )
            val mmsResult =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = singleTargets,
                    body = "Photo",
                    attachmentUris = listOf("content://mms/part/1"),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    mmsAttachmentUriLoader = attachmentLoader,
                    isGroupMmsCarrierSupported = {
                        carrierCheckCalls.incrementAndGet()
                        true
                    },
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertEquals(2, smsResult.sentCount)
            assertEquals(2, mmsResult.sentCount)
            assertEquals(0, carrierCheckCalls.get())
        }

    @Test
    fun dispatch_skipsGroupMmsCarrierCheckWhenGroupIsVaultBlockedOrCoordinatorIsNull() =
        runTest {
            val carrierCheckCalls = AtomicInteger(0)
            val smsHandler = mockSuccessSmsHandler()
            val mmsCoordinator = mockSuccessMmsCoordinator()
            val targets = listOf(smsChat(1), smsChat(2), groupChat(3, "+15550000003", "+15550000004"))

            vaultThread(threadId = 3L, address = "+15550000003")
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())

            val vaultedResult =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = "Vault blocks group",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = true,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    isGroupMmsCarrierSupported = {
                        carrierCheckCalls.incrementAndGet()
                        true
                    },
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )
            val noCoordinatorResult =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = listOf(smsChat(1), smsChat(2), groupChat(5, "+15550000005", "+15550000006")),
                    body = "No coordinator",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = null,
                    isGroupMmsCarrierSupported = {
                        carrierCheckCalls.incrementAndGet()
                        true
                    },
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertEquals(2, vaultedResult.sentCount)
            assertEquals(1, vaultedResult.blockedByVaultCount)
            assertEquals(2, noCoordinatorResult.sentCount)
            assertEquals(1, noCoordinatorResult.failedCount)
            assertEquals(0, carrierCheckCalls.get())
        }

    @Test
    fun dispatch_routesUnlockedSingleRecipientVaultMmsThroughVaultCustodyWithoutPublicMmsWrite() =
        runTest {
            vaultThread(threadId = 4L, address = "+15550000004")
            VaultPreRegisteredContactsStore(db.appMetadataDao())
                .registerContact("+15550000005", "PreRegistered Secret", 1_760_000_000_000L)
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendVaultMmsSuspend(any(), any(), any(), any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://vault/mms/1")))
            val mmsCoordinator = mockSuccessMmsCoordinator()
            val searchTarget =
                ForwardRecentChatItem("contact:+15550000005", -1L, listOf("+15550000005"), "PreRegistered Secret")

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = listOf(smsChat(1), smsChat(4), searchTarget),
                    body = "Secret photo",
                    attachmentUris = listOf("content://mms/part/42"),
                    subId = 2,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    mmsAttachmentUriLoader = mockPhotoAttachmentLoader(),
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertEquals(ForwardFanOutResult(totalCount = 3, sentCount = 3, failedCount = 0), result)
            coVerify(exactly = 1) {
                smsHandler.sendVaultMmsSuspend(4L, "+15550000004", "Contact 4", "Secret photo", any(), 2, any())
            }
            coVerify(exactly = 1) {
                smsHandler.sendVaultMmsSuspend(0L, "+15550000005", "PreRegistered Secret", "Secret photo", any(), 2, any())
            }
            coVerify(exactly = 1) {
                mmsCoordinator.sendMultimediaMessageSuspend(match { it.recipients == listOf("+15550000001") }, any())
            }
            coVerify(exactly = 0) {
                mmsCoordinator.sendMultimediaMessageSuspend(
                    match { "+15550000004" in it.recipients || "+15550000005" in it.recipients },
                    any(),
                )
            }
        }

    @Test
    fun dispatch_blocksUnlockedGroupMmsWithVaultedMemberAndPreservesUnlockedVaultSms() =
        runTest {
            vaultThread(threadId = 40L, address = "+15550000004")
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
            val smsHandler = mockSuccessSmsHandler()
            val mmsCoordinator = mockSuccessMmsCoordinator()
            val carrierCheckCalls = AtomicInteger(0)

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = listOf(smsChat(4), groupChat(2, "+15550000002", "+15550000004")),
                    body = "Unlocked vault sms and group",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    isGroupMmsCarrierSupported = {
                        carrierCheckCalls.incrementAndGet()
                        true
                    },
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertEquals(
                ForwardFanOutResult(
                    totalCount = 2,
                    sentCount = 1,
                    failedCount = 1,
                    blockedByVaultCount = 1,
                    failedTargets =
                        listOf(
                            ForwardFanOutTargetFailure(
                                target = groupChat(2, "+15550000002", "+15550000004"),
                                reason = ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED,
                            ),
                        ),
                ),
                result,
            )
            assertEquals(0, carrierCheckCalls.get())
            coVerify(exactly = 1) {
                smsHandler.sendAndPersistSmsSuspend(listOf("+15550000004"), "Unlocked vault sms and group", 1, any())
            }
            coVerify(exactly = 0) { mmsCoordinator.sendMultimediaMessageSuspend(any(), any()) }
            coVerify(exactly = 0) { smsHandler.sendVaultMmsSuspend(any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun dispatch_blocksVaultedMmsWhenLockedAndFailsClosedOnSnapshotFailure() =
        runTest {
            vaultThread(threadId = 4L, address = "+15550000004")
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
            val smsHandler = mockSuccessSmsHandler()
            val mmsCoordinator = mockSuccessMmsCoordinator()

            val locked =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = listOf(smsChat(1), smsChat(4), groupChat(6, "+15550000002", "+15550000004")),
                    body = "Locked photo",
                    attachmentUris = listOf("content://mms/part/1"),
                    subId = 1,
                    isPrivateVaultLocked = true,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    mmsAttachmentUriLoader = mockPhotoAttachmentLoader(),
                    vaultMembershipResolver = resolver,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )
            assertEquals(
                ForwardFanOutResult(
                    totalCount = 3,
                    sentCount = 1,
                    failedCount = 2,
                    blockedByVaultCount = 2,
                    failedTargets =
                        listOf(
                            ForwardFanOutTargetFailure(smsChat(4), ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED),
                            ForwardFanOutTargetFailure(
                                groupChat(6, "+15550000002", "+15550000004"),
                                ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED,
                            ),
                        ),
                ),
                locked,
            )

            val throwingDao = mockk<VaultTrashDao>()
            coEvery { throwingDao.getAllVaultedThreads() } throws IllegalStateException("vault db failure")
            val failClosedTargets = listOf(smsChat(1), smsChat(4))
            val unlockedNull = dispatchFailClosed(failClosedTargets, smsHandler, resolver = null, StandardTestDispatcher(testScheduler))
            val unlockedThrowing =
                dispatchFailClosed(
                    failClosedTargets,
                    smsHandler,
                    resolver = VaultMembershipResolver(throwingDao, db.appMetadataDao()),
                    dispatcher = StandardTestDispatcher(testScheduler),
                )
            val expectedFailClosed = expectedVaultUnavailableResult(smsChat(1), smsChat(4))
            assertEquals(expectedFailClosed, unlockedNull)
            assertEquals(expectedFailClosed, unlockedThrowing)
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }
            coVerify(exactly = 0) { smsHandler.sendVaultMmsSuspend(any(), any(), any(), any(), any(), any(), any()) }
        }

    private suspend fun dispatchFailClosed(
        targets: List<ForwardRecentChatItem>,
        smsHandler: OutboundSmsCustodyHandler,
        resolver: VaultMembershipResolver?,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): ForwardFanOutResult =
        ConversationForwardFanOutDispatcher.dispatch(
            targets = targets,
            body = "Fail closed",
            attachmentUris = emptyList(),
            subId = 1,
            isPrivateVaultLocked = false,
            outboundSmsCustodyHandler = smsHandler,
            vaultMembershipResolver = resolver,
            ioDispatcher = dispatcher,
        )

    private fun expectedVaultUnavailableResult(vararg targets: ForwardRecentChatItem): ForwardFanOutResult =
        ForwardFanOutResult(
            totalCount = targets.size,
            sentCount = 0,
            failedCount = targets.size,
            blockedByVaultCount = targets.size,
            abortedFailureReason = ForwardFanOutFailureReason.VAULT_STATE_UNAVAILABLE,
            failedTargets =
                targets.map { target ->
                    ForwardFanOutTargetFailure(
                        target = target,
                        reason = ForwardFanOutFailureReason.VAULT_STATE_UNAVAILABLE,
                    )
                },
        )

    private suspend fun vaultThread(
        threadId: Long,
        address: String,
    ) {
        db.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = threadId,
                normalizedAddressKey = address,
                lockedAtMillis = 1_760_000_000_000L,
            ),
        )
    }

    private fun smsChat(index: Int): ForwardRecentChatItem =
        ForwardRecentChatItem(
            threadKey = "thread:$index",
            threadId = index.toLong(),
            recipientAddresses = listOf("+1555000000$index"),
            displayLabel = "Contact $index",
            subtitle = "+1555000000$index",
            isGroup = false,
            timestampEpochMs = index * 1_000L,
        )

    private fun groupChat(
        index: Int,
        vararg recipients: String,
    ): ForwardRecentChatItem =
        ForwardRecentChatItem(
            threadKey = "thread:$index",
            threadId = index.toLong(),
            recipientAddresses = recipients.toList(),
            displayLabel = "Group $index",
            subtitle = null,
            isGroup = true,
            timestampEpochMs = index * 1_000L,
        )

    private fun multiGroupBatch(): List<ForwardRecentChatItem> =
        listOf(
            smsChat(1),
            groupChat(2, "+15550000002", "+15550000003"),
            groupChat(3, "+15550000004", "+15550000005"),
            groupChat(4, "+15550000006", "+15550000007"),
        )

    private fun mockSuccessSmsHandler(): OutboundSmsCustodyHandler =
        mockk<OutboundSmsCustodyHandler>().also { handler ->
            coEvery { handler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
        }

    private fun mockSuccessMmsCoordinator(): MmsTransportCoordinator =
        mockk<MmsTransportCoordinator>().also { coordinator ->
            coEvery { coordinator.sendMultimediaMessageSuspend(any(), any()) } returns
                MmsSubmissionResult.InFlight(
                    transferId = "tx-ok",
                    mmsId = 40L,
                    stagedContentUri = Uri.parse("content://mms/40"),
                    slotId = "slot-0",
                )
        }

    private fun mockMixedSmsHandler(): OutboundSmsCustodyHandler =
        mockk<OutboundSmsCustodyHandler>().also { handler ->
            coEvery { handler.sendAndPersistSmsSuspend(listOf("+15550000001"), any(), any(), any()) } coAnswers {
                delay(50L)
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
            }
            coEvery { handler.sendAndPersistSmsSuspend(listOf("+15550000002"), any(), any(), any()) } coAnswers {
                delay(20L)
                OutboundSmsResult.Failed(failedUris = listOf(Uri.parse("content://sms/2")), reason = "radio_off")
            }
            coEvery { handler.sendAndPersistSmsSuspend(listOf("+15550000003"), any(), any(), any()) } coAnswers {
                delay(30L)
                throw SecurityException("missing SEND_SMS")
            }
        }

    private fun mockMixedMmsCoordinator(): MmsTransportCoordinator =
        mockk<MmsTransportCoordinator>().also { coordinator ->
            coEvery {
                coordinator.sendMultimediaMessageSuspend(
                    match { it.recipients == listOf("+15550000010", "+15550000011") },
                    any(),
                )
            } coAnswers {
                delay(40L)
                MmsSubmissionResult.InFlight(
                    transferId = "tx-ok",
                    mmsId = 100L,
                    stagedContentUri = Uri.parse("content://mms/100"),
                    slotId = "slot-0",
                )
            }
            coEvery {
                coordinator.sendMultimediaMessageSuspend(
                    match { it.recipients == listOf("+15550000012", "+15550000013") },
                    any(),
                )
            } coAnswers {
                delay(10L)
                MmsSubmissionResult.Rejected(error = mockk())
            }
        }

    private fun mockPhotoAttachmentLoader(): MmsAttachmentUriLoader =
        mockk<MmsAttachmentUriLoader>().also { loader ->
            every { loader.readAttachmentInput(any()) } returns
                MmsAttachmentInput(
                    contentType = "image/jpeg",
                    bytes = byteArrayOf(1, 2, 3),
                    filename = "photo.jpg",
                )
        }
}
