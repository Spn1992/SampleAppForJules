package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShortcutProjectionAndTrashLookupDaoTest {
    @Test
    fun getDirectShareSummaries_returnsNarrowOrderedProjectionAndDefaultFallbackMatches() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val now = 1_760_000_000_000L
                val rows =
                    listOf(
                        sampleSummaryEntity(threadId = 10L, sender = "+15550010", snippet = "Older", isMms = false, ts = now),
                        sampleSummaryEntity(threadId = 20L, sender = "+15550020", snippet = "Newer MMS", isMms = true, ts = now + 5_000L),
                    )
                db.inboxThreadSummaryDao().upsertAll(rows)

                val roomProjections = db.inboxThreadSummaryDao().getDirectShareSummaries()
                assertEquals(
                    listOf(
                        DirectShareThreadSummaryProjection(
                            threadId = 20L,
                            senderAddress = "+15550020",
                            snippet = "Newer MMS",
                            latestMessageIsMms = true,
                            timestampEpochMs = now + 5_000L,
                        ),
                        DirectShareThreadSummaryProjection(
                            threadId = 10L,
                            senderAddress = "+15550010",
                            snippet = "Older",
                            latestMessageIsMms = false,
                            timestampEpochMs = now,
                        ),
                    ),
                    roomProjections,
                )

                val fakeDao =
                    object : InboxThreadSummaryDao {
                        override suspend fun getAll(): List<InboxThreadSummaryEntity> = rows.sortedByDescending { it.timestampEpochMs }

                        override suspend fun countAll(): Int = rows.size

                        override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) = Unit

                        override suspend fun updateUnreadCount(
                            threadKey: String,
                            unreadCount: Int,
                            updatedAtEpochMs: Long,
                        ) = Unit

                        override suspend fun clearAll() = Unit
                    }
                assertEquals(roomProjections, fakeDao.getDirectShareSummaries())
            } finally {
                db.close()
            }
        }

    @Test
    fun isThreadOrNormalizedAddressesTrashed_matchesOnlyTrashOwnedByThreadIdOrNormalizedAddressIncludingChunks() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val now = 1_760_000_000_000L
                val dao = db.vaultTrashDao()
                dao.insertMessageMetas(
                    listOf(
                        sampleMeta(threadId = 101L, address = "+1 (555) 111-0101", state = MessageStorageState.TRASH_OWNED, ts = now),
                        sampleMeta(threadId = 102L, address = "+1 (555) 111-0102", state = MessageStorageState.VAULT_OWNED, ts = now),
                        sampleMeta(threadId = 103L, address = "+1 (555) 111-0103", state = MessageStorageState.PROVIDER_BACKED, ts = now),
                    ),
                )

                val trashedNormalized = SenderAddressNormalizer.DEFAULT.normalize("+15551110101")
                val vaultedNormalized = SenderAddressNormalizer.DEFAULT.normalize("+15551110102")
                val activeNormalized = SenderAddressNormalizer.DEFAULT.normalize("+15551110103")

                assertTrue(dao.isThreadOrNormalizedAddressesTrashed(threadId = 101L, normalizedAddresses = emptyList()))
                assertTrue(dao.isThreadOrNormalizedAddressesTrashed(threadId = null, normalizedAddresses = listOf(trashedNormalized)))
                assertTrue(dao.isThreadOrNormalizedAddressesTrashed(threadId = 999L, normalizedAddresses = listOf(trashedNormalized)))
                assertFalse(dao.isThreadOrNormalizedAddressesTrashed(threadId = 102L, normalizedAddresses = listOf(vaultedNormalized)))
                assertFalse(dao.isThreadOrNormalizedAddressesTrashed(threadId = 103L, normalizedAddresses = listOf(activeNormalized)))
                assertFalse(dao.isThreadOrNormalizedAddressesTrashed(threadId = -1L, normalizedAddresses = emptyList()))

                // Verify >500 chunked lookup path
                val largeList = (1..520).map { "+1555999%04d".format(it) } + trashedNormalized
                assertTrue(dao.isThreadOrNormalizedAddressesTrashed(threadId = null, normalizedAddresses = largeList))
                val largeNonMatchList = (1..520).map { "+1555888%04d".format(it) }
                assertFalse(dao.isThreadOrNormalizedAddressesTrashed(threadId = null, normalizedAddresses = largeNonMatchList))
            } finally {
                db.close()
            }
        }

    private fun sampleSummaryEntity(
        threadId: Long,
        sender: String,
        snippet: String,
        isMms: Boolean,
        ts: Long,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread:$threadId",
            threadId = threadId,
            latestMessageRowId = threadId * 10L,
            latestMessageIsMms = isMms,
            senderAddress = sender,
            snippet = snippet,
            timestampEpochMs = ts,
            latestMessageIsRead = true,
            subId = -1,
            mmsDownloadState = "DOWNLOADED",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = ts,
        )

    private fun sampleMeta(
        threadId: Long,
        address: String,
        state: MessageStorageState,
        ts: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            protocol = MessageProtocol.SMS,
            providerMessageId = threadId * 100L,
            threadId = threadId,
            address = address,
            displayTitle = address,
            previewSummary = "Preview",
            isRead = true,
            timestampMillis = ts,
            storageState = state,
            createdAtMillis = ts,
            updatedAtMillis = ts,
        )
}
