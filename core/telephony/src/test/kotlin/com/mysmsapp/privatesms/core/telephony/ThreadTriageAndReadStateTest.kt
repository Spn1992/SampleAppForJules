package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThreadTriageAndReadStateTest {
    @Test
    @Suppress("LongMethod")
    fun `loadThreadsReadOnly joins encrypted triage flags and sorts pinned threads above newer unpinned threads`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(TriageFakeSmsProvider::class.java, "sms")
            provider.rows.clear()
            provider.updateCalls = 0
            val now = 1_765_500_000_000L
            // Thread 1: oldest, will be pinned
            provider.rows += TriageSmsRow(1L, 10L, "+919800000001", "Hey from Maa", now - 300_000L, read = 0)
            provider.rows += TriageSmsRow(2L, 10L, "+919800000001", "Call when free", now - 290_000L, read = 0)
            // Thread 2: middle, will be starred
            provider.rows += TriageSmsRow(3L, 20L, "AX-HDFCBK-S", "INR 250.00 debited via UPI", now - 100_000L, read = 1)
            // Thread 3: newest, will be archived
            provider.rows += TriageSmsRow(4L, 30L, "JD-OFFERS-P", "50% off festive sale today", now, read = 0)

            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val triageDao = db.threadTriageStateDao()
                triageDao.upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:10",
                        isPinned = true,
                        pinnedAtMillis = now + 50L,
                        isStarred = false,
                        isArchived = false,
                        updatedAtMillis = now + 50L,
                    ),
                )
                triageDao.upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:20",
                        isPinned = false,
                        pinnedAtMillis = 0L,
                        isStarred = true,
                        isArchived = false,
                        updatedAtMillis = now + 60L,
                    ),
                )
                triageDao.upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:30",
                        isPinned = false,
                        pinnedAtMillis = 0L,
                        isStarred = false,
                        isArchived = true,
                        updatedAtMillis = now + 70L,
                    ),
                )

                val onboardingStore = TriageFakeOnboardingStore(OnboardingCompletionState.Completed)
                val roleController = TriageFakeRoleController(held = true)
                val guard = TelephonyAccessGuard(onboardingStore, roleController)
                val loader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = guard,
                        ioDispatcher = StandardTestDispatcher(testScheduler),
                        threadTriageStateDao = triageDao,
                    )

                val threads = loader.loadThreadsReadOnly()
                assertEquals(3, threads.size)

                // Pinned thread (10) MUST sort first despite being oldest
                assertEquals("thread:10", threads[0].threadKey)
                assertTrue(threads[0].isPinned)
                assertFalse(threads[0].isStarred)
                assertFalse(threads[0].isArchived)
                assertEquals(2, threads[0].unreadCount)

                // Next is newest unpinned thread (30, archived)
                assertEquals("thread:30", threads[1].threadKey)
                assertFalse(threads[1].isPinned)
                assertTrue(threads[1].isArchived)
                assertEquals(1, threads[1].unreadCount)

                // Last is middle unpinned thread (20, starred)
                assertEquals("thread:20", threads[2].threadKey)
                assertFalse(threads[2].isPinned)
                assertTrue(threads[2].isStarred)
                assertFalse(threads[2].isArchived)
                assertEquals(0, threads[2].unreadCount)
            } finally {
                db.close()
            }
        }

    @Test
    fun `markThreadAsRead and markThreadAsUnread respect ROLE_SMS and update unreadCount on reload`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val provider = Robolectric.setupContentProvider(TriageFakeSmsProvider::class.java, "sms")
            provider.rows.clear()
            provider.updateCalls = 0
            val now = 1_765_500_000_000L
            provider.rows += TriageSmsRow(1L, 10L, "+919800000001", "Message 1", now - 10_000L, read = 0)
            provider.rows += TriageSmsRow(2L, 10L, "+919800000001", "Message 2", now, read = 0)

            val onboardingStore = TriageFakeOnboardingStore(OnboardingCompletionState.Completed)
            val roleController = TriageFakeRoleController(held = false)
            val guard = TelephonyAccessGuard(onboardingStore, roleController)
            val dispatcher = StandardTestDispatcher(testScheduler)
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = dispatcher,
                )
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = guard,
                    backgroundInboxSorter =
                        DefaultBackgroundInboxSorter(
                            onboardingStateStore = onboardingStore,
                            smsRoleController = roleController,
                            accessGuard = guard,
                            inboxCounter =
                                object : TelephonyInboxCounter {
                                    override suspend fun countInboxMessagesReadOnly(): Int = provider.rows.size
                                },
                            ioDispatcher = dispatcher,
                            threadLoader = loader,
                        ),
                    ioDispatcher = dispatcher,
                )

            // ROLE_SMS NOT held -> write must be rejected cleanly with zero provider updates
            assertEquals(0, repo.markThreadAsRead(threadId = 10L, fallbackAddress = "+919800000001"))
            assertEquals(0, repo.markThreadAsUnread(threadId = 10L, fallbackAddress = "+919800000001"))
            assertEquals(0, provider.updateCalls)

            // Grant ROLE_SMS -> mark read updates READ=1 and reload shows unreadCount = 0
            roleController.held = true
            assertEquals(2, loader.loadThreadsReadOnly().single().unreadCount)

            assertTrue(repo.markThreadAsRead(threadId = 10L, fallbackAddress = "+919800000001") > 0)
            assertEquals(0, loader.loadThreadsReadOnly().single().unreadCount)

            // Mark unread updates latest message READ=0 and reload shows unreadCount = 1
            assertTrue(repo.markThreadAsUnread(threadId = 10L, fallbackAddress = "+919800000001") > 0)
            assertEquals(1, loader.loadThreadsReadOnly().single().unreadCount)
        }
}

