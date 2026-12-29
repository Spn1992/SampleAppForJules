package com.mysmsapp.privatesms.feature.compose

import android.net.Uri
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshot
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedReplyWorkflowHelpersTest {
    private data class FakeDraftState(
        val pendingAttachments: List<DraftMmsAttachment> = emptyList(),
        val textBody: String = "",
        val selectedSubscriptionId: Int = -1,
        val mmsBudget: MmsDraftBudgetState? = null,
        val canScheduleExactAlarms: Boolean = false,
    )

    private class FakeCapabilityCoordinator(
        initialCanExact: Boolean,
        private val refreshedCanExact: Boolean,
    ) : SystemCapabilitySnapshotCoordinator {
        private val _snapshot =
            MutableStateFlow(
                SystemCapabilitySnapshot(
                    hasLoaded = true,
                    canScheduleExactAlarms = initialCanExact,
                ),
            )
        override val snapshot: StateFlow<SystemCapabilitySnapshot> = _snapshot.asStateFlow()

        override suspend fun refresh(): SystemCapabilitySnapshot = _snapshot.value

        override suspend fun refreshExactAlarmCapability(): Boolean {
            _snapshot.update { it.copy(canScheduleExactAlarms = refreshedCanExact) }
            return refreshedCanExact
        }

        override fun updateExactAlarmCapability(canScheduleExactAlarms: Boolean) {
            _snapshot.update { it.copy(canScheduleExactAlarms = canScheduleExactAlarms) }
        }

        override fun registerExactAlarmCapabilityListener(listener: (Boolean) -> Unit) {
            listener(_snapshot.value.canScheduleExactAlarms)
        }
    }

    private fun fixedCarrierConfigResolver(maxMessageSizeBytes: Int): MmsCarrierConfigResolver =
        object : MmsCarrierConfigResolver {
            override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                MmsCarrierConfig(
                    subscriptionId = subscriptionId,
                    maxMessageSizeBytes = maxMessageSizeBytes,
                )
        }

    @Test
    fun applyPerSimSignatureOverride_trimsAndRecordsOverride() {
        val overridden = mutableSetOf<Int>()
        val updated =
            applyPerSimSignatureOverride(
                current = mapOf(1 to "Existing"),
                overriddenSubscriptionIds = overridden,
                subscriptionId = 2,
                signature = "  Work SIM  ",
            )

        assertEquals(mapOf(1 to "Existing", 2 to "Work SIM"), updated)
        assertTrue(2 in overridden)
    }

    @Test
    fun applyPerSimSignatureOverride_removesEntryWhenBlankAndStillRecordsOverride() {
        val overridden = mutableSetOf<Int>()
        val updated =
            applyPerSimSignatureOverride(
                current = mapOf(1 to "Existing", 2 to "Work SIM"),
                overriddenSubscriptionIds = overridden,
                subscriptionId = 1,
                signature = "   ",
            )

        assertEquals(mapOf(2 to "Work SIM"), updated)
        assertTrue(1 in overridden)
    }

    @Test
    fun recalculateDraftMmsBudget_clearsBudgetSynchronouslyWhenAttachmentsEmpty() =
        runBlocking {
            val initialBudget =
                MmsDraftBudgetState(
                    estimatedAttachmentsBytes = 100,
                    estimatedTotalBytes = 128,
                    maxMessageSizeBytes = 300_000,
                )
            val state =
                MutableStateFlow(
                    FakeDraftState(
                        pendingAttachments = emptyList(),
                        mmsBudget = initialBudget,
                    ),
                )

            val job =
                recalculateDraftMmsBudget(
                    scope = this,
                    ioDispatcher = Dispatchers.Unconfined,
                    uiState = state,
                    readPendingAttachments = { it.pendingAttachments },
                    readTextBody = { it.textBody },
                    readSubscriptionId = { it.selectedSubscriptionId },
                    withMmsBudget = { current, budget -> current.copy(mmsBudget = budget) },
                    carrierConfigResolver = null,
                    attachmentUriLoader = null,
                    attachmentPreparer = MmsAttachmentPreparer(),
                )

            assertNull(job)
            assertNull(state.value.mmsBudget)
        }

    @Test
    fun recalculateDraftMmsBudget_computesBudgetAndUsesLatestTextBody() =
        runBlocking {
            val attachment =
                DraftMmsAttachment(
                    uri = "content://media/external/images/media/10",
                    contentType = "text/plain",
                    displayName = "note.txt",
                    sizeBytes = 0L,
                )
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment = attachment

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput {
                        started.complete(Unit)
                        runBlocking { gate.await() }
                        return MmsAttachmentInput(
                            contentType = "text/plain",
                            bytes = byteArrayOf(1, 2, 3, 4),
                            filename = "note.txt",
                        )
                    }
                }
            val resolver = fixedCarrierConfigResolver(maxMessageSizeBytes = 300_000)
            val state =
                MutableStateFlow(
                    FakeDraftState(
                        pendingAttachments = listOf(attachment),
                        textBody = "Hi",
                    ),
                )

            val job =
                recalculateDraftMmsBudget(
                    scope = this,
                    ioDispatcher = Dispatchers.Default,
                    uiState = state,
                    readPendingAttachments = { it.pendingAttachments },
                    readTextBody = { it.textBody },
                    readSubscriptionId = { it.selectedSubscriptionId },
                    withMmsBudget = { current, budget -> current.copy(mmsBudget = budget) },
                    carrierConfigResolver = resolver,
                    attachmentUriLoader = loader,
                    attachmentPreparer = MmsAttachmentPreparer(),
                )

            val updatedBody = "Updated longer message body"
            try {
                withTimeout(5_000L) { started.await() }
                state.update { it.copy(textBody = updatedBody) }
                gate.complete(Unit)
                assertNotNull(job)
                withTimeout(5_000L) { job?.join() }
            } finally {
                gate.complete(Unit)
            }

            val budget = state.value.mmsBudget
            assertNotNull(budget)
            assertEquals(300_000, budget?.maxMessageSizeBytes)
            assertEquals(
                (budget?.estimatedAttachmentsBytes ?: 0) + updatedBody.toByteArray(Charsets.UTF_8).size,
                budget?.estimatedTotalBytes,
            )
        }

    @Test
    fun recalculateDraftMmsBudget_ignoresStaleResultWhenAttachmentsChanged() =
        runBlocking {
            val firstAttachment =
                DraftMmsAttachment(
                    uri = "content://media/external/images/media/11",
                    contentType = "text/plain",
                    displayName = "first.txt",
                    sizeBytes = 0L,
                )
            val secondAttachment =
                DraftMmsAttachment(
                    uri = "content://media/external/images/media/12",
                    contentType = "text/plain",
                    displayName = "second.txt",
                    sizeBytes = 8L,
                )
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment = firstAttachment

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput {
                        started.complete(Unit)
                        runBlocking { gate.await() }
                        return MmsAttachmentInput(
                            contentType = "text/plain",
                            bytes = byteArrayOf(1, 2, 3, 4),
                            filename = "first.txt",
                        )
                    }
                }
            val resolver = fixedCarrierConfigResolver(maxMessageSizeBytes = 300_000)
            val state =
                MutableStateFlow(
                    FakeDraftState(
                        pendingAttachments = listOf(firstAttachment),
                        textBody = "Body",
                    ),
                )

            val job =
                recalculateDraftMmsBudget(
                    scope = this,
                    ioDispatcher = Dispatchers.Default,
                    uiState = state,
                    readPendingAttachments = { it.pendingAttachments },
                    readTextBody = { it.textBody },
                    readSubscriptionId = { it.selectedSubscriptionId },
                    withMmsBudget = { current, budget -> current.copy(mmsBudget = budget) },
                    carrierConfigResolver = resolver,
                    attachmentUriLoader = loader,
                    attachmentPreparer = MmsAttachmentPreparer(),
                )

            try {
                withTimeout(5_000L) { started.await() }
                state.update { it.copy(pendingAttachments = listOf(secondAttachment)) }
                gate.complete(Unit)
                withTimeout(5_000L) { job?.join() }
            } finally {
                gate.complete(Unit)
            }

            assertNull(state.value.mmsBudget)
        }

    @Test
    fun refreshExactAlarmCapabilityIntoState_updatesWhenCapabilityChanges() =
        runBlocking {
            val state = MutableStateFlow(FakeDraftState(canScheduleExactAlarms = false))
            val coordinator = FakeCapabilityCoordinator(initialCanExact = false, refreshedCanExact = true)

            val job =
                refreshExactAlarmCapabilityIntoState(
                    scope = this,
                    capabilityCoordinator = coordinator,
                    uiState = state,
                    readCanScheduleExactAlarms = { it.canScheduleExactAlarms },
                    withCanScheduleExactAlarms = { current, canExact ->
                        current.copy(canScheduleExactAlarms = canExact)
                    },
                )
            job.join()

            assertTrue(state.value.canScheduleExactAlarms)
        }

    @Test
    fun refreshExactAlarmCapabilityIntoState_preservesStateInstanceWhenUnchanged() =
        runBlocking {
            val initialState = FakeDraftState(canScheduleExactAlarms = false)
            val state = MutableStateFlow(initialState)
            val coordinator = FakeCapabilityCoordinator(initialCanExact = false, refreshedCanExact = false)

            val job =
                refreshExactAlarmCapabilityIntoState(
                    scope = this,
                    capabilityCoordinator = coordinator,
                    uiState = state,
                    readCanScheduleExactAlarms = { it.canScheduleExactAlarms },
                    withCanScheduleExactAlarms = { current, canExact ->
                        current.copy(canScheduleExactAlarms = canExact)
                    },
                )
            job.join()

            assertFalse(state.value.canScheduleExactAlarms)
            assertSame(initialState, state.value)
        }
}
