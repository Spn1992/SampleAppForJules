package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class LegacyDatabaseImporterTest {
    private lateinit var context: Context
    private lateinit var targetDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearLegacyRupeeVaultPrefs()
        cleanupDbFiles(
            DatabaseMigrations.DATABASE_NAME,
            LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME,
            LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME,
            "migration_v1_v2_test.db",
        )
        targetDb =
            Room
                .databaseBuilder(
                    context,
                    PrivateSmsDatabase::class.java,
                    DatabaseMigrations.DATABASE_NAME,
                ).addMigrations(*DatabaseMigrations.allMigrations)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        targetDb.close()
        clearLegacyRupeeVaultPrefs()
        cleanupDbFiles(
            DatabaseMigrations.DATABASE_NAME,
            LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME,
            LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME,
            "migration_v1_v2_test.db",
        )
    }

    @Test
    fun `explicit Migration 1 to 2 preserves app_metadata and creates all consolidated tables without destructive fallback`() =
        runTest {
            val dbName = "migration_v1_v2_test.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()

            // Seed a real version-1 PrivateSmsDatabase matching 1.json schema
            SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v1 ->
                v1.version = 1
                v1.execSQL(
                    "CREATE TABLE IF NOT EXISTS `app_metadata` (`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, PRIMARY KEY(`metadata_key`))",
                )
                v1.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
                )
                v1.execSQL(
                    "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
                )
                v1.execSQL(
                    "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES (42, '3fab0d6bf1afad28469d04cc8596228a')",
                )
                v1.execSQL(
                    "INSERT INTO app_metadata VALUES ('bootstrap_v1', 'preserved', 1000, 2000)",
                )
            }

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .build()

            try {
                val preserved = migratedDb.appMetadataDao().getByKey("bootstrap_v1")
                assertNotNull(preserved)
                assertEquals("preserved", preserved?.metadataValue)

                // Verify newly migrated tables accept writes cleanly
                val rule =
                    ScopedMoveRule(
                        ruleId = "rule_v2_1",
                        normalizedSender = "HDFCBK",
                        displaySender = "AX-HDFCBK-S",
                        scope = RuleScope.SIMILAR_MESSAGES,
                        targetCategory = SmsCategory.PROMOTIONS,
                        normalizedTemplateHash = "a".repeat(64),
                        intentLabels = setOf(MessageLabel.OFFER),
                        createdAtEpochMs = 3000L,
                        updatedAtEpochMs = 3000L,
                    )
                migratedDb.scopedMoveRuleDao().upsertRule(ScopedMoveRuleEntity.fromModel(rule))
                assertEquals(1, migratedDb.scopedMoveRuleDao().countAll())
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `LegacyDatabaseImporter copies transactions, overrides, and move rules idempotently and cleans up only after verification`() =
        runTest {
            seedLegacyRupeeVaultDb(context.getDatabasePath(LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME))
            seedLegacyIntelligenceDb(context.getDatabasePath(LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME))

            val keyCleanupCalls = AtomicInteger(0)
            val importer =
                LegacyDatabaseImporter(
                    context = context,
                    targetDatabase = targetDb,
                    opener = hostSqliteOpener(),
                    keyCleanup = { keyCleanupCalls.incrementAndGet() },
                    clockMillis = { 1_765_000_000_000L },
                )

            // First run migrates everything
            val firstResult = importer.importIfNeeded()
            assertTrue(firstResult is LegacyImportResult.Migrated)
            val migrated = firstResult as LegacyImportResult.Migrated
            assertEquals(1, migrated.smsMessageCount)
            assertEquals(1, migrated.financialAccountCount)
            assertEquals(1, migrated.financialTransactionCount)
            assertEquals(1, migrated.userOverrideCount)
            assertEquals(1, migrated.smartReminderCount)
            assertEquals(1, migrated.scopedMoveRuleCount)
            assertEquals(1, migrated.singleMessageOverrideCount)
            assertEquals(1, migrated.classificationAuditCount)

            // Verify all records exist in canonical privatesms_encrypted.db
            val txns = targetDb.passbookDao().getTransactionsSnapshot()
            assertEquals(1, txns.size)
            assertEquals("txn_legacy_1", txns.single().id)
            assertEquals(149_900L, txns.single().amountPaise)

            val overrides = targetDb.passbookDao().getOverridesSnapshot()
            assertEquals(1, overrides.size)
            assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, overrides.single().overriddenState)
            assertEquals("Rent Transfer", overrides.single().overriddenMerchantName)

            val rules = targetDb.scopedMoveRuleDao().getAllRules()
            assertEquals(1, rules.size)
            assertEquals("rule_legacy_1", rules.single().ruleId)
            assertEquals("HDFCBK", rules.single().normalizedSender)

            val completionFlag = targetDb.appMetadataDao().getByKey(LegacyDatabaseImporter.METADATA_KEY_IMPORT_COMPLETED)
            assertEquals("true", completionFlag?.metadataValue)

            // Legacy files and key alias cleaned up after verification
            assertFalse(context.getDatabasePath(LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME).exists())
            assertFalse(context.getDatabasePath(LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME).exists())
            assertEquals(1, keyCleanupCalls.get())

            // Second run is a clean idempotent no-op with zero duplicate rows
            val secondResult = importer.importIfNeeded()
            assertEquals(LegacyImportResult.AlreadyCompleted, secondResult)
            assertEquals(1, targetDb.passbookDao().countTransactions())
            assertEquals(1, targetDb.passbookDao().countOverrides())
            assertEquals(1, targetDb.scopedMoveRuleDao().countAll())
            assertEquals(1, keyCleanupCalls.get())
        }

    @Test
    fun `LegacyDatabaseImporter preserves legacy database files and keys when verification fails`() =
        runTest {
            val rvFile = context.getDatabasePath(LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME)
            val intelFile = context.getDatabasePath(LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME)
            seedLegacyRupeeVaultDb(rvFile)
            seedLegacyIntelligenceDb(intelFile)

            val keyCleanupCalls = AtomicInteger(0)
            val failingImporter =
                LegacyDatabaseImporter(
                    context = context,
                    targetDatabase = targetDb,
                    opener = hostSqliteOpener(),
                    keyCleanup = { keyCleanupCalls.incrementAndGet() },
                    verifyAfterCommit = { false },
                )

            var threw = false
            try {
                failingImporter.importIfNeeded()
            } catch (_: IllegalStateException) {
                threw = true
            }
            assertTrue(threw)
            assertTrue("Legacy RupeeVault DB must remain intact on verification failure", rvFile.exists())
            assertTrue("Legacy Intelligence DB must remain intact on verification failure", intelFile.exists())
            assertEquals(0, keyCleanupCalls.get())
            assertEquals(
                null,
                targetDb.appMetadataDao().getByKey(LegacyDatabaseImporter.METADATA_KEY_IMPORT_COMPLETED),
            )
        }

    private fun hostSqliteOpener(): LegacyDatabaseOpener =
        LegacyDatabaseOpener { file, _ ->
            val config =
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(file.absolutePath)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: SupportSQLiteDatabase) = Unit

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit

                            override fun onDowngrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build()
            FrameworkSQLiteOpenHelperFactory().create(config)
        }

    private fun seedLegacyRupeeVaultDb(dbFile: File) {
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL(
                """
                CREATE TABLE sms_message_meta (
                    smsId TEXT PRIMARY KEY NOT NULL,
                    senderAddress TEXT NOT NULL,
                    previewBody TEXT NOT NULL,
                    timestampEpochMillis INTEGER NOT NULL,
                    simSlot INTEGER NOT NULL,
                    category TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE financial_accounts (
                    accountId TEXT PRIMARY KEY NOT NULL,
                    institution TEXT NOT NULL,
                    displayName TEXT NOT NULL,
                    accountKind TEXT NOT NULL,
                    last4 TEXT NOT NULL,
                    reportedBalancePaise INTEGER,
                    availableCreditLimitPaise INTEGER,
                    cycleUpiSpendPaise INTEGER NOT NULL,
                    lastSmsTimestampMillis INTEGER NOT NULL,
                    lastSmsId TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE financial_transactions (
                    id TEXT PRIMARY KEY NOT NULL,
                    sourceSmsId TEXT NOT NULL,
                    pairedSourceSmsId TEXT,
                    accountId TEXT NOT NULL,
                    counterpartyAccountId TEXT,
                    institution TEXT NOT NULL,
                    accountKind TEXT NOT NULL,
                    last4 TEXT NOT NULL,
                    counterpartyLast4 TEXT,
                    state TEXT NOT NULL,
                    mandateStatus TEXT NOT NULL,
                    supersededByTransactionId TEXT,
                    matchedMandateId TEXT,
                    umnOrMandateRef TEXT,
                    rrn TEXT,
                    merchantRaw TEXT NOT NULL,
                    merchantNormalized TEXT NOT NULL,
                    merchantDisplayName TEXT NOT NULL,
                    amountPaise INTEGER NOT NULL,
                    maxMandateCapPaise INTEGER,
                    scheduledDebitEpochMillis INTEGER,
                    occurredAtEpochMillis INTEGER NOT NULL,
                    paymentRail TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    reportedBalanceAfterPaise INTEGER,
                    availableLimitAfterPaise INTEGER,
                    confidence REAL NOT NULL,
                    userOverridden INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE user_transaction_overrides (
                    transactionId TEXT PRIMARY KEY NOT NULL,
                    overriddenState TEXT,
                    overriddenMerchantName TEXT,
                    updatedAtEpochMillis INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE smart_reminders (
                    reminderId TEXT PRIMARY KEY NOT NULL,
                    sourceSmsId TEXT NOT NULL,
                    linkedTransactionId TEXT NOT NULL,
                    title TEXT NOT NULL,
                    provider TEXT NOT NULL,
                    amountPaise INTEGER NOT NULL,
                    dueAtEpochMillis INTEGER NOT NULL,
                    umnOrMandateRef TEXT,
                    accountLast4 TEXT NOT NULL,
                    state TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )

            db.execSQL(
                "INSERT INTO sms_message_meta VALUES ('sms_legacy_1', 'AD-HDFCBK-T', 'INR 1,499.00 debited from A/c XX1234', 1763100000000, 1, 'Transactions', 1000, 1000)",
            )
            db.execSQL(
                "INSERT INTO financial_accounts VALUES ('acct_hdfc_1234', 'HDFC Bank', 'HDFC Bank ··1234', 'BANK_ACCOUNT', '1234', 5000000, NULL, 0, 1763100000000, 'sms_legacy_1', 1000, 1000)",
            )
            db.execSQL(
                """
                INSERT INTO financial_transactions VALUES (
                    'txn_legacy_1', 'sms_legacy_1', NULL, 'acct_hdfc_1234', NULL,
                    'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL,
                    'POSTED_EXPENSE', 'NONE', NULL, NULL, NULL, '432198765432',
                    'SWIGGY', 'swiggy', 'Swiggy', 149900, NULL, NULL, 1763100000000,
                    'UPI', 'DEBIT', 5000000, NULL, 0.99, 1, 1000, 1000
                )
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO user_transaction_overrides VALUES ('txn_legacy_1', 'INTERNAL_TRANSFER', 'Rent Transfer', 1763100500000)",
            )
            db.execSQL(
                "INSERT INTO smart_reminders VALUES ('rem_legacy_1', 'sms_legacy_1', 'txn_legacy_1', 'AutoPay', 'HDFC Bank ··1234', 149900, 1763186400000, 'UMN123', '1234', 'ACTIVE', 1000, 1000)",
            )
        }
    }

    private fun seedLegacyIntelligenceDb(dbFile: File) {
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL(
                """
                CREATE TABLE scoped_move_rules (
                    ruleId TEXT PRIMARY KEY NOT NULL,
                    normalizedSender TEXT NOT NULL,
                    displaySender TEXT NOT NULL,
                    scope TEXT NOT NULL,
                    targetCategory TEXT NOT NULL,
                    customFolderName TEXT,
                    normalizedTemplateHash TEXT NOT NULL,
                    scopedCompositeKey TEXT NOT NULL,
                    intentLabelsCsv TEXT NOT NULL,
                    createdAtEpochMs INTEGER NOT NULL,
                    updatedAtEpochMs INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE single_message_overrides (
                    messageId TEXT PRIMARY KEY NOT NULL,
                    targetCategory TEXT NOT NULL,
                    customFolderName TEXT,
                    updatedAtEpochMs INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE classification_audit_records (
                    messageId TEXT PRIMARY KEY NOT NULL,
                    category TEXT NOT NULL,
                    customFolderName TEXT,
                    labelsCsv TEXT NOT NULL,
                    transactionScore REAL NOT NULL,
                    promotionScore REAL NOT NULL,
                    confidence REAL NOT NULL,
                    traiSuffix TEXT NOT NULL,
                    traiPriorWeight REAL NOT NULL,
                    winningRuleId TEXT NOT NULL,
                    rulePackVersion TEXT NOT NULL,
                    normalizedTemplateHash TEXT NOT NULL,
                    phishingFlagged INTEGER NOT NULL,
                    passbookEligible INTEGER NOT NULL,
                    visibleInAllMessages INTEGER NOT NULL,
                    evaluatedAtEpochMs INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            val hash64 = "b".repeat(64)
            db.execSQL(
                "INSERT INTO scoped_move_rules VALUES ('rule_legacy_1', 'HDFCBK', 'AX-HDFCBK-S', 'SIMILAR_MESSAGES', 'PROMOTIONS', NULL, '$hash64', 'HDFCBK|$hash64|OFFER', 'OFFER', 2000, 2000)",
            )
            db.execSQL(
                "INSERT INTO single_message_overrides VALUES ('msg_legacy_override_1', 'PROMOTIONS', NULL, 2000)",
            )
            db.execSQL(
                "INSERT INTO classification_audit_records VALUES ('msg_legacy_override_1', 'PROMOTIONS', NULL, 'OFFER', 0.1, 0.9, 0.95, 'S', 0.2, 'rule_legacy_1', '1.0', '$hash64', 0, 0, 1, 2000)",
            )
        }
    }

    @Test
    fun `LegacyDatabaseImporter normalizes mixed-case single_message_overrides targetCategory to uppercase`() =
        runTest {
            val legacyIntelFile = context.getDatabasePath(LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME)
            seedLegacyIntelligenceDb(legacyIntelFile)
            SQLiteDatabase.openOrCreateDatabase(legacyIntelFile, null).use { db ->
                db.execSQL(
                    "INSERT INTO single_message_overrides VALUES ('msg_legacy_spam_lower', 'spam', NULL, 2001)",
                )
                db.execSQL(
                    "INSERT INTO single_message_overrides VALUES ('msg_legacy_personal_mixed', ' Personal ', NULL, 2002)",
                )
            }

            val importer =
                LegacyDatabaseImporter(
                    context = context,
                    targetDatabase = targetDb,
                    opener = hostSqliteOpener(),
                    keyCleanup = {},
                    clockMillis = { 1_765_000_000_000L },
                )

            val result = importer.importIfNeeded()
            assertTrue(result is LegacyImportResult.Migrated)

            val imported =
                targetDb
                    .singleMessageOverrideDao()
                    .getAllOverrides()
                    .associate { it.messageId to it.targetCategory }
            assertEquals("SPAM", imported["msg_legacy_spam_lower"])
            assertEquals("PERSONAL", imported["msg_legacy_personal_mixed"])
            assertEquals(
                setOf("msg_legacy_override_1", "msg_legacy_personal_mixed"),
                targetDb.singleMessageOverrideDao().getNonSpamMessageIds().toSet(),
            )
        }

    @Test
    fun `SqlCipherLegacyDatabaseOpener unwraps legacy key from standard Base64 payloads`() {
        val secretKey = testAes256Key()
        val expectedPassphrase = "legacy-rupeevault-passphrase-bytes".encodeToByteArray()
        val (ivB64, ciphertextB64) = encryptLegacyKeyEnvelope(secretKey, expectedPassphrase)

        writeLegacyRupeeVaultPrefs(ivB64 = ivB64, ciphertextB64 = ciphertextB64)
        val opener = SqlCipherLegacyDatabaseOpener(context = context, keyProvider = stubDatabaseKeyProvider())

        val unwrapped = opener.unwrapRupeeVaultLegacyKey(secretKeyProvider = { secretKey })

        assertArrayEquals(expectedPassphrase, unwrapped)
    }

    @Test
    fun `SqlCipherLegacyDatabaseOpener unwraps legacy key from whitespace-wrapped Base64 payloads`() {
        val secretKey = testAes256Key()
        val expectedPassphrase = "legacy-rupeevault-whitespace-payload".encodeToByteArray()
        val (ivB64, ciphertextB64) = encryptLegacyKeyEnvelope(secretKey, expectedPassphrase)
        val wrappedIvB64 = " ${ivB64.chunked(4).joinToString("\r\n\t ")} \n"
        val wrappedCiphertextB64 = "\n\t${ciphertextB64.chunked(8).joinToString(" \n\r\t")} "

        writeLegacyRupeeVaultPrefs(ivB64 = wrappedIvB64, ciphertextB64 = wrappedCiphertextB64)
        val opener = SqlCipherLegacyDatabaseOpener(context = context, keyProvider = stubDatabaseKeyProvider())

        val unwrapped = opener.unwrapRupeeVaultLegacyKey(secretKeyProvider = { secretKey })

        assertArrayEquals(expectedPassphrase, unwrapped)
    }

    @Test
    fun `SqlCipherLegacyDatabaseOpener throws IllegalArgumentException for malformed Base64 payloads`() {
        val secretKey = testAes256Key()
        val (validIvB64, validCiphertextB64) =
            encryptLegacyKeyEnvelope(secretKey, "malformed-test".encodeToByteArray())
        val opener = SqlCipherLegacyDatabaseOpener(context = context, keyProvider = stubDatabaseKeyProvider())

        writeLegacyRupeeVaultPrefs(ivB64 = "not-valid-base64!!!", ciphertextB64 = validCiphertextB64)
        assertThrows(IllegalArgumentException::class.java) {
            opener.unwrapRupeeVaultLegacyKey(secretKeyProvider = { secretKey })
        }

        writeLegacyRupeeVaultPrefs(ivB64 = validIvB64, ciphertextB64 = "invalid@@@base64")
        assertThrows(IllegalArgumentException::class.java) {
            opener.unwrapRupeeVaultLegacyKey(secretKeyProvider = { secretKey })
        }
    }

    @Test
    fun `SqlCipherLegacyDatabaseOpener returns null when legacy preference entries are missing before decoding`() {
        val opener = SqlCipherLegacyDatabaseOpener(context = context, keyProvider = stubDatabaseKeyProvider())
        val keystoreLookups = AtomicInteger(0)

        writeLegacyRupeeVaultPrefs(ivB64 = "not-valid-base64!!!", ciphertextB64 = null)
        assertNull(
            opener.unwrapRupeeVaultLegacyKey(
                secretKeyProvider = {
                    keystoreLookups.incrementAndGet()
                    testAes256Key()
                },
            ),
        )

        writeLegacyRupeeVaultPrefs(ivB64 = null, ciphertextB64 = "not-valid-base64!!!")
        assertNull(
            opener.unwrapRupeeVaultLegacyKey(
                secretKeyProvider = {
                    keystoreLookups.incrementAndGet()
                    testAes256Key()
                },
            ),
        )

        assertEquals(0, keystoreLookups.get())
    }

    private fun testAes256Key(): SecretKeySpec = SecretKeySpec(ByteArray(32) { idx -> (idx + 1).toByte() }, "AES")

    private fun encryptLegacyKeyEnvelope(
        secretKey: SecretKeySpec,
        plaintext: ByteArray,
    ): Pair<String, String> {
        val iv = ByteArray(12) { idx -> (0xA0 + idx).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext)
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(iv) to encoder.encodeToString(ciphertext)
    }

    private fun writeLegacyRupeeVaultPrefs(
        ivB64: String?,
        ciphertextB64: String?,
    ) {
        val editor =
            context
                .getSharedPreferences(SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
        if (ivB64 != null) {
            editor.putString(SqlCipherLegacyDatabaseOpener.LEGACY_WRAPPED_IV_KEY, ivB64)
        }
        if (ciphertextB64 != null) {
            editor.putString(SqlCipherLegacyDatabaseOpener.LEGACY_WRAPPED_SECRET_KEY, ciphertextB64)
        }
        editor.commit()
    }

    private fun clearLegacyRupeeVaultPrefs() {
        context
            .getSharedPreferences(SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun stubDatabaseKeyProvider(): DatabaseKeyProvider =
        object : DatabaseKeyProvider {
            override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()

            override fun getOrCreateDatabaseKey(): ByteArray = ByteArray(32)
        }

    private fun cleanupDbFiles(vararg names: String) {
        for (name in names) {
            val base = context.getDatabasePath(name)
            listOf(
                base,
                File("${base.absolutePath}-wal"),
                File("${base.absolutePath}-shm"),
                File("${base.absolutePath}-journal"),
            ).forEach { if (it.exists()) it.delete() }
        }
    }
}
