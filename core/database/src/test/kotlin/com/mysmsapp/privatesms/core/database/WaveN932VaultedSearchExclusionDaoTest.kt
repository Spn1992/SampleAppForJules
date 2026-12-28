package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN932VaultedSearchExclusionDaoTest {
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
    fun `public search queries exclude PROVIDER_BACKED rows matching vaulted_thread_rule by threadId or address`() =
        runTest {
            val now = 1_765_600_000_000L
            val vaultDao = db.vaultTrashDao()
            val boundedDao = db.boundedMessageQueryDao()

            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 401L,
                    normalizedAddressKey = "+919800009321",
                    lockedAtMillis = now - 5_000L,
                ),
            )

            seedProviderBackedMms(
                providerId = 1L,
                threadId = 400L,
                address = "+919800009320",
                subject = "Confidential invoice public",
                timestampMillis = now + 1_000L,
            )
            seedProviderBackedMms(
                providerId = 2L,
                threadId = 401L,
                address = "+919800009999",
                subject = "Confidential invoice vaulted thread",
                timestampMillis = now + 2_000L,
            )
            seedProviderBackedMms(
                providerId = 3L,
                threadId = 402L,
                address = "+919800009321",
                subject = "Confidential invoice vaulted address",
                timestampMillis = now + 3_000L,
            )

            val ftsPage = searchFtsPage(boundedDao, "Confidential*")
            assertEquals(listOf(1L), ftsPage.map { it.providerMessageId })

            val descResults = vaultDao.searchProviderBackedMessages("Confidential*")
            assertEquals(listOf(1L), descResults.map { it.providerMessageId })

            val ascResults = vaultDao.searchProviderBackedMessagesAsc("Confidential*")
            assertEquals(listOf(1L), ascResults.map { it.providerMessageId })

            assertEquals(listOf(401L), vaultDao.observeAllVaultedThreads().first().map { it.threadId })

            vaultDao.deleteVaultedThreadsByIds(listOf(401L))
            val afterUnlock = vaultDao.searchProviderBackedMessages("Confidential*")
            assertEquals(setOf(1L, 2L, 3L), afterUnlock.map { it.providerMessageId }.toSet())
        }

    private suspend fun searchFtsPage(
        boundedDao: BoundedMessageQueryDao,
        query: String,
    ): List<MessageMetaEntity> =
        boundedDao.searchProviderBackedFtsPage(
            ftsQuery = query,
            minTimestampMillis = null,
            maxTimestampMillis = null,
            simSlot = null,
            hasFallbackSubIds = false,
            fallbackSubIds = listOf(-1),
            attachmentsOnly = false,
            imagesOnly = false,
            unreadOnly = false,
            contactFilterPattern = null,
            category = null,
            starredOnly = false,
            cursorTimestampMillis = null,
            cursorMessageMetaId = Long.MAX_VALUE,
            limit = 50,
        )

    private suspend fun seedProviderBackedMms(
        providerId: Long,
        threadId: Long,
        address: String,
        subject: String,
        timestampMillis: Long,
    ) {
        val vaultDao = db.vaultTrashDao()
        val metaId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = false,
                    displayTitle = address,
                    previewSummary = subject,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        vaultDao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = address,
                searchableBody = subject,
            ),
        )
    }
}
