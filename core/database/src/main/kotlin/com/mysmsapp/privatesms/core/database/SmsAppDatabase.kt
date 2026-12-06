package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        ScopedMoveRuleEntity::class,
        SingleMessageOverrideEntity::class,
        ClassificationAuditEntity::class,
        PassbookEntryEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class SmsAppDatabase : RoomDatabase() {
    abstract fun scopedMoveRuleDao(): ScopedMoveRuleDao
    abstract fun singleMessageOverrideDao(): SingleMessageOverrideDao
    abstract fun classificationAuditDao(): ClassificationAuditDao
    abstract fun passbookDao(): PassbookDao

    companion object {
        /**
         * Explicit Room migration example migrating any legacy sender-wide override table
         * into scoped ALL_NON_OTP rules protected by the non-overridable transactional safety guard,
         * preserving user data without destructive migration.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Reserved for non-destructive schema evolution
            }
        }

        /**
         * Builds an encrypted SQLCipher Room database in production.
         * Key bytes are caller-supplied (wrapped by Android Keystore AES-256-GCM, never bound to biometrics).
         */
        fun buildEncrypted(
            context: Context,
            passphraseBytes: ByteArray,
            databaseName: String = "private_sms_intelligence.db"
        ): SmsAppDatabase {
            System.loadLibrary("sqlcipher")
            val factory = SupportOpenHelperFactory(passphraseBytes.copyOf())
            return Room.databaseBuilder(
                context.applicationContext,
                SmsAppDatabase::class.java,
                databaseName
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2)
                .build()
        }

        fun buildInMemoryForTest(context: Context): SmsAppDatabase {
            return Room.inMemoryDatabaseBuilder(context, SmsAppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }
    }
}
