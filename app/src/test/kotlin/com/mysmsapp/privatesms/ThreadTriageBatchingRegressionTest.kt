package com.mysmsapp.privatesms

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadTriageBatchingRegressionTest {
    @Test
    fun `triage reads avoid getAll and multi-thread undo batches deletes`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val realDao = db.threadTriageStateDao()
                val spy = CountingThreadTriageStateDao(realDao)
                seedInitialStates(realDao)

                val unarchived =
                    autoUnarchiveThreadsWithNewActivityInDao(
                        dao = spy,
                        archivedThreads =
                            listOf(
                                sampleThread(
                                    threadKey = "thread:archived",
                                    threadId = 2L,
                                    timestampEpochMs = 2_000L,
                                    isArchived = true,
                                ),
                            ),
                        now = 3_000L,
                    )
                assertTrue(unarchived)
                assertEquals(0, spy.getAllCalls.get())
                assertEquals(1, spy.getByKeysChunkCalls.get())
                assertFalse(realDao.getByThreadKey("thread:archived")!!.isArchived)

                val targets =
                    listOf(
                        sampleThread(threadKey = "thread:existing", threadId = 1L, timestampEpochMs = 2_000L),
                        sampleThread(threadKey = "thread:new1", threadId = 3L, timestampEpochMs = 2_000L),
                        sampleThread(threadKey = "thread:new2", threadId = 4L, timestampEpochMs = 2_000L),
                    )
                val snapshots =
                    updateThreadTriageFlagsInDao(dao = spy, threads = targets, now = 4_000L) { entity, now ->
                        entity.copy(isPinned = true, pinnedAtMillis = now, updatedAtMillis = now)
                    }
                assertEquals(0, spy.getAllCalls.get())
                assertEquals(2, spy.getByKeysChunkCalls.get())
                assertEquals(3, snapshots.size)
                assertTrue(snapshots[0].second?.isStarred == true)
                assertNull(snapshots[1].second)
                assertNull(snapshots[2].second)

                restoreThreadTriageSnapshotsInDao(dao = spy, previous = snapshots)
                assertEquals(1, spy.batchDeleteCalls.get())
                assertEquals(1, spy.batchDeleteChunkCalls.get())
                assertNull(realDao.getByThreadKey("thread:new1"))
                assertNull(realDao.getByThreadKey("thread:new2"))
                assertFalse(realDao.getByThreadKey("thread:existing")!!.isPinned)
                assertTrue(realDao.getByThreadKey("thread:existing")!!.isStarred)
                assertTrue(realDao.getByThreadKey("thread:unrelated")!!.isMuted)
            } finally {
                db.close()
            }
        }

    @Test
    fun `autoUnarchiveThreadsWithNewActivityInDao keeps archived threads archived when keepArchivedChatsArchived is enabled`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val realDao = db.threadTriageStateDao()
                val spy = CountingThreadTriageStateDao(realDao)
                seedInitialStates(realDao)

                val archivedThreads =
                    listOf(
                        sampleThread(
                            threadKey = "thread:archived",
                            threadId = 2L,
                            timestampEpochMs = 2_000L,
                            isArchived = true,
                        ),
                    )

                val unarchivedWhenEnabled =
                    autoUnarchiveThreadsWithNewActivityInDao(
                        dao = spy,
                        archivedThreads = archivedThreads,
                        now = 3_000L,
                        keepArchivedChatsArchived = true,
                    )
                assertFalse(unarchivedWhenEnabled)
                assertEquals(0, spy.getAllCalls.get())
                assertEquals(0, spy.getByKeysChunkCalls.get())
                assertTrue(realDao.getByThreadKey("thread:archived")!!.isArchived)

                val unarchivedWhenDisabled =
                    autoUnarchiveThreadsWithNewActivityInDao(
                        dao = spy,
                        archivedThreads = archivedThreads,
                        now = 4_000L,
                        keepArchivedChatsArchived = false,
                    )
                assertTrue(unarchivedWhenDisabled)
                assertEquals(1, spy.getByKeysChunkCalls.get())
                assertFalse(realDao.getByThreadKey("thread:archived")!!.isArchived)
            } finally {
                db.close()
            }
        }

    private suspend fun seedInitialStates(dao: ThreadTriageStateDao) {
        dao.upsertAll(
            listOf(
                ThreadTriageStateEntity(
                    threadKey = "thread:existing",
                    isPinned = false,
                    isStarred = true,
                    updatedAtMillis = 1_000L,
                ),
                ThreadTriageStateEntity(
                    threadKey = "thread:archived",
                    isArchived = true,
                    updatedAtMillis = 1_000L,
                ),
                ThreadTriageStateEntity(
                    threadKey = "thread:unrelated",
                    isMuted = true,
                    updatedAtMillis = 1_000L,
                ),
            ),
        )
    }

    private fun sampleThread(
        threadKey: String,
        threadId: Long,
        timestampEpochMs: Long,
        isArchived: Boolean = false,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = threadId,
            senderAddress = "+1555000$threadId",
            displayTitle = "Sender $threadId",
            avatarInitials = "S$threadId",
            snippet = "Latest message",
            timestampEpochMs = timestampEpochMs,
            formattedTimestamp = "10:00 AM",
            category = SmsCategory.PERSONAL,
            unreadCount = 0,
            isMms = false,
            isOtp = false,
            isArchived = isArchived,
        )

    private class CountingThreadTriageStateDao(
        private val delegate: ThreadTriageStateDao,
    ) : ThreadTriageStateDao by delegate {
        val getAllCalls = AtomicInteger(0)
        val getByKeysChunkCalls = AtomicInteger(0)
        val batchDeleteCalls = AtomicInteger(0)
        val batchDeleteChunkCalls = AtomicInteger(0)

        override suspend fun getAll(): List<ThreadTriageStateEntity> {
            getAllCalls.incrementAndGet()
            return delegate.getAll()
        }

        override suspend fun getByThreadKeysChunk(threadKeys: List<String>): List<ThreadTriageStateEntity> {
            getByKeysChunkCalls.incrementAndGet()
            return delegate.getByThreadKeysChunk(threadKeys)
        }

        override suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadTriageStateEntity> {
            if (threadKeys.isEmpty()) return emptyList()
            return threadKeys.distinct().chunked(500).flatMap { chunk -> getByThreadKeysChunk(chunk) }
        }

        override suspend fun getByThreadKeysMap(threadKeys: List<String>): Map<String, ThreadTriageStateEntity> =
            getByThreadKeys(threadKeys).associateBy { it.threadKey }

        override suspend fun deleteByThreadKeysChunk(threadKeys: List<String>): Int {
            batchDeleteChunkCalls.incrementAndGet()
            return delegate.deleteByThreadKeysChunk(threadKeys)
        }

        override suspend fun deleteByThreadKeys(threadKeys: List<String>): Int {
            batchDeleteCalls.incrementAndGet()
            if (threadKeys.isEmpty()) return 0
            var deleted = 0
            for (chunk in threadKeys.distinct().chunked(500)) {
                deleted += deleteByThreadKeysChunk(chunk)
            }
            return deleted
        }
    }
}
