package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigrationTest {
    @Test
    fun migration1To2_preservesLegacyInboxRowsAsProviderBackedWithoutDataLoss() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_1_2_test.db"
        context.deleteDatabase(dbName)

        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(dbName)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: SupportSQLiteDatabase) {
                                db.execSQL(
                                    """
                                    CREATE TABLE IF NOT EXISTS `message_meta` (
                                        `message_meta_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                        `thread_id` INTEGER NOT NULL,
                                        `address` TEXT NOT NULL,
                                        `protocol` TEXT NOT NULL,
                                        `provider_message_id` INTEGER,
                                        `timestamp_millis` INTEGER NOT NULL,
                                        `is_read` INTEGER NOT NULL,
                                        `display_title` TEXT NOT NULL,
                                        `preview_summary` TEXT NOT NULL,
                                        `attachment_count` INTEGER NOT NULL,
                                        `mms_photo_count` INTEGER NOT NULL,
                                        `created_at_millis` INTEGER NOT NULL,
                                        `updated_at_millis` INTEGER NOT NULL
                                    )
                                    """.trimIndent(),
                                )
                                db.execSQL(
                                    """
                                    INSERT INTO `message_meta` (
                                        `thread_id`, `address`, `protocol`, `provider_message_id`,
                                        `timestamp_millis`, `is_read`, `display_title`, `preview_summary`,
                                        `attachment_count`, `mms_photo_count`, `created_at_millis`, `updated_at_millis`
                                    ) VALUES (42, 'VM-HDFCBK-T', 'SMS', 9001, 1730000000000, 1, 'HDFC Bank', 'INR 500 debited', 0, 0, 1730000000000, 1730000000000)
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

        val sqlDb = helper.writableDatabase
        PrivateSmsDatabase.MIGRATION_1_2.migrate(sqlDb)

        sqlDb.query("SELECT address, storage_state, provider_message_id FROM message_meta").use { cursor ->
            assertEquals(1, cursor.count)
            cursor.moveToFirst()
            assertEquals("VM-HDFCBK-T", cursor.getString(0))
            assertEquals("PROVIDER_BACKED", cursor.getString(1))
            assertEquals(9001L, cursor.getLong(2))
        }
        helper.close()
    }
}
