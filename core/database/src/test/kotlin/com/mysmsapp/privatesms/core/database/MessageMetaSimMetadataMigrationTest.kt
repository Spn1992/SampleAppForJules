package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MessageMetaSimMetadataMigrationTest {
    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_8_9 adds subscription_id and sim_slot without losing existing v8 message_meta rows`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "migration_v8_to_v9_sim_meta_test.db"
            context.deleteDatabase(dbName)
            context.getDatabasePath(dbName).parentFile?.mkdirs()

            createVersion8DatabaseWithSeededRows(context, dbName)

            val migratedDb = openMigratedDatabase(context, dbName)
            try {
                val existing = migratedDb.vaultTrashDao().getMessageMetaById(1L)
                assertEquals("AX-HDFCBK-T", existing?.address)
                assertEquals("Rs. 2,450 debited", existing?.previewSummary)
                assertNull(existing?.subscriptionId)
                assertNull(existing?.simSlot)

                val insertedId =
                    migratedDb.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 88L,
                            address = "ICICIB-T",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 202L,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = 1_765_300_000_000L,
                            isRead = true,
                            displayTitle = "ICICIB-T",
                            previewSummary = "Card charged INR 899",
                            createdAtMillis = 1_765_300_000_000L,
                            updatedAtMillis = 1_765_300_000_000L,
                            subscriptionId = 12,
                            simSlot = 2,
                        ),
                    )
                val inserted = migratedDb.vaultTrashDao().getMessageMetaById(insertedId)
                assertEquals(12, inserted?.subscriptionId)
                assertEquals(2, inserted?.simSlot)
            } finally {
                migratedDb.close()
            }

            val reopenedDb = openMigratedDatabase(context, dbName)
            try {
                val persisted = reopenedDb.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, 202L)
                assertEquals(12, persisted?.subscriptionId)
                assertEquals(2, persisted?.simSlot)
                assertEquals(2, persisted?.toDomainModel()?.simSlot)
                assertEquals("sms:202", persisted?.toDomainModel()?.canonicalMessageId())
            } finally {
                reopenedDb.close()
                context.deleteDatabase(dbName)
            }
        }

    private fun createVersion8DatabaseWithSeededRows(
        context: Context,
        dbName: String,
    ) {
        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper =
            factory.create(
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(dbName)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(8) {
                            override fun onCreate(db: SupportSQLiteDatabase) {
                                DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                db.execSQL(
                                    """
                                    INSERT INTO `message_meta` (
                                        `message_meta_id`, `thread_id`, `address`, `protocol`, `provider_message_id`,
                                        `storage_state`, `origin_before_trash`, `timestamp_millis`, `is_read`,
                                        `display_title`, `preview_summary`, `attachment_count`, `mms_photo_count`,
                                        `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`, `updated_at_millis`
                                    ) VALUES (
                                        1, 42, 'AX-HDFCBK-T', 'SMS', 101,
                                        'PROVIDER_BACKED', NULL, 1765200000000, 1,
                                        'AX-HDFCBK-T', 'Rs. 2,450 debited', 0, 0,
                                        NULL, NULL, 1765200000000, 1765200000000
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
                    ).build(),
            )
        helper.writableDatabase.close()
        helper.close()
    }

    private fun openMigratedDatabase(
        context: Context,
        dbName: String,
    ): PrivateSmsDatabase =
        Room
            .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
}
