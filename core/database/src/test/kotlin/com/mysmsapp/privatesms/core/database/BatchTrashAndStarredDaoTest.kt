package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
