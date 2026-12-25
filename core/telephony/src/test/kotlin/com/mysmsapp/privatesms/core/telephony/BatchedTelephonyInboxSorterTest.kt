package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BatchedTelephonyInboxSorterTest {
    @Test
    fun `loadThreadsReadOnly ingests in batches, scores with JointSmsScorer under 20ms per SMS, and respects TelephonyAccessGuard`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(BatchFakeSmsProvider::class.java, "sms")
            val nowMs = System.currentTimeMillis()
            provider.rows.clear()
            for (i in 1..12) {
                provider.rows +=
                    BatchFakeSmsRow(
                        id = i.toLong(),
                        threadId = (i % 3 + 1).toLong(),
                        address =
                            when (i % 3) {
                                0 -> "AX-HDFCBK-S"
                                1 -> "JD-OFFERS-P"
                                else -> "+919876543210"
                            },
                        body =
                            when (i % 3) {
                                0 -> "INR 500.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. RRN 6340112233$i"
                                1 -> "Mega festive sale! Flat 50% off today only. Shop now!"
                                else -> "Hey, reaching home in 10 minutes."
                            },
                        dateMs = nowMs - (12 - i) * 10_000L,
                    )
            }

            val onboardingStore = FakeOnboardingStore(OnboardingCompletionState.Incomplete)
            val roleController = FakeRoleController(held = false)
            val guard = TelephonyAccessGuard(onboardingStore, roleController)

            val recordedBatches = mutableListOf<Int>()
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        recordedBatches += messages.size
                        return emptyMap()
                    }
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = ingestor,
                    batchSize = 5,
                )

            // Guardrail: zero reads before onboarding completes / ROLE_SMS held
            val blocked = loader.loadThreadsReadOnly()
            assertTrue("Must return empty when unauthorized", blocked.isEmpty())
            assertTrue("Must invoke zero batch ingestions when unauthorized", recordedBatches.isEmpty())

            // Authorize onboarding + ROLE_SMS
            onboardingStore.state.value = OnboardingCompletionState.Completed
            roleController.held = true

            val progressUpdates = mutableListOf<Pair<Int, Int>>()
            val startNanos = System.nanoTime()
            val threads =
                loader.loadThreadsReadOnly { processed, total ->
                    progressUpdates += processed to total
                }
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            val msPerMsg = elapsedMs / 12.0

            assertEquals(listOf(5, 5, 2), recordedBatches)
            assertEquals(listOf(5 to 12, 10 to 12, 12 to 12), progressUpdates)
            assertEquals(3, threads.size)
            assertEquals(
                SmsCategory.TRANSACTIONS,
                threads.first { it.senderAddress == "AX-HDFCBK-S" }.category,
            )
            assertEquals(
                SmsCategory.PROMOTIONS,
                threads.first { it.senderAddress == "JD-OFFERS-P" }.category,
            )
            assertTrue(
                "Loaded threads must expose latestMessageId (sms:<id>) and outbound flag",
                threads.all { it.latestMessageId?.startsWith("sms:") == true && it.isLatestMessageOutbound == false },
            )
            assertTrue("Per-message scoring ($msPerMsg ms) must stay under 20 ms", msPerMsg < 20.0)
        }

    @Test
    fun `isOutboundSmsType and isOutboundMmsBox classify inbound vs outbound directions accurately`() {
        assertEquals(false, ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_INBOX))
        assertEquals(false, ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_DRAFT))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_SENT))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_OUTBOX))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_FAILED))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(Telephony.Sms.MESSAGE_TYPE_QUEUED))

        assertEquals(false, ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(Telephony.Mms.MESSAGE_BOX_INBOX))
        assertEquals(false, ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(Telephony.Mms.MESSAGE_BOX_DRAFTS))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(Telephony.Mms.MESSAGE_BOX_SENT))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(Telephony.Mms.MESSAGE_BOX_OUTBOX))
        assertEquals(true, ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(Telephony.Mms.MESSAGE_BOX_FAILED))
    }
}

private class FakeOnboardingStore(
    initial: OnboardingCompletionState,
) : OnboardingStateStore {
    val state = MutableStateFlow(initial)
    override val completionState: StateFlow<OnboardingCompletionState> = state

    override fun completionStateSync(): OnboardingCompletionState = state.value

    override suspend fun markOnboardingCompleted() {
        state.value = OnboardingCompletionState.Completed
    }

    override suspend fun resetOnboarding() {
        state.value = OnboardingCompletionState.Incomplete
    }
}

private class FakeRoleController(
    var held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleHeld(): Boolean = held

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

    override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
}

data class BatchFakeSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
)

class BatchFakeSmsProvider : ContentProvider() {
    val rows = mutableListOf<BatchFakeSmsRow>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            projection ?: arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            cursor.addRow(
                cols
                    .map { col ->
                        when (col) {
                            Telephony.Sms._ID -> row.id
                            Telephony.Sms.THREAD_ID -> row.threadId
                            Telephony.Sms.ADDRESS -> row.address
                            Telephony.Sms.BODY -> row.body
                            Telephony.Sms.DATE -> row.dateMs
                            Telephony.Sms.DATE_SENT -> row.dateMs
                            Telephony.Sms.READ -> 1
                            Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
                            Telephony.Sms.SUBSCRIPTION_ID -> 1
                            else -> null
                        }
                    }.toTypedArray<Any?>(),
            )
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
