package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN543SearchDirectionMigration46To47Test {
    private val dbName = "wave_n543_migration_46_47_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_46_47 adds nullable is_outbound column and composite index without data loss and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion46Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.vaultTrashDao()
                val legacyRow = dao.findByProviderMessage(MessageProtocol.SMS, 701L)
                assertNotNull(legacyRow)
                assertEquals("+1555000701", legacyRow?.address)
                assertEquals("Legacy v46 preview", legacyRow?.previewSummary)
                assertNull(legacyRow?.isOutbound)

                val hasIndex =
                    migratedDb.openHelper.readableDatabase
                        .query(
                            "SELECT name FROM sqlite_master WHERE type = 'index' " +
                                "AND name = 'index_message_meta_storage_state_is_outbound_timestamp_millis'",
                        ).use { cursor -> cursor.moveToFirst() }
                assertTrue("Expected composite direction index to exist after migration", hasIndex)

                // Verify idempotency: running MIGRATION_46_47 again must succeed cleanly
                DatabaseMigrations.MIGRATION_46_47.migrate(migratedDb.openHelper.writableDatabase)

                // Verify round-trip persistence for both outbound and inbound rows
                val now = 1_796_100_000_000L
                val sentId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 20L,
                            address = "+1555000702",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 702L,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = now,
                            isRead = true,
                            displayTitle = "Alice",
                            previewSummary = "Sent message",
                            isOutbound = true,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                val receivedId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 21L,
                            address = "+1555000703",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 703L,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = now + 1_000L,
                            isRead = false,
                            displayTitle = "Bob",
                            previewSummary = "Received message",
                            isOutbound = false,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )

                assertEquals(true, dao.getMessageMetaById(sentId)?.isOutbound)
                assertEquals(false, dao.getMessageMetaById(receivedId)?.isOutbound)
                assertEquals(true, dao.getMessageMetaById(sentId)?.toDomainModel()?.isOutbound)
                assertEquals(false, dao.getMessageMetaById(receivedId)?.toDomainModel()?.isOutbound)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `bounded DAO queries filter by direction and custom folder case-insensitively, exclude Vault and Trash, and paginate stably`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val now = 1_796_200_000_000L

                suspend fun seed(
                    providerId: Long,
                    offsetSeconds: Long,
                    isOutbound: Boolean?,
                    customFolderName: String?,
                    storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
                ): Long {
                    val body = "Quarterly invoice update #$providerId"
                    val id =
                        db.vaultTrashDao().insertMessageMeta(
                            MessageMetaEntity(
                                threadId = providerId,
                                address = "+1555000$providerId",
                                protocol = MessageProtocol.SMS,
                                providerMessageId = providerId,
                                storageState = storageState,
                                timestampMillis = now + offsetSeconds * 1_000L,
                                isRead = true,
                                displayTitle = "Sender $providerId",
                                previewSummary = body,
                                isOutbound = isOutbound,
                                createdAtMillis = now,
                                updatedAtMillis = now,
                            ),
                        )
                    db.vaultTrashDao().upsertFtsEntry(
                        MessageSearchFtsEntity(
                            rowId = id,
                            senderAddress = "+1555000$providerId",
                            displayTitle = "Sender $providerId",
                            searchableBody = body,
                        ),
                    )
                    if (customFolderName != null) {
                        db.classificationAuditDao().upsertAll(
                            listOf(
                                ClassificationAuditEntity(
                                    messageId = "sms:$providerId",
                                    category = SmsCategory.PERSONAL.name,
                                    customFolderName = customFolderName,
                                    labelsCsv = "",
                                    transactionScore = 0.0,
                                    promotionScore = 0.0,
                                    confidence = 1.0,
                                    traiSuffix = "",
                                    traiPriorWeight = 0.0,
                                    winningRuleId = "custom",
                                    rulePackVersion = "v1",
                                    normalizedTemplateHash = "h-$providerId",
                                    phishingFlagged = false,
                                    passbookEligible = false,
                                    visibleInAllMessages = true,
                                    evaluatedAtEpochMs = now,
                                ),
                            ),
                        )
                    }
                    return id
                }

                val sentWork1 = seed(101L, 10L, isOutbound = true, customFolderName = "Work")
                val sentWork2 = seed(102L, 20L, isOutbound = true, customFolderName = "Work")
                val sentWork3 = seed(103L, 30L, isOutbound = true, customFolderName = "Work")
                val sentOther = seed(104L, 40L, isOutbound = true, customFolderName = "Travel")
                val receivedWork = seed(105L, 50L, isOutbound = false, customFolderName = "Work")
                val receivedNone = seed(106L, 60L, isOutbound = false, customFolderName = null)
                val legacyUnknown = seed(107L, 70L, isOutbound = null, customFolderName = "Work")
                // Vault and Trash rows must NEVER be returned even when direction & custom folder match
                seed(108L, 80L, isOutbound = true, customFolderName = "Work", storageState = MessageStorageState.VAULT_OWNED)
                seed(109L, 90L, isOutbound = false, customFolderName = "Work", storageState = MessageStorageState.TRASH_OWNED)

                val queryDao = db.boundedMessageQueryDao()

                // 1. Direction = Sent across all 4 DAO methods
                val expectedSent = listOf(sentOther, sentWork3, sentWork2, sentWork1)
                assertEquals(
                    expectedSent,
                    queryDao.queryProviderBackedFilteredPage(isOutbound = true, limit = 20).map { it.messageMetaId },
                )
                assertEquals(
                    expectedSent,
                    queryDao.searchProviderBackedFtsPage(ftsQuery = "invoice*", isOutbound = true, limit = 20).map { it.messageMetaId },
                )
                assertEquals(
                    expectedSent,
                    queryDao.queryProviderBackedFilteredWithBodyPage(isOutbound = true, limit = 20).map { it.meta.messageMetaId },
                )
                assertEquals(
                    expectedSent,
                    queryDao
                        .searchProviderBackedFtsWithBodyPage(
                            ftsQuery = "invoice*",
                            isOutbound = true,
                            limit = 20,
                        ).map { it.meta.messageMetaId },
                )

                // 2. Direction = Received
                val expectedReceived = listOf(receivedNone, receivedWork)
                assertEquals(
                    expectedReceived,
                    queryDao.queryProviderBackedFilteredPage(isOutbound = false, limit = 20).map { it.messageMetaId },
                )
                assertEquals(
                    expectedReceived,
                    queryDao.searchProviderBackedFtsPage(ftsQuery = "invoice*", isOutbound = false, limit = 20).map { it.messageMetaId },
                )

                // 3. Direction = Any (null) includes legacy null isOutbound row, excludes Vault/Trash
                val allProviderBacked =
                    queryDao.queryProviderBackedFilteredPage(isOutbound = null, limit = 20).map { it.messageMetaId }
                assertEquals(
                    listOf(legacyUnknown, receivedNone, receivedWork, sentOther, sentWork3, sentWork2, sentWork1),
                    allProviderBacked,
                )

                // 4. Case-insensitive customFolderName ("work" matches "Work", excludes Vault/Trash)
                val expectedWork = listOf(legacyUnknown, receivedWork, sentWork3, sentWork2, sentWork1)
                assertEquals(
                    expectedWork,
                    queryDao.queryProviderBackedFilteredPage(customFolderName = "work", limit = 20).map { it.messageMetaId },
                )
                assertEquals(
                    expectedWork,
                    queryDao
                        .searchProviderBackedFtsWithBodyPage(
                            ftsQuery = "invoice*",
                            customFolderName = "WORK",
                            limit = 20,
                        ).map { it.meta.messageMetaId },
                )

                // 5. Combined Sent + customFolderName ("WORK") with keyset pagination (page size 2)
                val page1 =
                    queryDao.queryProviderBackedFilteredPage(
                        isOutbound = true,
                        customFolderName = "WORK",
                        limit = 2,
                    )
                assertEquals(listOf(sentWork3, sentWork2), page1.map { it.messageMetaId })
                val lastPage1 = page1.last()
                val page2 =
                    queryDao.queryProviderBackedFilteredPage(
                        isOutbound = true,
                        customFolderName = "WORK",
                        cursorTimestampMillis = lastPage1.timestampMillis,
                        cursorMessageMetaId = lastPage1.messageMetaId,
                        limit = 2,
                    )
                assertEquals(listOf(sentWork1), page2.map { it.messageMetaId })
            } finally {
                db.close()
            }
        }

    private fun seedVersion46Database(context: Context) {
        val pre47Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 46 }
        val v46Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(46) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `app_metadata` (
                                    `metadata_key` TEXT NOT NULL,
                                    `metadata_value` TEXT NOT NULL,
                                    `created_at_epoch_millis` INTEGER NOT NULL,
                                    `updated_at_epoch_millis` INTEGER NOT NULL,
                                    PRIMARY KEY(`metadata_key`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                    "ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre47Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `message_meta` (
                                    `thread_id`, `address`, `protocol`, `provider_message_id`,
                                    `storage_state`, `timestamp_millis`, `is_read`,
                                    `display_title`, `preview_summary`, `attachment_count`,
                                    `mms_photo_count`, `sim_slot`, `subscription_id`,
                                    `created_at_millis`, `updated_at_millis`
                                ) VALUES (
                                    10, '+1555000701', 'SMS', 701,
                                    'PROVIDER_BACKED', 1796000000000, 1,
                                    'Legacy Sender', 'Legacy v46 preview', 0,
                                    0, 1, 11,
                                    1796000000000, 1796000000000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v46Config).use { helper ->
            helper.writableDatabase
        }
    }
}
