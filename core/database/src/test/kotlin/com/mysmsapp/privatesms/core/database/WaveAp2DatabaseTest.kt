package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyHealth
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.WrappingKeyRotationResult
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAp2DatabaseTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_14_15 preserves v14 rows and creates passbook overrides, budgets, and keyword rules tables`() =
        runBlocking {
            val v14DbName = "migration_v14_to_v15_test.db"
            context.deleteDatabase(v14DbName)
            context.getDatabasePath(v14DbName).parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v14DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(14) {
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
                                    DatabaseMigrations.MIGRATION_11_12.migrate(db)
                                    DatabaseMigrations.MIGRATION_12_13.migrate(db)
                                    DatabaseMigrations.MIGRATION_13_14.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (
                                            `metadata_key`, `metadata_value`,
                                            `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'v14_marker', 'preserved-v14', 1765000000000, 1765000000000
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

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v14DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
                assertEquals("preserved-v14", migratedDb.appMetadataDao().getByKey("v14_marker")?.metadataValue)

                migratedDb.passbookCategoryOverrideDao().upsert(
                    PassbookCategoryOverrideEntity(
                        transactionId = "txn-v15-1",
                        categoryName = "DINING",
                        updatedAtEpochMillis = 1_765_500_000_000L,
                    ),
                )
                assertEquals(
                    "DINING",
                    migratedDb
                        .passbookCategoryOverrideDao()
                        .getAllSnapshot()
                        .single()
                        .categoryName,
                )

                migratedDb.passbookMonthlyBudgetDao().upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 2_500_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = 1_765_500_000_000L,
                    ),
                )
                assertEquals(
                    2_500_000L,
                    migratedDb
                        .passbookMonthlyBudgetDao()
                        .getAllSnapshot()
                        .single()
                        .limitPaise,
                )

                migratedDb.keywordSortingRuleDao().upsert(
                    KeywordSortingRuleEntity(
                        ruleId = "kw-v15-1",
                        keyword = "invoice",
                        targetCategory = SmsCategory.TRANSACTIONS.name,
                        customFolderName = null,
                        matchMode = KeywordMatchMode.CONTAINS.name,
                        isEnabled = true,
                        priority = 10,
                        createdAtEpochMs = 1_765_500_000_000L,
                        updatedAtEpochMs = 1_765_500_000_000L,
                    ),
                )
                assertEquals(
                    "invoice",
                    migratedDb
                        .keywordSortingRuleDao()
                        .getEnabledSnapshot()
                        .single()
                        .keyword,
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(v14DbName)
            }
        }

    @Test
    fun `PassbookCategoryOverrideDao and PassbookMonthlyBudgetDao support CRUD and alert dismissal`() =
        runBlocking {
            val overrideDao = db.passbookCategoryOverrideDao()
            overrideDao.upsert(
                PassbookCategoryOverrideEntity("txn-1", "GROCERIES", 1_000L),
            )
            overrideDao.upsert(
                PassbookCategoryOverrideEntity("txn-2", "UTILITIES", 2_000L),
            )
            assertEquals(2, overrideDao.observeAll().first().size)
            overrideDao.deleteByTransactionIds(listOf("txn-1"))
            assertEquals(listOf("txn-2"), overrideDao.getAllSnapshot().map { it.transactionId })
            overrideDao.clearAll()
            assertTrue(overrideDao.getAllSnapshot().isEmpty())

            val budgetDao = db.passbookMonthlyBudgetDao()
            budgetDao.upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 1_500_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            budgetDao.upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("DINING"),
                    yearMonth = "2026-11",
                    limitPaise = 300_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            assertEquals(2, budgetDao.observeAll().first().size)

            budgetDao.updateDismissedAlertLevel(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                dismissedAlertLevel = "WARNING_80",
                updatedAtEpochMillis = 3_000L,
            )
            val overall =
                budgetDao
                    .getAllSnapshot()
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertEquals("WARNING_80", overall.dismissedAlertLevel)

            budgetDao.deleteBudget(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("DINING"),
                yearMonth = "2026-11",
            )
            assertEquals(1, budgetDao.getAllSnapshot().size)
        }

    @Test
    fun `PassbookCategoryOverrideDao and PassbookMonthlyBudgetDao support SQL WHERE bulk deletes`() =
        runBlocking {
            val overrideDao = db.passbookCategoryOverrideDao()
            val petsKey = "CUSTOM:pets_1"
            val fitnessKey = "CUSTOM:fitness_1"
            overrideDao.upsertAll(
                listOf(
                    PassbookCategoryOverrideEntity("txn-p1", petsKey, 1_000L),
                    PassbookCategoryOverrideEntity("txn-p2", petsKey, 2_000L),
                    PassbookCategoryOverrideEntity("txn-f1", fitnessKey, 3_000L),
                    PassbookCategoryOverrideEntity("txn-g1", "GROCERIES", 4_000L),
                ),
            )
            overrideDao.deleteByCategoryName(petsKey)
            assertEquals(
                setOf("txn-f1", "txn-g1"),
                overrideDao.getAllSnapshot().map { it.transactionId }.toSet(),
            )

            val budgetDao = db.passbookMonthlyBudgetDao()
            val petsScope = PassbookMonthlyBudgetEntity.categoryScopeKey(petsKey)
            val fitnessScope = PassbookMonthlyBudgetEntity.categoryScopeKey(fitnessKey)
            budgetDao.upsertAll(
                listOf(
                    PassbookMonthlyBudgetEntity(petsScope, "", 100_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(petsScope, "2026-11", 120_000L, null, 2_000L),
                    PassbookMonthlyBudgetEntity(petsScope, "2026-12", 150_000L, "WARNING_80", 3_000L),
                    PassbookMonthlyBudgetEntity(fitnessScope, "2026-11", 200_000L, null, 4_000L),
                    PassbookMonthlyBudgetEntity(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "", 500_000L, null, 5_000L),
                ),
            )
            budgetDao.deleteBudgetsForScope(petsScope)
            val remaining = budgetDao.getAllSnapshot()
            assertEquals(2, remaining.size)
            assertTrue(remaining.none { it.scopeKey == petsScope })
            assertEquals(
                setOf(fitnessScope, PassbookMonthlyBudgetEntity.SCOPE_OVERALL),
                remaining.map { it.scopeKey }.toSet(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `ScopedInboxRepository applies enabled keyword rules, updates revision token, and cascades custom folders`() =
        runBlocking {
            val repo = ScopedInboxRepository(database = db)
            val kwDao = db.keywordSortingRuleDao()
            val folderDao = db.customFolderDao()

            val initialToken = repo.getRulesRevisionToken()

            val folder =
                CustomFolderEntity(
                    folderId = "fld-receipts",
                    displayName = "Receipts",
                    normalizedName = "receipts",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                )
            folderDao.upsertFolder(folder)

            kwDao.upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-invoice",
                    keyword = "invoice",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = "Receipts",
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 5,
                    createdAtEpochMs = 1_000L,
                    updatedAtEpochMs = 1_000L,
                ),
            )
            val tokenAfterAdd = repo.getRulesRevisionToken()
            assertNotEquals(initialToken, tokenAfterAdd)

            val sms =
                IncomingSms(
                    messageId = "msg-kw-1",
                    sender = "VM-ACMECO-S",
                    body = "Your monthly invoice #8841 is ready to download.",
                    timestampEpochMs = 5_000L,
                )

            val evaluatedPersist = repo.evaluateAndPersistBatch(listOf(sms), nowEpochMs = 6_000L)
            assertEquals("Receipts", evaluatedPersist.single().decision.customFolderName)

            val evaluatedBatch = repo.evaluateBatchWithPersistedRules(listOf(sms))
            assertEquals("Receipts", evaluatedBatch.getValue("msg-kw-1").customFolderName)

            // Disabling the keyword rule stops it from matching and updates revision token
            kwDao.setEnabled("kw-invoice", isEnabled = false, updatedAtEpochMs = 7_000L)
            val tokenAfterDisable = repo.getRulesRevisionToken()
            assertNotEquals(tokenAfterAdd, tokenAfterDisable)

            val evaluatedDisabled = repo.evaluateBatchWithPersistedRules(listOf(sms))
            assertEquals(null, evaluatedDisabled.getValue("msg-kw-1").customFolderName)

            // Re-enable and rename custom folder -> keyword rule cascades
            kwDao.setEnabled("kw-invoice", isEnabled = true, updatedAtEpochMs = 8_000L)
            val renamedFolder =
                repo.renameCustomFolderAndRules(
                    folder = folder,
                    newDisplayName = "Tax Receipts",
                    nowEpochMs = 9_000L,
                )
            assertEquals("Tax Receipts", kwDao.getById("kw-invoice")?.customFolderName)

            // Delete custom folder -> keyword rule targeting that folder is deleted
            repo.deleteCustomFolderAndRules(
                folderId = renamedFolder.folderId,
                folderDisplayName = renamedFolder.displayName,
            )
            assertEquals(null, kwDao.getById("kw-invoice"))
        }

    @Test
    fun `DefaultDatabaseRecoveryController recordHealthyOpen clears ResetCompleted state cleanly and thread-safely`() =
        runBlocking {
            val dbFile = File(tempFolder.root, "privatesms_encrypted.db").apply { writeText("corrupt") }
            val controller =
                DefaultDatabaseRecoveryController(
                    databaseFileProvider = { dbFile },
                    keyProvider = FakeRecoveryKeyProvider(),
                    logger = PrivacySafeLogger(),
                    clockMillis = { 1_765_500_000_000L },
                )

            controller.recordKeyUnwrapFailure(
                reason = DatabaseKeyFailureReason.AEAD_TAG_MISMATCH,
                existingDatabasePreserved = true,
                preservedDatabasePath = dbFile.absolutePath,
                message = "AEAD tag mismatch",
            )
            assertTrue(controller.recoveryState.value is DatabaseKeyRecoveryState.KeyUnwrapFailed)
            assertFalse(controller.requiresAppRestart)

            val reset = controller.resetCorruptedAppDatabase()
            assertTrue(reset is DatabaseResetResult.Success)
            assertTrue(controller.recoveryState.value is DatabaseKeyRecoveryState.ResetCompleted)
            assertTrue(controller.requiresAppRestart)

            // Cleanly clear ResetCompleted / restart-required state on reinit
            controller.recordHealthyOpen()
            assertEquals(DatabaseKeyRecoveryState.Healthy, controller.recoveryState.value)
            assertFalse(controller.requiresAppRestart)
            assertFalse(controller.recoveryState.value is DatabaseKeyRecoveryState.KeyUnwrapFailed)
            assertFalse(controller.isResetInProgress.value)

            // Verify concurrent state transitions remain thread-safe
            val pool = Executors.newFixedThreadPool(4)
            val latch = CountDownLatch(4)
            try {
                repeat(4) { idx ->
                    pool.submit {
                        try {
                            if (idx % 2 == 0) {
                                controller.recordKeyUnwrapFailure(
                                    reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
                                    existingDatabasePreserved = true,
                                    preservedDatabasePath = null,
                                    message = "err-$idx",
                                )
                            } else {
                                controller.recordHealthyOpen()
                            }
                        } finally {
                            latch.countDown()
                        }
                    }
                }
                assertTrue(latch.await(5, TimeUnit.SECONDS))
                controller.recordHealthyOpen()
                assertEquals(DatabaseKeyRecoveryState.Healthy, controller.recoveryState.value)
            } finally {
                pool.shutdownNow()
            }
        }

    @Test
    fun `DatabaseDataErasureNotifier notifies registered listeners and respects unregister`() {
        val count = AtomicInteger(0)
        val listener = {
            count.incrementAndGet()
            Unit
        }
        DatabaseDataErasureNotifier.registerListener(listener)
        try {
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertEquals(1, count.get())
        } finally {
            DatabaseDataErasureNotifier.unregisterListener(listener)
        }
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        assertEquals(1, count.get())
    }

    private class FakeRecoveryKeyProvider : DatabaseKeyProvider {
        override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()
        private var version = 1
        private var key = ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { 0x33 }

        override fun getOrCreateDatabaseKey(): ByteArray = key.copyOf()

        override fun inspectKeyHealth(): DatabaseKeyHealth =
            DatabaseKeyHealth.Healthy(
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
                hasOrphanedStagingEnvelope = false,
            )

        override fun rotateWrappingKey(): WrappingKeyRotationResult {
            val prev = version
            version += 1
            return WrappingKeyRotationResult.Rotated(
                previousVersion = prev,
                newVersion = version,
                newAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
                previousAliasRetired = true,
            )
        }

        override fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult =
            DatabaseKeyResult.Success(
                keyBytes = newRawKey.copyOf(),
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            )

        override fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult =
            DatabaseKeyResult.Success(
                keyBytes = expectedRawKey.copyOf(),
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            )

        override fun resetCorruptedKeyEnvelope(): DatabaseKeyResult {
            version += 1
            key = ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { 0x44 }
            return DatabaseKeyResult.Success(
                keyBytes = key.copyOf(),
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            )
        }
    }

    @Test
    fun `PassbookMonthlyBudgetDao getForYearMonthAndRecurring scopes to active cycle and uses year_month index`() =
        runBlocking {
            val budgetDao = db.passbookMonthlyBudgetDao()
            val diningScope = PassbookMonthlyBudgetEntity.categoryScopeKey("DINING")
            budgetDao.upsertAll(
                listOf(
                    PassbookMonthlyBudgetEntity(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "", 1_000_000L, null, 1L),
                    PassbookMonthlyBudgetEntity(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "2025-10", 800_000L, null, 2L),
                    PassbookMonthlyBudgetEntity(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "2026-12", 900_000L, null, 3L),
                    PassbookMonthlyBudgetEntity(diningScope, "2026-11", 200_000L, null, 4L),
                    PassbookMonthlyBudgetEntity(diningScope, "2026-12", 250_000L, "WARNING_80", 5L),
                ),
            )

            val scoped = budgetDao.getForYearMonthAndRecurring("2026-12")
            assertEquals(3, scoped.size)
            assertTrue(scoped.all { it.yearMonth == "2026-12" || it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH })
            assertEquals(listOf("2026-12", "2026-12", ""), scoped.map { it.yearMonth })

            val plan =
                db.openHelper.readableDatabase
                    .query(
                        "EXPLAIN QUERY PLAN SELECT * FROM passbook_monthly_budgets " +
                            "WHERE year_month IN ('2026-12', '') ORDER BY year_month DESC, scope_key ASC",
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                add(cursor.getString(cursor.columnCount - 1))
                            }
                        }.joinToString(" | ")
                    }
            assertTrue("Expected year_month index usage, got: $plan", plan.contains("index_passbook_monthly_budgets_year_month"))
        }

    @Test
    fun `PassbookCategoryOverrideDao getByTransactionIds returns empty on empty input and chunks over 500 IDs`() =
        runBlocking {
            val overrideDao = db.passbookCategoryOverrideDao()
            assertTrue(overrideDao.getByTransactionIds(emptyList()).isEmpty())

            val seeded =
                (1..620).map { i ->
                    PassbookCategoryOverrideEntity(
                        transactionId = "txn_$i",
                        categoryName = if (i % 2 == 0) "DINING" else "GROCERIES",
                        updatedAtEpochMillis = i.toLong(),
                    )
                }
            overrideDao.upsertAll(seeded)

            val requestedIds = (1..520).map { "txn_$it" } + listOf("txn_1", "txn_2", "txn_missing")
            val result = overrideDao.getByTransactionIds(requestedIds)
            assertEquals(520, result.size)
            assertEquals((1..520).map { "txn_$it" }.toSet(), result.map { it.transactionId }.toSet())
        }
}
