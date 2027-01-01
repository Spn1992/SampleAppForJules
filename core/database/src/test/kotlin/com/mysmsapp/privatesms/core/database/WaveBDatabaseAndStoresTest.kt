package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveBDatabaseAndStoresTest {
    @Test
    fun `MIGRATION_11_12 adds mute and custom folder columns and 100k composite indexes without data loss`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "migration_11_12_test.db"
            context.deleteDatabase(dbName)

            val helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(11) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    DatabaseMigrations.MIGRATION_10_11.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `thread_triage_state` (
                                            `thread_key`, `is_pinned`, `pinned_at_millis`, `is_starred`, `is_archived`, `updated_at_millis`
                                        ) VALUES ('thread-11', 1, 1000, 0, 0, 1000)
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

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val sqliteDb = migratedDb.openHelper.readableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }

                val existingIndexes =
                    buildSet {
                        sqliteDb.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { cursor ->
                            while (cursor.moveToNext()) {
                                add(cursor.getString(0))
                            }
                        }
                    }
                assertTrue("index_thread_triage_state_is_muted" in existingIndexes)
                assertTrue("index_inbox_thread_summaries_custom_folder_name" in existingIndexes)
                assertTrue("index_message_meta_storage_state_address" in existingIndexes)
                assertTrue("index_sms_message_meta_category_timestampEpochMillis" in existingIndexes)

                val existingTriage = migratedDb.threadTriageStateDao().getByThreadKey("thread-11")
                assertNotNull(existingTriage)
                assertTrue(existingTriage!!.isPinned)
                assertFalse("Default is_muted must be false after v11->v12 migration", existingTriage.isMuted)

                migratedDb.threadTriageStateDao().upsert(existingTriage.copy(isMuted = true, updatedAtMillis = 2000L))
                assertTrue(migratedDb.threadTriageStateDao().getByThreadKey("thread-11")!!.isMuted)
            } finally {
                migratedDb.close()
                context.deleteDatabase(dbName)
            }
        }

    @Test
    fun `DefaultInboxTabPreferencesStore and RetentionPreferencesStore persist safe defaults and updates`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val tabStore = DefaultInboxTabPreferencesStore(db.appMetadataDao())
                assertEquals(InboxFilterTab.ALL_MESSAGES, tabStore.observeDefaultTab().first())
                tabStore.setDefaultTab(InboxFilterTab.TRANSACTIONS)
                assertEquals(InboxFilterTab.TRANSACTIONS, tabStore.observeDefaultTab().first())

                val retentionStore = RetentionPreferencesStore(db.appMetadataDao())
                val initial = retentionStore.getPreferences()
                assertFalse("All retention windows must default to OFF", initial.hasAnyEnabled)
                assertEquals(OtpRetentionWindow.OFF, initial.otp)
                assertEquals(FolderRetentionWindow.OFF, initial.promotions)
                assertEquals(FolderRetentionWindow.OFF, initial.blocked)
                assertEquals(FolderRetentionWindow.OFF, initial.spam)
                assertTrue("keepUnread must default to true", initial.keepUnread)
                assertEquals(RecycleBinRetentionWindow.DAYS_30, initial.recycleBin)

                retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_3)
                retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_30)
                retentionStore.setBlockedRetention(FolderRetentionWindow.DAYS_7)
                retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_365)
                retentionStore.setKeepUnread(false)
                retentionStore.setRecycleBinRetention(RecycleBinRetentionWindow.DAYS_90)

                val updated = retentionStore.observePreferences().first()
                assertTrue(updated.hasAnyEnabled)
                assertEquals(OtpRetentionWindow.DAYS_3, updated.otp)
                assertEquals(FolderRetentionWindow.DAYS_30, updated.promotions)
                assertEquals(FolderRetentionWindow.DAYS_7, updated.blocked)
                assertEquals(FolderRetentionWindow.DAYS_365, updated.spam)
                assertFalse(updated.keepUnread)
                assertEquals(RecycleBinRetentionWindow.DAYS_90, updated.recycleBin)

                // Corrupted values must safely fall back to defaults
                db.appMetadataDao().upsertValue(
                    key = RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD,
                    value = "corrupted-boolean",
                    nowMillis = 5_000L,
                )
                db.appMetadataDao().upsertValue(
                    key = RetentionPreferencesStore.KEY_RETENTION_RECYCLE_BIN,
                    value = "corrupted-window",
                    nowMillis = 5_001L,
                )
                val recovered = retentionStore.getPreferences()
                assertTrue(recovered.keepUnread)
                assertEquals(RecycleBinRetentionWindow.DAYS_30, recovered.recycleBin)
            } finally {
                db.close()
            }
        }

    @Test
    fun `BlockRuleMatcher matches SENDER, HEADER, PREFIX, and KEYWORD rules deterministically`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val dao = db.blockRuleDao()
                dao.upsertRule(
                    BlockRuleEntity("r1", BlockRuleType.SENDER.name, "+919800001234", "+919800001234", 1L, 1L),
                )
                dao.upsertRule(
                    BlockRuleEntity("r2", BlockRuleType.HEADER.name, "LOANBK", "LOANBK", 1L, 1L),
                )
                dao.upsertRule(
                    BlockRuleEntity("r3", BlockRuleType.PREFIX.name, "140", "140", 1L, 1L),
                )
                dao.upsertRule(
                    BlockRuleEntity("r4", BlockRuleType.KEYWORD.name, "guaranteed jackpot", "guaranteed jackpot", 1L, 1L),
                )

                val matcher = BlockRuleMatcher(dao)
                assertTrue(matcher.isBlocked("+91 98000 01234", "Hello", isSavedContact = false))
                assertTrue(matcher.isBlocked("VM-LOANBK-P", "Offer", isSavedContact = false))
                assertTrue(matcher.isBlocked("1409876543", "Telemarketing", isSavedContact = false))
                assertTrue(matcher.isBlocked("+919999999999", "Claim your GUARANTEED JACKPOT today", isSavedContact = false))
                assertFalse(matcher.isBlocked("AD-HDFCBK-S", "Your A/c XX1234 debited by Rs 500", isSavedContact = false))
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `BoundedMessageQueryDao keyset pagination excludes VAULT_OWNED and TRASH_OWNED rows`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val vaultDao = db.vaultTrashDao()
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 1L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 10L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 3_000L,
                        isRead = true,
                        displayTitle = "HDFC Bank",
                        previewSummary = "Paid Rs 500 at Swiggy",
                        createdAtMillis = 3_000L,
                        updatedAtMillis = 3_000L,
                    ),
                )
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 2L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 11L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 4_000L,
                        isRead = true,
                        displayTitle = "HDFC Bank",
                        previewSummary = "Secret vaulted Swiggy receipt",
                        createdAtMillis = 4_000L,
                        updatedAtMillis = 4_000L,
                    ),
                )
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 3L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 12L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 5_000L,
                        isRead = true,
                        displayTitle = "HDFC Bank",
                        previewSummary = "Trashed Swiggy receipt",
                        createdAtMillis = 5_000L,
                        updatedAtMillis = 5_000L,
                    ),
                )

                val page =
                    db.boundedMessageQueryDao().queryProviderBackedFilteredPage(
                        minTimestampMillis = null,
                        simSlot = null,
                        attachmentsOnly = false,
                        category = null,
                        cursorTimestampMillis = null,
                        cursorMessageMetaId = Long.MAX_VALUE,
                        limit = 50,
                    )
                assertEquals(1, page.size)
                assertEquals(MessageStorageState.PROVIDER_BACKED, page.single().storageState)
                assertEquals(10L, page.single().providerMessageId)
            } finally {
                db.close()
            }
        }

    @Test
    fun `ScopedInboxRepository deletes and renames custom folders along with dependent move rules`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val repo = ScopedInboxRepository(db)
                val folder =
                    CustomFolderEntity(
                        folderId = "fld-tax",
                        displayName = "Tax 2026",
                        normalizedName = "tax 2026",
                        createdAtEpochMillis = 100L,
                        updatedAtEpochMillis = 100L,
                    )
                db.customFolderDao().upsertFolder(folder)
                repo.applyMoveDecision(
                    anchorSms =
                        IncomingSms(
                            messageId = "sms:501",
                            sender = "AD-TAXIND-S",
                            body = "Your ITR receipt is ready",
                            timestampEpochMs = 1000L,
                        ),
                    targetCategory = SmsCategory.PERSONAL,
                    scope = RuleScope.SIMILAR_MESSAGES,
                    customFolderName = "Tax 2026",
                    nowEpochMs = 1000L,
                )

                val renamed = repo.renameCustomFolderAndRules(folder, "FY26 Taxes", nowEpochMs = 2000L)
                assertEquals("FY26 Taxes", renamed.displayName)
                assertEquals(
                    "FY26 Taxes",
                    db
                        .scopedMoveRuleDao()
                        .getAllRules()
                        .single()
                        .customFolderName,
                )

                repo.deleteCustomFolderAndRules(renamed.folderId, renamed.displayName)
                assertTrue(db.customFolderDao().getAllFolders().isEmpty())
                assertTrue(db.scopedMoveRuleDao().getAllRules().isEmpty())
            } finally {
                db.close()
            }
        }

    private fun buildInMemoryDb(): PrivateSmsDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
    }
}