data class TriageSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    var read: Int,
)

class TriageFakeSmsProvider : ContentProvider() {
    val rows = mutableListOf<TriageSmsRow>()
    var updateCalls: Int = 0

    override fun onCreate(): Boolean = true

    @Suppress("CyclomaticComplexMethod")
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
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
            )
        var filtered =
            if (selection?.contains(Telephony.Sms.THREAD_ID) == true && selectionArgs?.isNotEmpty() == true) {
                val tid = selectionArgs[0].toLongOrNull()
                rows.filter { it.threadId == tid }
            } else {
                rows.toList()
            }
        if (selection?.contains("${Telephony.Sms.READ} = 0") == true) {
            filtered = filtered.filter { it.read == 0 }
        }
        val ordered =
            if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
                filtered.sortedByDescending { it.dateMs }
            } else {
                filtered.sortedBy { it.dateMs }
            }
        val cursor = MatrixCursor(cols)
        for (row in ordered) {
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        Telephony.Sms._ID -> row.id
                        Telephony.Sms.THREAD_ID -> row.threadId
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.BODY -> row.body
                        Telephony.Sms.DATE -> row.dateMs
                        Telephony.Sms.READ -> row.read
                        Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
                        else -> null
                    }
                },
            )
        }
        return cursor
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        updateCalls++
        val newRead = values?.getAsInteger(Telephony.Sms.READ) ?: return 0
        var count = 0
        val uriRowId = uri.lastPathSegment?.toLongOrNull()
        val threadTarget =
            if (selection?.contains(Telephony.Sms.THREAD_ID) == true) {
                selectionArgs?.firstOrNull()?.toLongOrNull()
            } else {
                null
            }
        val idTarget =
            when {
                uriRowId != null -> uriRowId
                threadTarget == null && selection?.contains(Telephony.Sms._ID) == true ->
                    selectionArgs?.firstOrNull()?.toLongOrNull()
                else -> null
            }
        for (row in rows) {
            val matches =
                when {
                    threadTarget != null -> row.threadId == threadTarget
                    idTarget != null -> row.id == idTarget
                    else -> false
                }
            if (matches) {
                row.read = newRead
                count++
            }
        }
        return count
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
}

private class TriageFakeOnboardingStore(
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

private class TriageFakeRoleController(
    var held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms.test"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = held

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}
