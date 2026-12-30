package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TelephonyBatchClearDraftsTest {
    @Test
    fun `clearDrafts with 120 positive thread IDs issues single IN delete and suppresses self observer`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(BatchDraftFakeProvider::class.java, "sms")
            var nowMs = 1_000L
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = testCustodyGuard(context, isSmsRoleHeld = true),
                    backgroundInboxSorter = testNoOpSorter(),
                    ioDispatcher = dispatcher,
                    observerDebounceMs = 0L,
                ).apply {
                    clockMs = { nowMs }
                    draftSuppressionWindowMs = 250L
                }

            var emissions = 0
            val collectJob = backgroundScope.launch(dispatcher) { repo.observeSmsChanges().collect { emissions++ } }
            val smsObserver = Shadows.shadowOf(context.contentResolver).getContentObservers(Telephony.Sms.CONTENT_URI).single()
            provider.onDelete = { _, selection, args ->
                smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
                if (selection?.contains(" IN (") == true) (args?.size ?: 1) - 1 else 1
            }

            val targets = (1L..120L).map { id -> ThreadDraftTarget(threadId = id, fallbackAddress = "+1555000$id") }
            val deleted = repo.clearDrafts(targets)

            assertEquals(120, deleted)
            assertEquals(1, provider.deleteCalls.size)
            val call = provider.deleteCalls.single()
            assertEquals(Telephony.Sms.CONTENT_URI, call.uri)
            assertEquals(
                "${Telephony.Sms.THREAD_ID} IN (${List(120) { "?" }.joinToString(",")}) AND ${Telephony.Sms.TYPE} = ?",
                call.selection,
            )
            assertEquals(121, call.selectionArgs.size)
            assertEquals("1", call.selectionArgs.first())
            assertEquals("120", call.selectionArgs[119])
            assertEquals(Telephony.Sms.MESSAGE_TYPE_DRAFT.toString(), call.selectionArgs.last())
            smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
            assertEquals(0, emissions)

            nowMs += 300L
            smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
            assertEquals(1, emissions)
            collectJob.cancel()
        }

    @Test
    fun `clearDrafts chunks 600 thread IDs and fallback addresses by 500 while deduplicating and skipping invalid entries`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(BatchDraftFakeProvider::class.java, "sms")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = testCustodyGuard(context, isSmsRoleHeld = true),
                    backgroundInboxSorter = testNoOpSorter(),
                    ioDispatcher = dispatcher,
                    observerDebounceMs = 0L,
                )
            provider.onDelete = { _, _, args -> (args?.size ?: 1) - 1 }

            val targets =
                buildList {
                    for (id in 1L..600L) {
                        add(ThreadDraftTarget(threadId = id, fallbackAddress = "+1555$id"))
                    }
                    // Duplicate positive thread ID and invalid entries must be deduplicated / skipped
                    add(ThreadDraftTarget(threadId = 42L, fallbackAddress = "+155542"))
                    add(ThreadDraftTarget(threadId = -1L, fallbackAddress = "   "))
                    add(ThreadDraftTarget(threadId = 0L, fallbackAddress = null))
                    // Fallback-only targets (threadId <= 0L)
                    add(ThreadDraftTarget(threadId = -1L, fallbackAddress = " +15559990001 "))
                    add(ThreadDraftTarget(threadId = 0L, fallbackAddress = "+15559990001"))
                    add(ThreadDraftTarget(threadId = -1L, fallbackAddress = "AD-BANK"))
                }

            val deleted = repo.clearDrafts(targets)

            assertEquals(602, deleted)
            assertEquals(3, provider.deleteCalls.size)
            assertEquals(501, provider.deleteCalls[0].selectionArgs.size)
            assertTrue(
                provider.deleteCalls[0]
                    .selection
                    .orEmpty()
                    .startsWith("${Telephony.Sms.THREAD_ID} IN ("),
            )
            assertEquals(101, provider.deleteCalls[1].selectionArgs.size)
            assertTrue(
                provider.deleteCalls[1]
                    .selection
                    .orEmpty()
                    .startsWith("${Telephony.Sms.THREAD_ID} IN ("),
            )
            assertEquals(3, provider.deleteCalls[2].selectionArgs.size)
            assertEquals(
                "${Telephony.Sms.ADDRESS} IN (?,?) AND ${Telephony.Sms.TYPE} = ?",
                provider.deleteCalls[2].selection,
            )
            assertEquals(
                listOf("+15559990001", "AD-BANK", Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()),
                provider.deleteCalls[2].selectionArgs,
            )
        }

    @Test
    fun `clearDrafts falls back per item on IllegalArgumentException and SQLiteException and sums deleted rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(BatchDraftFakeProvider::class.java, "sms")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = testCustodyGuard(context, isSmsRoleHeld = true),
                    backgroundInboxSorter = testNoOpSorter(),
                    ioDispatcher = dispatcher,
                    observerDebounceMs = 0L,
                )

            provider.onDelete = { _, selection, _ ->
                when {
                    selection?.startsWith("${Telephony.Sms.THREAD_ID} IN (") == true ->
                        throw IllegalArgumentException("IN clause rejected for thread_id")
                    selection?.startsWith("${Telephony.Sms.ADDRESS} IN (") == true ->
                        throw SQLiteException("IN clause rejected for address")
                    else -> 2
                }
            }

            val targets =
                listOf(
                    ThreadDraftTarget(threadId = 10L, fallbackAddress = "+15550010"),
                    ThreadDraftTarget(threadId = 20L, fallbackAddress = "+15550020"),
                    ThreadDraftTarget(threadId = -1L, fallbackAddress = "+15550030"),
                    ThreadDraftTarget(threadId = 0L, fallbackAddress = "AD-ALERT"),
                )

            val deleted = repo.clearDrafts(targets)

            assertEquals(8, deleted)
            // 1 failed thread IN + 2 single thread deletes + 1 failed address IN + 2 single address deletes
            assertEquals(6, provider.deleteCalls.size)
            assertEquals("${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ?", provider.deleteCalls[1].selection)
            assertEquals("${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ?", provider.deleteCalls[2].selection)
            assertEquals("${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ?", provider.deleteCalls[4].selection)
            assertEquals("${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ?", provider.deleteCalls[5].selection)
        }

    @Test
    fun `clearDrafts skips IPC when custody is denied and reduces 500-thread deletes from 500 IPCs to 1`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(BatchDraftFakeProvider::class.java, "sms")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val targets500 = (1L..500L).map { id -> ThreadDraftTarget(threadId = id, fallbackAddress = "+1555$id") }

            var custodyChecks = 0
            val deniedRepo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = testCustodyGuard(context, isSmsRoleHeld = false, onCheck = { custodyChecks++ }),
                    backgroundInboxSorter = testNoOpSorter(),
                    ioDispatcher = dispatcher,
                    observerDebounceMs = 0L,
                )
            assertEquals(0, deniedRepo.clearDrafts(targets500))
            assertEquals(0, provider.deleteCalls.size)
            assertEquals(1, custodyChecks)

            val allowedRepo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = testCustodyGuard(context, isSmsRoleHeld = true),
                    backgroundInboxSorter = testNoOpSorter(),
                    ioDispatcher = dispatcher,
                    observerDebounceMs = 0L,
                )
            provider.onDelete = { _, _, args -> (args?.size ?: 1) - 1 }

            val batchDeleted = allowedRepo.clearDrafts(targets500)
            val batchDeleteCalls = provider.deleteCalls.size

            provider.deleteCalls.clear()
            var sequentialDeleted = 0
            for (target in targets500) {
                sequentialDeleted += allowedRepo.clearDraft(target.threadId, target.fallbackAddress)
            }
            val sequentialDeleteCalls = provider.deleteCalls.size

            assertEquals(500, batchDeleted)
            assertEquals(500, sequentialDeleted)
            assertEquals(1, batchDeleteCalls)
            assertEquals(500, sequentialDeleteCalls)
        }

    data class RecordedDeleteCall(
        val uri: Uri,
        val selection: String?,
        val selectionArgs: List<String>,
    )

    class BatchDraftFakeProvider : ContentProvider() {
        val deleteCalls = mutableListOf<RecordedDeleteCall>()
        var onDelete: (Uri, String?, Array<out String>?) -> Int = { _, _, _ -> 1 }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleteCalls += RecordedDeleteCall(uri, selection, selectionArgs?.toList().orEmpty())
            return onDelete(uri, selection, selectionArgs)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }
}

private fun testCustodyGuard(
    context: Context,
    isSmsRoleHeld: Boolean,
    onCheck: () -> Unit = {},
): TelephonyAccessGuard {
    val onboardingStore =
        object : OnboardingStateStore {
            override val completionState: StateFlow<OnboardingCompletionState> =
                MutableStateFlow(OnboardingCompletionState.Completed)

            override suspend fun markOnboardingCompleted() = Unit
        }
    val roleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean {
                onCheck()
                return isSmsRoleHeld
            }

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
    return TelephonyAccessGuard(onboardingStore, roleController)
}

private fun testNoOpSorter(): BackgroundInboxSorter =
    object : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }
