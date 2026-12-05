package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.mysmsapp.privatesms.core.security.AndroidKeystoreMasterKeyWrapper
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.SqlCipherPassphraseManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

@Database(
    entities = [
        MessageMetaEntity::class,
        ArchivedSmsEnvelopeEntity::class,
        ArchivedMmsPduEntity::class,
        ArchivedMmsAddrEntity::class,
        ArchivedMmsPartEntity::class,
        SuppressionTombstoneEntity::class,
        VaultedThreadEntity::class,
        MessageSearchFtsEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
@TypeConverters(DatabaseTypeConverters::class)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun vaultTrashDao(): VaultTrashDao

    companion object {
        const val DATABASE_NAME = "privatesms_encrypted.db"

        /**
         * Explicit, non-destructive migration (`SPEC.md` Section 6: never use
         * `fallbackToDestructiveMigration` in production).
         * Migrates legacy v1 `message_meta` rows (defaulting active rows to `PROVIDER_BACKED`)
         * and creates the SQLCipher vault/trash archive & tombstone tables.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    ALTER TABLE `message_meta`
                    ADD COLUMN `storage_state` TEXT NOT NULL DEFAULT 'PROVIDER_BACKED'
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    ALTER TABLE `message_meta`
                    ADD COLUMN `origin_before_trash` TEXT
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    ALTER TABLE `message_meta`
                    ADD COLUMN `trashed_at_millis` INTEGER
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    ALTER TABLE `message_meta`
                    ADD COLUMN `purge_eligible_at_millis` INTEGER
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state` ON `message_meta` (`storage_state`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_thread_id_storage_state` ON `message_meta` (`thread_id`, `storage_state`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_purge_eligible_at_millis` ON `message_meta` (`purge_eligible_at_millis`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `suppression_tombstone` (
                        `tombstone_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `message_meta_id` INTEGER NOT NULL,
                        `protocol` TEXT NOT NULL,
                        `suppressed_provider_id` INTEGER NOT NULL,
                        `suppressed_provider_uri` TEXT NOT NULL,
                        `envelope_fingerprint` TEXT NOT NULL,
                        `ownership_state` TEXT NOT NULL,
                        `created_at_millis` INTEGER NOT NULL,
                        FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_suppression_tombstone_message_meta_id` ON `suppression_tombstone` (`message_meta_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_protocol_suppressed_provider_id` ON `suppression_tombstone` (`protocol`, `suppressed_provider_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_suppressed_provider_uri` ON `suppression_tombstone` (`suppressed_provider_uri`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_envelope_fingerprint` ON `suppression_tombstone` (`envelope_fingerprint`)"
                )
            }
        }
    }
}

/**
 * Builds the production Room database backed by SQLCipher (`net.zetetic:sqlcipher-android`)
 * using a random 256-bit key wrapped by an Android Keystore AES-256-GCM key that is NOT bound
 * to biometric enrollment (`SPEC.md` Section 5.1 & 6).
 */
object SqlCipherDatabaseFactory {
    fun createEncryptedDatabase(
        context: Context,
        keyWrapper: MasterKeyWrapper = AndroidKeystoreMasterKeyWrapper(),
        customOpenHelperFactory: SupportSQLiteOpenHelper.Factory? = null,
    ): PrivateSmsDatabase {
        val keyDir = File(context.noBackupFilesDir, "keystore_wrapped")
        val passphraseBytes = SqlCipherPassphraseManager(keyDir, keyWrapper).getOrCreateDatabaseKey()
        val factory = customOpenHelperFactory ?: run {
            System.loadLibrary("sqlcipher")
            SupportOpenHelperFactory(passphraseBytes)
        }
        return Room.databaseBuilder(
            context.applicationContext,
            PrivateSmsDatabase::class.java,
            PrivateSmsDatabase.DATABASE_NAME,
        )
            .openHelperFactory(factory)
            .addMigrations(PrivateSmsDatabase.MIGRATION_1_2)
            // Never call fallbackToDestructiveMigration() — user data safety is top priority.
            .build()
    }
}
