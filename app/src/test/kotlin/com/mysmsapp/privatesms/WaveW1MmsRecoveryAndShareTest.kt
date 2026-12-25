package com.mysmsapp.privatesms

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.Telephony
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsTransferRow
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsCompletedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import dagger.Lazy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveW1MmsRecoveryAndShareTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `MmsColdStartRecoveryCoordinator reconciles stale outbound and inbound transfers and fires lifecycle hooks`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val freshMs = nowMs - 60_000L
            val stagingStore = createStagingStore(nowMs)
            val outboundSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02))
            val inboundSlot = stagingStore.createInboundDownloadSlot()
            val freshSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x03, 0x04))

            val journal = InMemoryMmsTransferJournal()
            journal.record(
                MmsTransferMetadata("tx-out-stale", MmsTransferKind.OUTBOUND_SEND, outboundSlot.slotId, 101L, 1, false, staleMs),
            )
            journal.record(
                MmsTransferMetadata("tx-in-stale", MmsTransferKind.INBOUND_DOWNLOAD, inboundSlot.slotId, 202L, 2, true, staleMs),
            )
            journal.record(
                MmsTransferMetadata("tx-fresh", MmsTransferKind.OUTBOUND_SEND, freshSlot.slotId, 303L, 1, false, freshMs),
            )

            val persistence = FakeMmsPersistenceAdapter()
            val hooks = RecordingMmsLifecycleHooks()
            var pruneScheduledCount = 0
            val coordinator =
                MmsColdStartRecoveryCoordinator(
                    transferJournal = journal,
                    stagingStore = stagingStore,
                    pruneScheduler =
                        object : MmsStagedFilePruneScheduler {
                            override fun scheduleOrphanPrune(
                                initialDelayMinutes: Long,
                                maxAgeMillis: Long,
                            ) {
                                pruneScheduledCount++
                            }
                        },
                    accessGuard = authorizedAccessGuard(),
                    persistenceAdapter = persistence,
                    lifecycleHooks = hooks,
                )

            val report = coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)

            assertEquals(1, report.reconciledOutboundCount)
            assertEquals(1, report.reconciledInboundCount)
            assertEquals(1, report.rescheduledInFlightCount)
            assertEquals(1, pruneScheduledCount)
            assertNull(journal.find("tx-out-stale"))
            assertNull(journal.find("tx-in-stale"))
            assertNotNull(journal.find("tx-fresh"))
            assertEquals(listOf(101L to true, 202L to false), persistence.reconciledCalls)
            assertEquals(0, hooks.syncOutboundFailedCalls)
            assertEquals(0, hooks.syncInboundFailedCalls)
            assertEquals(1, hooks.outboundFailed.size)
            assertEquals(101L, hooks.outboundFailed.first().mmsId)
            assertEquals("+919820144110", hooks.outboundFailed.first().recipientSummary)
            assertEquals(1, hooks.inboundFailed.size)
            assertEquals(202L, hooks.inboundFailed.first().mmsId)
            assertEquals("+919811122233", hooks.inboundFailed.first().senderAddress)
        }

    @Test
    fun `MmsColdStartRecoveryCoordinator retains stale journal entries without custody and reconciles once custody returns`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val stagingStore = createStagingStore(nowMs)
            val outboundSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02))
            val inboundSlot = stagingStore.createInboundDownloadSlot()

            val journal = InMemoryMmsTransferJournal()
            journal.record(
                MmsTransferMetadata("tx-out-stale", MmsTransferKind.OUTBOUND_SEND, outboundSlot.slotId, 101L, 1, false, staleMs),
            )
            journal.record(
                MmsTransferMetadata("tx-in-stale", MmsTransferKind.INBOUND_DOWNLOAD, inboundSlot.slotId, 202L, 2, true, staleMs),
            )
            journal.record(
                MmsTransferMetadata("tx-ack-stale", MmsTransferKind.OUTBOUND_ACK, "ack-slot", 303L, 1, false, staleMs),
            )
            journal.record(
                MmsTransferMetadata("tx-no-mms-stale", MmsTransferKind.OUTBOUND_SEND, "no-mms-slot", 0L, 1, false, staleMs),
            )

            val persistence = FakeMmsPersistenceAdapter()
            val hooks = RecordingMmsLifecycleHooks()
            val noCustodyCoordinator =
                createRecoveryCoordinator(journal, stagingStore, persistence, hooks, holdsRole = false)

            val noCustodyReport = noCustodyCoordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)

            assertEquals(0, noCustodyReport.reconciledOutboundCount)
            assertEquals(0, noCustodyReport.reconciledInboundCount)
            assertTrue(persistence.reconciledCalls.isEmpty())
            assertTrue(hooks.outboundFailed.isEmpty())
            assertTrue(hooks.inboundFailed.isEmpty())
            assertNotNull("Stale outbound entry must be retained without custody", journal.find("tx-out-stale"))
            assertNotNull("Stale inbound entry must be retained without custody", journal.find("tx-in-stale"))
            assertNull("OUTBOUND_ACK entry does not require provider reconciliation", journal.find("tx-ack-stale"))
            assertNull("Entry with mmsId <= 0 does not require provider reconciliation", journal.find("tx-no-mms-stale"))

            val custodyCoordinator =
                createRecoveryCoordinator(journal, stagingStore, persistence, hooks, holdsRole = true)
            val custodyReport = custodyCoordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs + 60_000L)

            assertEquals(1, custodyReport.reconciledOutboundCount)
            assertEquals(1, custodyReport.reconciledInboundCount)
            assertNull(journal.find("tx-out-stale"))
            assertNull(journal.find("tx-in-stale"))
            assertEquals(listOf(101L to true, 202L to false), persistence.reconciledCalls)
            assertEquals(1, hooks.outboundFailed.size)
            assertEquals(1, hooks.inboundFailed.size)
        }

    @Test
    fun `MmsColdStartRecoveryCoordinator retains journal entry when reconciliation throws and removes when already resolved`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val stagingStore = createStagingStore(nowMs)
            val outboundSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02))

            val journal = InMemoryMmsTransferJournal()
            journal.record(
                MmsTransferMetadata("tx-out-throw", MmsTransferKind.OUTBOUND_SEND, outboundSlot.slotId, 404L, 1, false, staleMs),
            )

            val persistence = FakeMmsPersistenceAdapter(throwOnReconcile = true)
            val hooks = RecordingMmsLifecycleHooks()
            val coordinator =
                MmsColdStartRecoveryCoordinator(
                    transferJournal = journal,
                    stagingStore = stagingStore,
                    pruneScheduler =
                        object : MmsStagedFilePruneScheduler {
                            override fun scheduleOrphanPrune(
                                initialDelayMinutes: Long,
                                maxAgeMillis: Long,
                            ) = Unit
                        },
                    accessGuard = authorizedAccessGuard(holdsRole = true),
                    persistenceAdapter = persistence,
                    lifecycleHooks = hooks,
                )

            val failedReport = coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)

            assertEquals(0, failedReport.reconciledOutboundCount)
            assertTrue(hooks.outboundFailed.isEmpty())
            assertNotNull("Journal entry must be retained when reconciliation throws", journal.find("tx-out-throw"))

            // When reconciliation returns false without throwing (already completed/deleted), journal entry is removed
            persistence.throwOnReconcile = false
            persistence.reconcileReturnValue = false
            val resolvedReport = coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs + 60_000L)

            assertEquals(0, resolvedReport.reconciledOutboundCount)
            assertTrue(hooks.outboundFailed.isEmpty())
            assertNull("Journal entry must be removed when row is already resolved", journal.find("tx-out-throw"))
        }

    @Test
    fun `PrivateSmsApplication onCreate triggers cold-start MMS recovery off the main thread`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val originalRecovery = app.mmsColdStartRecoveryCoordinator
        val latch = CountDownLatch(1)
        val ranOffMainThread = AtomicBoolean(false)
        try {
            val journal =
                object : MmsTransferJournal {
                    override fun record(metadata: MmsTransferMetadata) = Unit

                    override fun find(transferId: String): MmsTransferMetadata? = null

                    override fun remove(transferId: String): MmsTransferMetadata? = null

                    override fun listOlderThan(cutoffEpochMs: Long): List<MmsTransferMetadata> = emptyList()

                    override fun listAll(): List<MmsTransferMetadata> {
                        ranOffMainThread.set(Looper.myLooper() != Looper.getMainLooper())
                        latch.countDown()
                        return emptyList()
                    }
                }
            val recovery =
                MmsColdStartRecoveryCoordinator(
                    transferJournal = journal,
                    stagingStore = createStagingStore(System.currentTimeMillis()),
                    pruneScheduler =
                        object : MmsStagedFilePruneScheduler {
                            override fun scheduleOrphanPrune(
                                initialDelayMinutes: Long,
                                maxAgeMillis: Long,
                            ) = Unit
                        },
                    accessGuard = authorizedAccessGuard(),
                    persistenceAdapter = FakeMmsPersistenceAdapter(),
                    lifecycleHooks = RecordingMmsLifecycleHooks(),
                )
            app.mmsColdStartRecoveryCoordinator = Lazy { recovery }

            app.onCreate()

            assertTrue("Cold-start MMS recovery must run on startup", latch.await(5, TimeUnit.SECONDS))
            assertTrue("Cold-start MMS recovery must execute off the main thread", ranOffMainThread.get())
        } finally {
            app.mmsColdStartRecoveryCoordinator = originalRecovery
        }
    }

    @Test
    fun `ComposeSmsEntryActivity forwards shared attachment URIs with FLAG_GRANT_READ_URI_PERMISSION and clipData`() {
        val imageUri = Uri.parse("content://com.example.gallery/media/photo1.jpg")
        val videoUri = Uri.parse("content://com.example.gallery/media/clip2.mp4")
        val unsafeFileUri = Uri.parse("file:///etc/passwd")
        val shareIntent =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_TEXT, "Check out these photos")
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM,
                    arrayListOf(imageUri, videoUri, unsafeFileUri),
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(shareIntent).use {
            val shadowApp = shadowOf(context as Application)
            forwarded = requireNotNull(shadowApp.nextStartedActivity)
        }

        assertEquals(MainActivity::class.java.name, forwarded.component?.className)
        assertTrue(forwarded.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false))
        assertEquals("Check out these photos", forwarded.getStringExtra(ComposeDestination.EXTRA_BODY))
        assertEquals(
            listOf(imageUri.toString(), videoUri.toString()),
            forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
        )
        assertTrue(
            "Forwarded intent must preserve FLAG_GRANT_READ_URI_PERMISSION",
            (forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0,
        )
        val clip = requireNotNull(forwarded.clipData)
        assertEquals(2, clip.itemCount)
        assertEquals(imageUri, clip.getItemAt(0).uri)
        assertEquals(videoUri, clip.getItemAt(1).uri)
    }

    @Test
    fun `ComposeSmsEntryActivity omits read grant and attachment extra when no content URI is shared`() {
        val textOnlyIntent =
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+919820144110")).apply {
                putExtra(Intent.EXTRA_TEXT, "Plain SMS text")
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(textOnlyIntent).use {
            forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        }

        assertFalse(forwarded.hasExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS))
        assertEquals(0, forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertNull(forwarded.clipData)
    }

    @Test
    fun `AppRoutes composeRouteWithAttachments encodes and decodes shared attachment URIs`() {
        val uris =
            listOf(
                "content://com.example.gallery/media/1",
                "content://com.example.gallery/media/2",
            )
        val mediaOnlyRoute = AppRoutes.composeRouteWithAttachments(attachmentUris = uris)
        assertEquals("", mediaOnlyRoute.recipients)
        assertEquals("", mediaOnlyRoute.body)
        assertEquals(
            uris,
            ComposeDestination.decodeAttachmentUris(mediaOnlyRoute.attachmentUris),
        )

        val fullRoute =
            AppRoutes.composeRouteWithAttachments(
                recipients = "+919820144110",
                body = "Photo attached",
                attachmentUris = uris,
            )
        assertEquals("+919820144110", fullRoute.recipients)
        assertEquals("Photo attached", fullRoute.body)
        assertEquals(
            uris,
            ComposeDestination.decodeAttachmentUris(fullRoute.attachmentUris),
        )
    }

    @Test
    fun `ComposeSmsEntryActivity extracts clipData URIs when EXTRA_STREAM is absent`() {
        val docUri = Uri.parse("content://com.example.files/doc/invoice.jpg")
        val clipIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                clipData = ClipData.newRawUri("Shared", docUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(clipIntent).use {
            forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        }

        assertEquals(
            listOf(docUri.toString()),
            forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
        )
    }

    @Test
    fun `ComposeSmsEntryActivity strips content attachment URIs when FLAG_GRANT_READ_URI_PERMISSION is absent`() {
        val imageUri = Uri.parse("content://com.example.gallery/media/ungranted.jpg")
        val ungrantedShareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, imageUri)
                putExtra(Intent.EXTRA_TEXT, "Ungranted share")
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(ungrantedShareIntent).use {
            forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        }

        assertEquals(MainActivity::class.java.name, forwarded.component?.className)
        assertEquals("Ungranted share", forwarded.getStringExtra(ComposeDestination.EXTRA_BODY))
        assertFalse(
            "Ungranted content attachment URIs must not be forwarded",
            forwarded.hasExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
        )
        assertNull(
            "Forwarded intent must not attach clipData when incoming intent lacked read grant",
            forwarded.clipData,
        )
        assertEquals(
            "Forwarded intent must not set FLAG_GRANT_READ_URI_PERMISSION without incoming grant",
            0,
            forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }

    @Test
    fun `MainActivity validateComposeIntentSnapshot rejects file and blank-authority URIs in list extra`() {
        val listIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, "+919820144110")
                putExtra(ComposeDestination.EXTRA_BODY, "Draft")
                putStringArrayListExtra(
                    ComposeDestination.EXTRA_ATTACHMENT_URIS,
                    arrayListOf(
                        "content://com.example.gallery/media/ok1.jpg",
                        "CONTENT://com.example.gallery/media/ok2.jpg",
                        "file:///etc/passwd",
                        "content:///missing-authority/photo.jpg",
                        "content://   /blank-authority/photo.jpg",
                        "https://example.com/remote.jpg",
                        "   ",
                    ),
                )
                ComposeAttachmentHandoff.attachToken(this)
            }

        val snapshot = requireNotNull(snapshotComposeIntentForValidation(listIntent))
        val draft = validateComposeIntentSnapshot(snapshot)

        assertEquals(
            listOf(
                "content://com.example.gallery/media/ok1.jpg",
                "CONTENT://com.example.gallery/media/ok2.jpg",
            ),
            draft.attachmentUris,
        )
    }

    @Test
    fun `MainActivity validateComposeIntentSnapshot rejects file and blank-authority URIs in encoded extra`() {
        val encodedPayload =
            ComposeDestination.encodeAttachmentUris(
                listOf(
                    "content://com.example.files/doc/receipt.png",
                    "file:///data/data/com.mysmsapp.privatesms/databases/private.db",
                    "content:///no-authority.png",
                    "content://\t/blank-authority.png",
                ),
            )
        val encodedIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS, encodedPayload)
                ComposeAttachmentHandoff.attachToken(this)
            }

        val snapshot = requireNotNull(snapshotComposeIntentForValidation(encodedIntent))
        val draft = validateComposeIntentSnapshot(snapshot)

        assertEquals(
            listOf("content://com.example.files/doc/receipt.png"),
            draft.attachmentUris,
        )
    }

    private fun createRecoveryCoordinator(
        journal: MmsTransferJournal,
        stagingStore: MmsPduStagingStore,
        persistence: MmsProviderPersistenceAdapter,
        hooks: MmsTransferLifecycleHooks,
        holdsRole: Boolean,
    ): MmsColdStartRecoveryCoordinator =
        MmsColdStartRecoveryCoordinator(
            transferJournal = journal,
            stagingStore = stagingStore,
            pruneScheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) = Unit
                },
            accessGuard = authorizedAccessGuard(holdsRole = holdsRole),
            persistenceAdapter = persistence,
            lifecycleHooks = hooks,
        )

    private fun createStagingStore(nowMs: Long): MmsPduStagingStore =
        MmsPduStagingStore(
            context = context,
            uriResolver = { _, file: File -> Uri.parse("content://test.provider/${file.name}") },
            clockEpochMs = { nowMs },
        )

    private fun authorizedAccessGuard(holdsRole: Boolean = true): TelephonyAccessGuard {
        val onboarding =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val role =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = holdsRole

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboarding, role)
    }

    private class InMemoryMmsTransferJournal : MmsTransferJournal {
        private val entries = LinkedHashMap<String, MmsTransferMetadata>()

        override fun record(metadata: MmsTransferMetadata) {
            entries[metadata.transferId] = metadata
        }

        override fun find(transferId: String): MmsTransferMetadata? = entries[transferId]

        override fun remove(transferId: String): MmsTransferMetadata? = entries.remove(transferId)

        override fun listOlderThan(cutoffEpochMs: Long): List<MmsTransferMetadata> =
            entries.values.filter { it.createdAtEpochMs <= cutoffEpochMs }

        override fun listAll(): List<MmsTransferMetadata> = entries.values.toList()
    }

    private class RecordingMmsLifecycleHooks : MmsTransferLifecycleHooks {
        val inboundCompleted = mutableListOf<InboundMmsCompletedEvent>()
        val inboundFailed = mutableListOf<InboundMmsDownloadFailedEvent>()
        val outboundFailed = mutableListOf<OutboundMmsFailedEvent>()
        var syncInboundFailedCalls: Int = 0
        var syncOutboundFailedCalls: Int = 0

        override fun onInboundMmsCompleted(event: InboundMmsCompletedEvent) {
            inboundCompleted += event
        }

        override fun onInboundMmsDownloadFailed(event: InboundMmsDownloadFailedEvent) {
            syncInboundFailedCalls++
            inboundFailed += event
        }

        override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
            inboundFailed += event
        }

        override fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) {
            syncOutboundFailedCalls++
            outboundFailed += event
        }

        override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
            outboundFailed += event
        }
    }

    @Suppress("TooManyFunctions")
    private class FakeMmsPersistenceAdapter(
        var throwOnReconcile: Boolean = false,
        var reconcileReturnValue: Boolean = true,
    ) : MmsProviderPersistenceAdapter {
        val reconciledCalls = mutableListOf<Pair<Long, Boolean>>()

        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long = 1L

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean = true

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean = true

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean = true

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long = 2L

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long = 3L

        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int = 0

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? = null

        override fun readTransferRowForCustody(mmsId: Long): PersistedMmsTransferRow =
            PersistedMmsTransferRow(
                mmsId = mmsId,
                messageBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                messageType = 130,
                subscriptionId = 1,
                threadId = 42L,
                transactionId = "tx-$mmsId",
                contentLocation = "http://mmsc.local/$mmsId",
                subject = "Receipt",
                deliveryStatus = null,
                senderAddress = "+919811122233",
                recipientAddresses = listOf("+919820144110"),
            )

        override fun reconcileAbandonedTransfer(
            mmsId: Long,
            isOutbound: Boolean,
        ): Boolean {
            if (throwOnReconcile) {
                throw IllegalStateException("Simulated provider failure")
            }
            reconciledCalls += mmsId to isOutbound
            return reconcileReturnValue
        }
    }
}
