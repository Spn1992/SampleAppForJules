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
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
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
class WaveN57BillReconciliationMigrationTest {
    private val dbName = "wave_n57_migration_26_27_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_26_27 adds nullable matched_transaction_id without data loss and excludes vaulted or trashed bills`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion26Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val reminderDao = migratedDb.reminderScheduleDao()
                val legacy = reminderDao.getReminderWithSchedules("rem-v26-bill-1")?.reminder
                assertNotNull(legacy)
                assertEquals("BESCOM Electricity Bill", legacy?.title)
                assertEquals(184_000L, legacy?.amountPaise)
                assertNull(legacy?.matchedTransactionId)

                // Verify idempotency: running MIGRATION_26_27 again must not fail
                DatabaseMigrations.MIGRATION_26_27.migrate(migratedDb.openHelper.writableDatabase)

                // Persist matched_transaction_id and verify round-trip + reopen clearing
                reminderDao.markReminderCompletedWithTransaction(
                    reminderId = "rem-v26-bill-1",
                    status = ReminderStatus.COMPLETED.name,
                    matchedTransactionId = "txn-passbook-101",
                    updatedAtEpochMillis = 1_795_100_000_000L,
                )
                val completed = reminderDao.getReminderWithSchedules("rem-v26-bill-1")?.reminder
                assertEquals(ReminderStatus.COMPLETED.name, completed?.status)
                assertEquals("txn-passbook-101", completed?.matchedTransactionId)

                reminderDao.reopenReminderByUser(
                    reminderId = "rem-v26-bill-1",
                    status = ReminderStatus.ACTIVE.name,
                    updatedAtEpochMillis = 1_795_200_000_000L,
                )
                val reopened = reminderDao.getReminderWithSchedules("rem-v26-bill-1")?.reminder
                assertEquals(ReminderStatus.ACTIVE.name, reopened?.status)
                assertNull(reopened?.matchedTransactionId)
                assertEquals(1_795_200_000_000L, reopened?.userModifiedAtEpochMillis)

                verifyOpenBillVaultTrashExclusions(migratedDb)
            } finally {
                migratedDb.close()
            }
        }

    private suspend fun verifyOpenBillVaultTrashExclusions(db: PrivateSmsDatabase) {
        val reminderDao = db.reminderScheduleDao()
        val vaultTrashDao = db.vaultTrashDao()
        val now = 1_795_300_000_000L

        reminderDao.upsertReminders(
            listOf(
                ReminderEntity(
                    reminderId = "rem-vault-bill",
                    sourceMessageId = 9001L,
                    reminderType = ReminderType.BILL.name,
                    title = "Vaulted Credit Card Bill",
                    providerName = "HDFC Bank",
                    eventEpochMillis = now + 86_400_000L,
                    amountPaise = 250_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                ReminderEntity(
                    reminderId = "rem-trash-bill",
                    sourceMessageId = 9002L,
                    reminderType = ReminderType.BILL.name,
                    title = "Trashed Utility Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = now + 86_400_000L,
                    amountPaise = 150_000L,
                    status = ReminderStatus.SUGGESTED.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
        seedSuppressedMessage(
            vaultTrashDao = vaultTrashDao,
            address = "AX-HDFCBK",
            providerId = 9001L,
            state = MessageStorageState.VAULT_OWNED,
            now = now,
        )
        seedSuppressedMessage(
            vaultTrashDao = vaultTrashDao,
            address = "AX-BESCOM",
            providerId = 9002L,
            state = MessageStorageState.TRASH_OWNED,
            now = now,
        )

        val openBills = reminderDao.getOpenBillRemindersWithSchedules().map { it.reminder.reminderId }.toSet()
        assertTrue("rem-v26-bill-1" in openBills)
        assertFalse("rem-vault-bill" in openBills)
        assertFalse("rem-trash-bill" in openBills)
    }

    private suspend fun seedSuppressedMessage(
        vaultTrashDao: VaultTrashDao,
        address: String,
        providerId: Long,
        state: MessageStorageState,
        now: Long,
    ) {
        val metaId =
            vaultTrashDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = state,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = "Suppressed bill",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        vaultTrashDao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = providerId,
                suppressedProviderUri = "content://sms/$providerId",
                envelopeFingerprint = "fp-$providerId",
                ownershipState = state,
                createdAtMillis = now,
            ),
        )
    }

    private fun seedVersion26Database(context: Context) {
        val pre27Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 26 }
        val v26Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(26) {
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
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre27Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `reminders` (
                                    `reminder_id`, `source_message_id`, `reminder_type`, `title`,
                                    `provider_name`, `event_epoch_millis`, `amount_paise`, `reference_code`,
                                    `status`, `recurrence_rule`, `created_at_epoch_millis`,
                                    `updated_at_epoch_millis`, `user_modified_at_epoch_millis`
                                ) VALUES (
                                    'rem-v26-bill-1', 42, 'BILL', 'BESCOM Electricity Bill',
                                    'BESCOM', 1795500000000, 184000, 'CA 123456',
                                    'ACTIVE', NULL, 1795000000000,
                                    1795000000000, NULL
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
        FrameworkSQLiteOpenHelperFactory().create(v26Config).writableDatabase.close()
    }
}
