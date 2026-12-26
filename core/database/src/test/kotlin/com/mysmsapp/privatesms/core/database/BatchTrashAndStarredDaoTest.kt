package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BatchTrashAndStarredDaoTest {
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

    @Test
    fun `StarredMessageDao unstarAll deletes batches over 500 IDs while preserving unmentioned rows`() =
        runTest {
            val starredDao = db.starredMessageDao()
            val now = 1_765_600_000_000L
            val allEntities =
                (1..620).map { idx ->
                    StarredMessageEntity(
                        messageId = "sms:$idx",
                        starredAtEpochMillis = now + idx,
                    )
                }
            starredDao.starAll(allEntities)
            assertEquals(620, starredDao.getStarredMessageIds().size)

            val toUnstar = (1..550).map { "sms:$it" } + listOf("sms:1", "sms:2")
            starredDao.unstarAll(toUnstar)

            val remaining = starredDao.getStarredMessageIds().toSet()
            assertEquals(70, remaining.size)
            assertTrue((551..620).all { "sms:$it" in remaining })
            assertTrue((1..550).none { "sms:$it" in remaining })
        }

    @Test
    fun `StarredMessageDao scoped helpers return empty immediately on empty input`() =
        runTest {
            val starredDao = db.starredMessageDao()
            starredDao.star(StarredMessageEntity("sms:1", 1_765_600_000_000L))

            assertTrue(starredDao.getStarredMessageIdsFor(emptyList()).isEmpty())
            assertTrue(starredDao.observeStarredMessageIdsFor(emptyList()).first().isEmpty())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `StarredMessageDao scoped helpers filter to requested IDs and react to in-scope updates`() =
        runTest {
            val starredDao = db.starredMessageDao()
            val now = 1_765_600_000_000L
            starredDao.starAll(
                listOf(
                    StarredMessageEntity("sms:10", now + 1),
                    StarredMessageEntity("sms:99", now + 2),
                ),
            )

            val scopedIds = listOf("sms:10", "sms:11", "sms:10")
            assertEquals(setOf("sms:10"), starredDao.getStarredMessageIdsFor(scopedIds))

            val emissions = mutableListOf<Set<String>>()
            val collectJob =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    starredDao.observeStarredMessageIdsFor(scopedIds).collect { emissions += it }
                }

            assertEquals(setOf("sms:10"), emissions.last())

            starredDao.star(StarredMessageEntity("sms:11", now + 3))
            assertEquals(setOf("sms:10", "sms:11"), emissions.last())

            starredDao.unstar("sms:10")
            assertEquals(setOf("sms:11"), emissions.last())
            collectJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `StarredMessageDao scoped helpers handle over 500 IDs across chunks with duplicates`() =
        runTest {
            val starredDao = db.starredMessageDao()
            val now = 1_765_600_000_000L
            starredDao.starAll(
                listOf(
                    StarredMessageEntity("sms:1", now + 1),
                    StarredMessageEntity("sms:250", now + 2),
                    StarredMessageEntity("sms:501", now + 3),
                    StarredMessageEntity("sms:610", now + 4),
                    StarredMessageEntity("sms:999", now + 5),
                ),
            )

            val requestedIds = (1..610).map { "sms:$it" } + listOf("sms:1", "sms:501")
            val expectedInitial = setOf("sms:1", "sms:250", "sms:501", "sms:610")

            assertEquals(expectedInitial, starredDao.getStarredMessageIdsFor(requestedIds))

            val emissions = mutableListOf<Set<String>>()
            val collectJob =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    starredDao.observeStarredMessageIdsFor(requestedIds).collect { emissions += it }
                }

            assertEquals(expectedInitial, emissions.last())

            // Star an ID in the second chunk (>500) and unstar one in the first chunk
            starredDao.star(StarredMessageEntity("sms:555", now + 6))
            starredDao.unstar("sms:1")
            assertEquals(setOf("sms:250", "sms:501", "sms:555", "sms:610"), emissions.last())
            collectJob.cancel()
        }

    @Test
    fun `VaultTrashDao findByProviderMessages handles over 500 IDs and isolates protocols`() =
        runTest {
            val dao = db.vaultTrashDao()
            val now = 1_765_700_000_000L
            val smsIds = (1..540).map { it.toLong() }

            for (providerId in smsIds) {
                dao.insertMessageMeta(sampleMeta(MessageProtocol.SMS, providerId, now + providerId))
            }
            dao.insertMessageMeta(sampleMeta(MessageProtocol.MMS, 1L, now + 999))

            val fetchedSms = dao.findByProviderMessages(MessageProtocol.SMS, smsIds)
            assertEquals(540, fetchedSms.size)
            assertTrue(fetchedSms.all { it.protocol == MessageProtocol.SMS })

            val fetchedMms = dao.findByProviderMessages(MessageProtocol.MMS, listOf(1L, 2L))
            assertEquals(1, fetchedMms.size)
            assertEquals(MessageProtocol.MMS, fetchedMms.single().protocol)
        }

    @Test
    fun `VaultTrashDao findTombstonesByProviderIds handles over 500 IDs and isolates protocols`() =
        runTest {
            val dao = db.vaultTrashDao()
            val now = 1_765_700_000_000L
            val tombstonedIds = (1..530).map { 10_000L + it }

            for (providerId in tombstonedIds) {
                val metaId =
                    dao.insertMessageMeta(
                        sampleMeta(
                            protocol = MessageProtocol.SMS,
                            providerId = null,
                            timestamp = now + providerId,
                            storageState = MessageStorageState.TRASH_OWNED,
                        ),
                    )
                dao.upsertSuppressionTombstone(
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = MessageProtocol.SMS,
                        suppressedProviderId = providerId,
                        suppressedProviderUri = "content://sms/$providerId",
                        ownershipState = MessageStorageState.TRASH_OWNED,
                        envelopeFingerprint = "fp-$providerId",
                        createdAtMillis = now,
                    ),
                )
            }

            val fetchedTombstones = dao.findTombstonesByProviderIds(MessageProtocol.SMS, tombstonedIds)
            assertEquals(530, fetchedTombstones.size)
            assertEquals(tombstonedIds.toSet(), fetchedTombstones.map { it.suppressedProviderId }.toSet())
            assertTrue(dao.findTombstonesByProviderIds(MessageProtocol.MMS, tombstonedIds).isEmpty())
        }

    private fun sampleMeta(
        protocol: MessageProtocol,
        providerId: Long?,
        timestamp: Long,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 10L,
            address = "+919876543210",
            protocol = protocol,
            providerMessageId = providerId,
            storageState = storageState,
            timestampMillis = timestamp,
            isRead = true,
            displayTitle = "Test",
            previewSummary = "Msg $providerId",
            createdAtMillis = timestamp,
            updatedAtMillis = timestamp,
        )
}
