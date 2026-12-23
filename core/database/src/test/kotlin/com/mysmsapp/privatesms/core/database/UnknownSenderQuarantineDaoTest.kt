package com.mysmsapp.privatesms.core.database

import android.app.Application
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class UnknownSenderQuarantineDaoTest {
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "unknown_sender_quarantine_dao_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `RoomInboxThreadSummaryDao hasOutboundParticipation uses indexed threadId and threadKey lookups`() =
        runTest {
            val dao = database.inboxThreadSummaryDao()
            dao.upsertAll(
                listOf(
                    summaryEntity(
                        threadKey = "thread:10",
                        threadId = 10L,
                        senderAddress = "+919800001010",
                        hasOutboundMessage = true,
                        latestMessageIsOutbound = false,
                    ),
                    summaryEntity(
                        threadKey = "thread:11",
                        threadId = 11L,
                        senderAddress = "+919800001011",
                        hasOutboundMessage = null,
                        latestMessageIsOutbound = true,
                    ),
                    summaryEntity(
                        threadKey = "thread:12",
                        threadId = 12L,
                        senderAddress = "+919800001012",
                        hasOutboundMessage = false,
                        latestMessageIsOutbound = false,
                    ),
                    summaryEntity(
                        threadKey = "sender:+919800001013",
                        threadId = 0L,
                        senderAddress = "+919800001013",
                        hasOutboundMessage = true,
                        latestMessageIsOutbound = false,
                    ),
                ),
            )

            assertTrue(dao.hasOutboundParticipation(threadId = 10L, senderAddress = "+919800001010"))
            assertTrue(dao.hasOutboundParticipation(threadId = 11L, senderAddress = "+919800001011"))
            assertFalse(dao.hasOutboundParticipation(threadId = 12L, senderAddress = "+919800001012"))
            assertTrue(
                dao.hasOutboundParticipation(
                    threadId = null,
                    senderAddress = "+919800001013",
                    normalizedSender = "+919800001013",
                ),
            )
            assertTrue(
                dao.hasOutboundParticipation(
                    threadId = null,
                    senderAddress = "+919800001010",
                    normalizedSender = "+919800001010",
                ),
            )
            assertFalse(dao.hasOutboundParticipation(threadId = 999L, senderAddress = "+919800009999"))
        }

    @Test
    fun `ThreadTriageStateDao clearArchivedAndMutedForThreadKeys clears only rows with both flags set and preserves pin and star`() =
        runTest {
            val triageDao = database.threadTriageStateDao()
            triageDao.upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:1",
                        isPinned = true,
                        pinnedAtMillis = 123L,
                        isStarred = true,
                        isArchived = true,
                        isMuted = true,
                        updatedAtMillis = 1_000L,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:2",
                        isArchived = true,
                        isMuted = false,
                        updatedAtMillis = 1_000L,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:3",
                        isArchived = false,
                        isMuted = true,
                        updatedAtMillis = 1_000L,
                    ),
                ),
            )

            val updatedCount =
                triageDao.clearArchivedAndMutedForThreadKeys(
                    threadKeys = listOf("thread:1", "thread:2", "thread:3"),
                    updatedAtMillis = 5_000L,
                )

            assertEquals(1, updatedCount)
            val row1 = triageDao.getByThreadKey("thread:1")
            assertNotNull(row1)
            assertFalse(row1!!.isArchived)
            assertFalse(row1.isMuted)
            assertTrue(row1.isPinned)
            assertEquals(123L, row1.pinnedAtMillis)
            assertTrue(row1.isStarred)
            assertEquals(5_000L, row1.updatedAtMillis)

            val row2 = triageDao.getByThreadKey("thread:2")!!
            assertTrue(row2.isArchived)
            assertFalse(row2.isMuted)
            assertEquals(1_000L, row2.updatedAtMillis)

            val row3 = triageDao.getByThreadKey("thread:3")!!
            assertFalse(row3.isArchived)
            assertTrue(row3.isMuted)
            assertEquals(1_000L, row3.updatedAtMillis)
        }

    private fun summaryEntity(
        threadKey: String,
        threadId: Long,
        senderAddress: String,
        hasOutboundMessage: Boolean?,
        latestMessageIsOutbound: Boolean?,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = threadId + 1L,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Snippet",
            timestampEpochMs = 1_750_000_000_000L,
            latestMessageIsRead = true,
            subId = 1,
            mmsDownloadState = "NOT_APPLICABLE",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = 1_750_000_000_000L,
            latestMessageIsOutbound = latestMessageIsOutbound,
            hasOutboundMessage = hasOutboundMessage,
        )
}
