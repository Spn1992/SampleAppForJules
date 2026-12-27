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
class RecurringCommitmentsMigration32To33Test {
    private val dbName = "recurring_commitments_migration_32_33_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_32_33 creates passbook_recurring_commitments, is idempotent, round-trips, and clears on erasure`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion32Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify idempotency: running MIGRATION_32_33 a second time must not fail
                DatabaseMigrations.MIGRATION_32_33.migrate(migratedDb.openHelper.writableDatabase)

                val dao = migratedDb.passbookRecurringCommitmentDao()
                assertTrue(dao.getAllSnapshot().isEmpty())

                val now = 1_800_000_000_000L
                val emiEntity =
                    PassbookRecurringCommitmentEntity(
                        merchantKey = "bajaj finserv",
                        lifecycleState = "ACTIVE",
                        remainingInstallments = 14,
                        cadenceOverride = "MONTHLY",
                        commitmentKindOverride = "EMI",
                        updatedAtEpochMillis = now,
                    )
                val cancelledOtt =
                    PassbookRecurringCommitmentEntity(
                        merchantKey = "netflix",
                        lifecycleState = "CANCELLED",
                        remainingInstallments = null,
                        cadenceOverride = null,
                        commitmentKindOverride = null,
                        updatedAtEpochMillis = now + 1_000L,
                    )
                dao.upsert(emiEntity)
                dao.upsert(cancelledOtt)

                val loadedEmi = dao.getByMerchantKeys(listOf("bajaj finserv")).singleOrNull()
                assertNotNull(loadedEmi)
                assertEquals("ACTIVE", loadedEmi!!.lifecycleState)
                assertEquals(14, loadedEmi.remainingInstallments)
                assertEquals("MONTHLY", loadedEmi.cadenceOverride)
                assertEquals("EMI", loadedEmi.commitmentKindOverride)

                val loadedOtt = dao.getByMerchantKeys(listOf("netflix")).singleOrNull()
                assertNotNull(loadedOtt)
                assertEquals("CANCELLED", loadedOtt!!.lifecycleState)
                assertNull(loadedOtt.remainingInstallments)

                // Verify clearAllTables (full app data erasure) wipes all rows
                migratedDb.clearAllTables()
                assertTrue(dao.getAllSnapshot().isEmpty())
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion32Database(context: Context) {
        val pre33Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 32 }
        val v32Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(32) {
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
                            pre33Migrations.forEach { it.migrate(db) }
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v32Config).use { helper ->
            helper.writableDatabase.version
        }
    }
}
