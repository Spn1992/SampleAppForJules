package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
class WaveN1319OffersMigration77To78Test {
    private val dbName = "wave_n1319_migration_77_78_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_77_78 adds nullable thread and sender columns, backfills normalized_sender_key, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion77Database(context, dbName)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }

                assertV78SchemaAndIndexes(sqliteDb)
                assertBackfilledOfferRows(migratedDb)

                // Re-running MIGRATION_77_78 must be idempotent and preserve all rows and backfilled keys.
                DatabaseMigrations.MIGRATION_77_78.migrate(sqliteDb)
                assertV78SchemaAndIndexes(sqliteDb)
                assertBackfilledOfferRows(migratedDb)
            } finally {
                migratedDb.close()
            }
        }
}

private const val OFFER_THREAD_INDEX = "index_extracted_offers_source_thread_id"
private const val OFFER_NORM_SENDER_INDEX = "index_extracted_offers_normalized_sender_key"

private fun assertV78SchemaAndIndexes(db: SupportSQLiteDatabase) {
    val columns =
        buildSet {
            db.query("PRAGMA table_info(`extracted_offers`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertTrue("Expected source_thread_id in $columns", "source_thread_id" in columns)
    assertTrue("Expected normalized_sender_key in $columns", "normalized_sender_key" in columns)

    val indexes =
        buildSet {
            db.query("PRAGMA index_list(`extracted_offers`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertTrue("Expected $OFFER_THREAD_INDEX in $indexes", OFFER_THREAD_INDEX in indexes)
    assertTrue("Expected $OFFER_NORM_SENDER_INDEX in $indexes", OFFER_NORM_SENDER_INDEX in indexes)
}

private suspend fun assertBackfilledOfferRows(db: PrivateSmsDatabase) {
    val dao = db.extractedOfferDao()
    val headerOffer = dao.getById("off-v77-header")
    assertNotNull(headerOffer)
    assertNull(headerOffer?.sourceThreadId)
    assertEquals(
        ExtractedOfferEntity.normalizeSenderKey("AX-SWIGGY-P"),
        headerOffer?.normalizedSenderKey,
    )

    val phoneOffer = dao.getById("off-v77-phone")
    assertNotNull(phoneOffer)
    assertNull(phoneOffer?.sourceThreadId)
    assertEquals(
        ExtractedOfferEntity.normalizeSenderKey("+91 98765-43210"),
        phoneOffer?.normalizedSenderKey,
    )
}

private fun seedVersion77Database(
    context: Context,
    dbName: String,
) {
    val pre78Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 77 }
    val v77Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(77) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `app_metadata` (" +
                                "`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, " +
                                "`created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`metadata_key`))",
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                "ON `app_metadata` (`updated_at_epoch_millis`)",
                        )
                        pre78Migrations.forEach { it.migrate(db) }
                        seedV77OfferRows(db)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v77Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedV77OfferRows(db: SupportSQLiteDatabase) {
    val now = 1_800_000_000_000L
    listOf("sms:v77-1" to "AX-SWIGGY-P", "sms:v77-2" to "+91 98765-43210").forEach { (smsId, sender) ->
        db.execSQL(
            "INSERT INTO sms_message_meta (smsId, senderAddress, previewBody, timestampEpochMillis, " +
                "simSlot, category, createdAt, updatedAt) VALUES ('$smsId', '$sender', 'Use code SAVE50', $now, 0, 'Promotions', $now, $now)",
        )
    }
    db.execSQL(
        "INSERT INTO extracted_offers (" +
            "offer_id, source_sms_id, sender_address, merchant_normalized, merchant_display_name, " +
            "coupon_code, discount_summary, expiry_epoch_millis, confidence, status, source_body_preview, " +
            "received_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis, category, is_saved, " +
            "saved_at_epoch_millis, deal_url" +
            ") VALUES (" +
            "'off-v77-header', 'sms:v77-1', 'AX-SWIGGY-P', 'swiggy', 'Swiggy', 'SAVE50', 'Flat 50 off', " +
            "${now + 86_400_000L}, 0.95, 'ACTIVE', 'Use code SAVE50', $now, $now, $now, 'FOOD', 0, NULL, NULL" +
            ")",
    )
    db.execSQL(
        "INSERT INTO extracted_offers (" +
            "offer_id, source_sms_id, sender_address, merchant_normalized, merchant_display_name, " +
            "coupon_code, discount_summary, expiry_epoch_millis, confidence, status, source_body_preview, " +
            "received_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis, category, is_saved, " +
            "saved_at_epoch_millis, deal_url" +
            ") VALUES (" +
            "'off-v77-phone', 'sms:v77-2', '+91 98765-43210', 'local', 'Local Shop', 'LOCAL10', '10% off', " +
            "NULL, 0.9, 'ACTIVE', 'Use code LOCAL10', $now, $now, $now, 'SHOPPING', 1, $now, NULL" +
            ")",
    )
}
