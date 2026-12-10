package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.PassbookTagRule
import com.mysmsapp.privatesms.core.model.PassbookTagRuleAction
import com.mysmsapp.privatesms.intelligence.extractors.SettledRrnBenchmarkCorpus
import com.mysmsapp.privatesms.intelligence.extractors.SettledRrnLedgerEngine
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettledPassbookRepositoryMigrationTest {

    private lateinit var context: Context
    private lateinit var dbFile: File
    private var database: PrivateSmsDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = File(context.cacheDir, "migration_test_${System.nanoTime()}.db")
        if (dbFile.exists()) {
            dbFile.delete()
        }
    }

    @After
    fun tearDown() {
        database?.close()
        if (dbFile.exists()) {
            dbFile.delete()
        }
    }

    @Test
    fun `migrates v1 database to v3 cleanly while preserving app_metadata and persisting VPA and last4 rules`(): Unit = runBlocking {
        // 1. Seed a genuine Room v1 SQLite database file matching schemas/.../1.json
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { rawV1 ->
            rawV1.execSQL(
                "CREATE TABLE IF NOT EXISTS `app_metadata` (" +
                    "`metadata_key` TEXT NOT NULL, " +
                    "`metadata_value` TEXT NOT NULL, " +
                    "`created_at_epoch_millis` INTEGER NOT NULL, " +
                    "`updated_at_epoch_millis` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`metadata_key`))"
            )
            rawV1.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                    "ON `app_metadata` (`updated_at_epoch_millis`)"
            )
            rawV1.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            rawV1.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                    "VALUES(42, '3fab0d6bf1afad28469d04cc8596228a')"
            )
            rawV1.execSQL(
                "INSERT INTO `app_metadata` VALUES('schema_seed', 'v1_preserved', 1763000000000, 1763000000000)"
            )
            rawV1.version = 1
        }

        // 2. Open with Room v2 + explicit MIGRATION_1_2 (Room validates full v2 schema automatically)
        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .build()
        database = migratedDb

        val preservedMeta = migratedDb.appMetadataDao().observeByKey("schema_seed").first()
        assertNotNull(preservedMeta)
        assertEquals("v1_preserved", preservedMeta?.metadataValue)

        // 3. Persist reusable VPA & last4 rules and settled RRN summary
        val repository = SettledPassbookRepository(migratedDb.settledPassbookDao())
        val sbiTransferRule = PassbookTagRule.createVpaRule(
            vpaHandle = "sbicard.9012@sbi",
            action = PassbookTagRuleAction.MARK_AS_TRANSFER,
            nowEpochMillis = 1_764_100_000_000L,
        )
        val paytmTransferRule = PassbookTagRule.createVpaRule(
            vpaHandle = "paytmaddmoney@paytm",
            action = PassbookTagRuleAction.MARK_AS_TRANSFER,
            nowEpochMillis = 1_764_200_000_000L,
        )
        val rupayCardRule = PassbookTagRule.createCardLast4Rule(
            last4 = "9012",
            action = PassbookTagRuleAction.LINK_RUPAY_CARD,
            targetInstitutionLabel = "SBI RuPay Card",
            nowEpochMillis = 1_763_900_000_000L,
        )

        repository.saveRule(sbiTransferRule)
        repository.saveRule(paytmTransferRule)
        repository.saveRule(rupayCardRule)

        val loadedRules = repository.loadSavedRules()
        assertEquals(3, loadedRules.size)
        assertEquals(PassbookTagRuleAction.MARK_AS_TRANSFER, loadedRules["vpa:sbicard.9012@sbi"]?.action)
        assertEquals(PassbookTagRuleAction.MARK_AS_TRANSFER, loadedRules["vpa:paytmaddmoney@paytm"]?.action)
        assertEquals(PassbookTagRuleAction.LINK_RUPAY_CARD, loadedRules["last4:9012"]?.action)

        val engine = SettledRrnLedgerEngine()
        val summary = engine.summarize(
            messages = SettledRrnBenchmarkCorpus.fifteenSmsNovember2026(),
            savedRules = loadedRules,
            monthLabelOverride = "Nov 2026",
        )
        assertEquals(1_249_900L, summary.netSpendPaise)
        assertEquals(0, summary.needsReviewItems.size)

        repository.persistSummary(summary, nowEpochMillis = 1_764_500_000_000L)
        val persistedAccounts = migratedDb.settledPassbookDao().getAccountsSnapshot()
        val persistedTransactions = migratedDb.settledPassbookDao().getTransactionsSnapshot()
        assertEquals(summary.accounts.size, persistedAccounts.size)
        assertEquals(summary.allLedgerRows.size, persistedTransactions.size)

        // 4. Reject any unmasked PAN or un-scrubbed VPA at entity boundary
        assertThrows(IllegalArgumentException::class.java) {
            PassbookTagRuleEntity(
                ruleKey = "CARD_LAST4:4321876509879012",
                matchType = "CARD_LAST4",
                normalizedPattern = "4321876509879012",
                action = "LINK_RUPAY_CARD",
                targetInstitutionLabel = "SBI",
                createdAtEpochMillis = 0L,
                updatedAtEpochMillis = 0L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PassbookTagRuleEntity(
                ruleKey = "VPA:sbicard.4321876509879012@sbi",
                matchType = "VPA",
                normalizedPattern = "sbicard.4321876509879012@sbi",
                action = "MARK_AS_TRANSFER",
                targetInstitutionLabel = null,
                createdAtEpochMillis = 0L,
                updatedAtEpochMillis = 0L,
            )
        }
    }
}
