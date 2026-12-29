package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BatchGalleryMmsReconciliationDaoTest {
    private lateinit var txFactory: CountingTransactionOpenHelperFactory
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        txFactory = CountingTransactionOpenHelperFactory()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .openHelperFactory(txFactory)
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
    fun `reconcileProviderBackedMmsBatch commits orphan deletes and retained updates in a single transaction`() =
        runTest {
            val now = 1_765_600_000_000L
            val orphanMetaIds = (1L..50L).map { seedMmsRow(it, "OrphanPhoto$it", MessageStorageState.PROVIDER_BACKED, now) }
            val retainedMetaIds = (51L..75L).map { seedMmsRow(it, "RetainedCaption$it", MessageStorageState.PROVIDER_BACKED, now) }
            val vaultProtectedId = seedMmsRow(900L, "VaultSecret", MessageStorageState.VAULT_OWNED, now)
            val retainedUpdates = buildRetainedUpdates(retainedMetaIds, now + 5_000L)

            val dao = db.boundedMessageQueryDao()
            txFactory.transactionCount.set(0)
            dao.reconcileProviderBackedMmsBatch(
                deletedMessageMetaIds = orphanMetaIds + vaultProtectedId,
                retainedUpdates = retainedUpdates,
            )

            assertEquals(
                "Batch reconciliation must commit all deletes and updates in exactly 1 SQLite transaction",
                1,
                txFactory.transactionCount.get(),
            )
            val remaining = dao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.MMS, (1L..75L).toList())
            assertEquals(25, remaining.size)
            assertTrue(remaining.all { it.attachmentCount == 0 && it.mmsPhotoCount == 0 })
            assertTrue(dao.queryProviderBackedFilteredPage(attachmentsOnly = true, limit = 100).isEmpty())
            assertTrue(dao.searchProviderBackedFtsPage(ftsQuery = "OrphanPhoto*", limit = 10).isEmpty())
            assertEquals(25, dao.searchProviderBackedFtsPage(ftsQuery = "UpdatedCaption*", limit = 50).size)

            // VAULT_OWNED row must never be deleted by provider-backed cleanup
            assertEquals(MessageStorageState.VAULT_OWNED, db.vaultTrashDao().getMessageMetaById(vaultProtectedId)?.storageState)
        }

    private fun buildRetainedUpdates(
        retainedMetaIds: List<Long>,
        updatedAtMillis: Long,
    ): List<ProviderBackedMmsReconciliationUpdate> =
        retainedMetaIds.mapIndexed { offset, metaId ->
            ProviderBackedMmsReconciliationUpdate(
                messageMetaId = metaId,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                previewSummary = "UpdatedCaption${51 + offset}",
                senderAddress = "+15551112222",
                displayTitle = "Alice",
                searchableBody = "UpdatedCaption${51 + offset}",
                updatedAtMillis = updatedAtMillis,
            )
        }

    @Test
    fun `reconcileProviderBackedMmsBatch chunks deletes exceeding SQLITE_IN_CHUNK_SIZE in one transaction`() =
        runTest {
            val now = 1_765_600_000_000L
            val orphanMetaIds =
                (1L..550L).map { idx ->
                    seedMmsRow(
                        providerId = idx,
                        body = "BulkOrphan$idx",
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        now = now,
                    )
                }

            val dao = db.boundedMessageQueryDao()
            txFactory.transactionCount.set(0)

            dao.reconcileProviderBackedMmsBatch(
                deletedMessageMetaIds = orphanMetaIds,
                retainedUpdates = emptyList(),
            )

            assertEquals(1, txFactory.transactionCount.get())
            val remaining =
                dao.getProviderBackedByProtocolAndProviderIds(
                    protocol = MessageProtocol.MMS,
                    providerIds = (1L..550L).toList(),
                )
            assertTrue(remaining.isEmpty())
            assertTrue(dao.searchProviderBackedFtsPage(ftsQuery = "BulkOrphan*", limit = 10).isEmpty())
        }

    private suspend fun seedMmsRow(
        providerId: Long,
        body: String,
        storageState: MessageStorageState,
        now: Long,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 42L,
                    address = "+15551112222",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = now + providerId * 1_000L,
                    isRead = true,
                    displayTitle = "Alice",
                    previewSummary = body,
                    attachmentCount = 1,
                    mmsPhotoCount = 1,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        if (storageState == MessageStorageState.PROVIDER_BACKED) {
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = id,
                    senderAddress = "+15551112222",
                    displayTitle = "Alice",
                    searchableBody = body,
                ),
            )
        }
        return id
    }

    private class CountingTransactionOpenHelperFactory(
        private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
    ) : SupportSQLiteOpenHelper.Factory {
        val transactionCount = AtomicInteger(0)
        private val touchedAppTableInCurrentTx = AtomicBoolean(false)

        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            CountingOpenHelper(delegate.create(configuration), transactionCount, touchedAppTableInCurrentTx)

        private class CountingOpenHelper(
            private val delegate: SupportSQLiteOpenHelper,
            private val transactionCount: AtomicInteger,
            private val touchedAppTableInCurrentTx: AtomicBoolean,
        ) : SupportSQLiteOpenHelper by delegate {
            override val writableDatabase: SupportSQLiteDatabase
                get() = CountingDatabase(delegate.writableDatabase, transactionCount, touchedAppTableInCurrentTx)
        }

        private class CountingDatabase(
            private val delegate: SupportSQLiteDatabase,
            private val transactionCount: AtomicInteger,
            private val touchedAppTableInCurrentTx: AtomicBoolean,
        ) : SupportSQLiteDatabase by delegate {
            private fun recordSqlIfRelevant(sql: String) {
                if (
                    delegate.inTransaction() &&
                    (sql.contains("message_meta", ignoreCase = true) || sql.contains("message_search_fts", ignoreCase = true))
                ) {
                    touchedAppTableInCurrentTx.set(true)
                }
            }

            override fun compileStatement(sql: String): SupportSQLiteStatement {
                recordSqlIfRelevant(sql)
                return delegate.compileStatement(sql)
            }

            override fun execSQL(sql: String) {
                recordSqlIfRelevant(sql)
                delegate.execSQL(sql)
            }

            override fun execSQL(
                sql: String,
                bindArgs: Array<out Any?>,
            ) {
                recordSqlIfRelevant(sql)
                delegate.execSQL(sql, bindArgs)
            }

            override fun endTransaction() {
                delegate.endTransaction()
                if (!delegate.inTransaction() && touchedAppTableInCurrentTx.getAndSet(false)) {
                    transactionCount.incrementAndGet()
                }
            }
        }
    }
}
