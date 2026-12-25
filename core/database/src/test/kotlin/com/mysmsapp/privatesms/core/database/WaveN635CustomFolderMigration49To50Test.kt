package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN635CustomFolderMigration49To50Test {
    private val dbName = "wave_n635_migration_49_50_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_49_50 preserves existing folders, backfills alphabetical sort_order, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion49Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.customFolderDao()
                val folders = dao.getAllFolders()
                assertEquals(listOf("Bills", "Travel", "Work"), folders.map { it.displayName })
                assertEquals(listOf(0, 1, 2), folders.map { it.sortOrder })
                folders.forEach { folder ->
                    assertNull(folder.iconKey)
                    assertNull(folder.accentColorKey)
                }

                // Re-running MIGRATION_49_50 must be idempotent and preserve sort_order
                dao.updateSortOrders(
                    orderedFolderIds = listOf("f-work", "f-bills", "f-travel"),
                    updatedAtEpochMillis = 1_796_200_000_000L,
                )
                DatabaseMigrations.MIGRATION_49_50.migrate(migratedDb.openHelper.writableDatabase)

                val afterIdempotentRun = dao.getAllFolders()
                assertEquals(listOf("Work", "Bills", "Travel"), afterIdempotentRun.map { it.displayName })
                assertEquals(listOf(0, 1, 2), afterIdempotentRun.map { it.sortOrder })
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `CustomFolderDao sorts by sort_order ASC then display_name NOCASE and persists icon and accent`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.customFolderDao()
                dao.upsertFoldersInTransaction(
                    listOf(
                        CustomFolderEntity(
                            folderId = "f-zeta",
                            displayName = "Zeta",
                            normalizedName = "zeta",
                            createdAtEpochMillis = 1_000L,
                            updatedAtEpochMillis = 1_000L,
                            iconKey = "star",
                            accentColorKey = "amber",
                            sortOrder = 0,
                        ),
                        CustomFolderEntity(
                            folderId = "f-beta",
                            displayName = "beta",
                            normalizedName = "beta",
                            createdAtEpochMillis = 1_000L,
                            updatedAtEpochMillis = 1_000L,
                            iconKey = "work",
                            accentColorKey = "blue",
                            sortOrder = 1,
                        ),
                        CustomFolderEntity(
                            folderId = "f-alpha",
                            displayName = "Alpha",
                            normalizedName = "alpha",
                            createdAtEpochMillis = 1_000L,
                            updatedAtEpochMillis = 1_000L,
                            iconKey = null,
                            accentColorKey = null,
                            sortOrder = 1,
                        ),
                    ),
                )

                val initial = dao.observeAllFolders().first()
                assertEquals(listOf("Zeta", "Alpha", "beta"), initial.map { it.displayName })
                assertEquals("star", initial[0].iconKey)
                assertEquals("amber", initial[0].accentColorKey)

                dao.updateSortOrders(
                    orderedFolderIds = listOf("f-beta", "f-zeta", "f-alpha"),
                    updatedAtEpochMillis = 2_000L,
                )
                val reordered = dao.getAllFolders()
                assertEquals(listOf("beta", "Zeta", "Alpha"), reordered.map { it.displayName })
                assertEquals(listOf(0, 1, 2), reordered.map { it.sortOrder })
            } finally {
                db.close()
            }
        }

    private fun seedVersion49Database(context: Context) {
        val pre50Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 49 }
        val v49Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(49) {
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
                            pre50Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `custom_folders` (
                                    `folder_id`, `display_name`, `normalized_name`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES
                                    ('f-work', 'Work', 'work', 1796000000000, 1796000000000),
                                    ('f-bills', 'Bills', 'bills', 1796000000000, 1796000000000),
                                    ('f-travel', 'Travel', 'travel', 1796000000000, 1796000000000)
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
        FrameworkSQLiteOpenHelperFactory().create(v49Config).use { helper ->
            helper.writableDatabase
        }
    }
}
