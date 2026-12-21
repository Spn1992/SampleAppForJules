package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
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
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN71SuspendCustodyRegressionTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `MmsColdStartRecoveryCoordinator propagates CancellationException from onOutboundMmsFailedSuspend`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val stagingStore = createStagingStore(nowMs)
            val outboundSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02))
            val journal = InMemoryMmsTransferJournal()
            journal.record(
                MmsTransferMetadata("tx-out-cancel", MmsTransferKind.OUTBOUND_SEND, outboundSlot.slotId, 101L, 1, false, staleMs),
            )
            val coordinator =
                MmsColdStartRecoveryCoordinator(
                    transferJournal = journal,
                    stagingStore = stagingStore,
                    pruneScheduler = NoOpPruneScheduler,
                    accessGuard = authorizedAccessGuard(),
                    persistenceAdapter = StubMmsPersistenceAdapter(),
                    lifecycleHooks =
                        object : MmsTransferLifecycleHooks {
                            override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
                                yield()
                                throw CancellationException("outbound recovery cancelled")
                            }
                        },
                )

            try {
                coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)
                fail("Expected CancellationException from onOutboundMmsFailedSuspend to propagate")
            } catch (expected: CancellationException) {
                assertEquals("outbound recovery cancelled", expected.message)
            }
        }

    @Test
    fun `MmsColdStartRecoveryCoordinator propagates CancellationException from onInboundMmsDownloadFailedSuspend`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val stagingStore = createStagingStore(nowMs)
            val inboundSlot = stagingStore.createInboundDownloadSlot()
            val journal = InMemoryMmsTransferJournal()
            journal.record(
                MmsTransferMetadata("tx-in-cancel", MmsTransferKind.INBOUND_DOWNLOAD, inboundSlot.slotId, 202L, 2, true, staleMs),
            )
            val coordinator =
                MmsColdStartRecoveryCoordinator(
                    transferJournal = journal,
                    stagingStore = stagingStore,
                    pruneScheduler = NoOpPruneScheduler,
                    accessGuard = authorizedAccessGuard(),
                    persistenceAdapter = StubMmsPersistenceAdapter(),
                    lifecycleHooks =
                        object : MmsTransferLifecycleHooks {
                            override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
                                yield()
                                throw CancellationException("inbound recovery cancelled")
                            }
                        },
                )

            try {
                coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)
                fail("Expected CancellationException from onInboundMmsDownloadFailedSuspend to propagate")
            } catch (expected: CancellationException) {
                assertEquals("inbound recovery cancelled", expected.message)
            }
        }

    @Test
    fun `production coroutine modules never call blocking telephony custody shims`() {
        val repoRoot = resolveRepoRoot()
        val forbiddenPatterns =
            listOf(
                Regex("""\.sendAndPersistSms\s*\("""),
                Regex("""\.retryFailedSms\s*\("""),
                Regex("""\.onOutboundMmsFailed\s*\("""),
                Regex("""\.onInboundMmsDownloadFailed\s*\("""),
            )
        val productionRoots =
            listOf(
                File(repoRoot, "app/src/main"),
                File(repoRoot, "feature/inbox/src/main"),
                File(repoRoot, "feature/compose/src/main"),
                File(repoRoot, "feature/blocking/src/main"),
            )

        val violations =
            productionRoots.flatMap { root ->
                assertTrue("Expected module root to exist: ${root.absolutePath}", root.exists())
                root
                    .walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .flatMap { file ->
                        val content = file.readText()
                        forbiddenPatterns
                            .filter { it.containsMatchIn(content) }
                            .map { "${file.relativeTo(repoRoot)}: matched ${it.pattern}" }
                    }.toList()
            }

        assertTrue(
            "Found blocking custody shim calls in production coroutine modules -> $violations",
            violations.isEmpty(),
        )
    }

    private fun resolveRepoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile ?: return dir
        }
        return dir
    }

    private fun createStagingStore(nowMs: Long): MmsPduStagingStore =
        MmsPduStagingStore(
            context = context,
            uriResolver = { _, file: File -> Uri.parse("content://test.provider/${file.name}") },
            clockEpochMs = { nowMs },
        )

    private fun authorizedAccessGuard(): TelephonyAccessGuard {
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

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboarding, role)
    }

    private object NoOpPruneScheduler : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) = Unit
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

    @Suppress("TooManyFunctions")
    private class StubMmsPersistenceAdapter : MmsProviderPersistenceAdapter {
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
                subject = "Test MMS",
                deliveryStatus = null,
                senderAddress = "+919811122233",
                recipientAddresses = listOf("+919820144110"),
            )

        override fun reconcileAbandonedTransfer(
            mmsId: Long,
            isOutbound: Boolean,
        ): Boolean = true
    }
}
