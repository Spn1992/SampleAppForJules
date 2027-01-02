package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedConversationSearchRow
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1425FtsSearchRepositoryParityAndVaultTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `vault-empty FTS searches omit vaulted_thread_rule SQL subqueries across flat and grouped modes`() =
        runTest {
            val base = 1_800_000_000_000L
            seedMessage(db, 1L, 10L, 101L, "+919999000001", "Monthly payment receipt", base + 100L)
            seedMessage(db, 2L, 20L, 201L, "+919999000002", "Another payment alert", base + 200L)

            val recordedSql = mutableListOf<String>()
            val spyDao = recordingFtsSqlDao(db.boundedMessageQueryDao(), recordedSql)
            val repository = buildSearchRepository(db, spyDao)

            val flat =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "payment",
                    filters = SearchFilterCriteria(),
                    nowMillis = base + 10_000L,
                    pageSize = 20,
                )
            assertEquals(listOf(201L, 101L), flat.records.map { it.providerMessageId })

            val grouped =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "payment",
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                    nowMillis = base + 10_000L,
                    pageSize = 20,
                )
            assertEquals(listOf(20L, 10L), grouped.conversationGroups.map { it.threadId })

            assertTrue("Expected FTS SQL queries to be recorded", recordedSql.size >= 2)
            for (sql in recordedSql) {
                assertFalse("Vault-empty FTS SQL must omit vaulted_thread_rule: $sql", sql.contains("vaulted_thread_rule"))
                assertFalse("Default FTS SQL must omit thread_triage_state: $sql", sql.contains("thread_triage_state"))
                assertFalse("Default FTS SQL must omit single_message_overrides: $sql", sql.contains("single_message_overrides"))
            }
        }

    @Test
    fun `active vault rules enforce thread and mixed-address isolation across flat, grouped, and thread FTS`() =
        runTest {
            val base = 1_800_000_000_000L
            seedMessage(db, 1L, 10L, 101L, "+919999000001", "Public payment 1", base + 100L)
            seedMessage(db, 2L, 20L, 201L, "+919999000002", "Archived payment 2", base + 200L)
            seedMessage(db, 3L, 30L, 301L, "+919999000003", "Vaulted thread payment 3", base + 300L)
            seedMessage(db, 4L, 40L, 401L, "+919999000004", "Mixed thread public payment", base + 400L)
            seedMessage(db, 5L, 40L, 402L, "+919999000099", "Mixed thread vaulted payment", base + 500L)

            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:20",
                    isPinned = false,
                    pinnedAtMillis = 0L,
                    isStarred = false,
                    isArchived = true,
                    isMuted = false,
                    updatedAtMillis = base,
                ),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 30L,
                    normalizedAddressKey = "9999000003",
                    lockedAtMillis = base,
                ),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = -1L,
                    normalizedAddressKey = "9999000099",
                    lockedAtMillis = base,
                ),
            )

            val recordedSql = mutableListOf<String>()
            val spyDao = recordingFtsSqlDao(db.boundedMessageQueryDao(), recordedSql)
            val repository = buildSearchRepository(db, spyDao)

            val activeGrouped =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "payment",
                    filters =
                        SearchFilterCriteria(
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            archiveFilter = SearchArchiveFilter.ACTIVE_ONLY,
                        ),
                    nowMillis = base + 10_000L,
                    pageSize = 20,
                )
            assertEquals(listOf(40L, 10L), activeGrouped.conversationGroups.map { it.threadId })
            assertEquals(1, activeGrouped.conversationGroups.first { it.threadId == 40L }.matchCount)

            val thread40 =
                repository.searchMatchedMessagesInThread(
                    threadId = 40L,
                    rawQuery = "payment",
                    filters = SearchFilterCriteria(),
                    nowMillis = base + 10_000L,
                    pageSize = 20,
                )
            assertEquals(listOf(401L), thread40.records.map { it.providerMessageId })
            assertTrue("Expected vaulted_thread_rule in active-vault SQL", recordedSql.all { it.contains("vaulted_thread_rule") })
        }
}

private fun buildSearchRepository(
    db: PrivateSmsDatabase,
    boundedDao: BoundedMessageQueryDao,
): MessageSearchRepository =
    MessageSearchRepository(
        dao = db.vaultTrashDao(),
        boundedQueryDao = boundedDao,
        threadTriageStateDao = db.threadTriageStateDao(),
    )

private fun recordingFtsSqlDao(
    delegate: BoundedMessageQueryDao,
    recordedSql: MutableList<String>,
): BoundedMessageQueryDao =
    object : BoundedMessageQueryDao by delegate {
        override suspend fun searchProviderBackedFtsMetadataRaw(query: SupportSQLiteQuery): List<MessageMetaEntity> {
            recordedSql += query.sql
            return delegate.searchProviderBackedFtsMetadataRaw(query)
        }

        override suspend fun searchProviderBackedFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
            recordedSql += query.sql
            return delegate.searchProviderBackedFtsWithBodyRaw(query)
        }

        override suspend fun searchProviderBackedFtsGroupedRaw(query: SupportSQLiteQuery): List<ProviderBackedConversationSearchRow> {
            recordedSql += query.sql
            return delegate.searchProviderBackedFtsGroupedRaw(query)
        }

        override suspend fun searchProviderBackedThreadFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
            recordedSql += query.sql
            return delegate.searchProviderBackedThreadFtsWithBodyRaw(query)
        }

        override suspend fun searchProviderBackedThreadsFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
            recordedSql += query.sql
            return delegate.searchProviderBackedThreadsFtsWithBodyRaw(query)
        }
    }

@Suppress("LongParameterList")
private suspend fun seedMessage(
    db: PrivateSmsDatabase,
    metaId: Long,
    threadId: Long,
    providerId: Long,
    address: String,
    body: String,
    timestampMillis: Long,
) {
    db.vaultTrashDao().insertMessageMeta(
        MessageMetaEntity(
            messageMetaId = metaId,
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = providerId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = address,
            previewSummary = body,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        ),
    )
    db.vaultTrashDao().upsertFtsEntry(
        MessageSearchFtsEntity(
            rowId = metaId,
            senderAddress = address,
            displayTitle = address,
            searchableBody = body,
        ),
    )
}
