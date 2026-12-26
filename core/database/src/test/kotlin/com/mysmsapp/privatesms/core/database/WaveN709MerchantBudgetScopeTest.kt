package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN709MerchantBudgetScopeTest {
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
    fun `normalizeMerchantKey trims collapses whitespace and folds case`() {
        assertEquals("swiggy", PassbookMonthlyBudgetEntity.normalizeMerchantKey("  Swiggy  "))
        assertEquals("uber eats", PassbookMonthlyBudgetEntity.normalizeMerchantKey("Uber   \t  Eats"))
        assertEquals("", PassbookMonthlyBudgetEntity.normalizeMerchantKey("   \n\t  "))
    }

    @Test
    fun `merchantScopeKey and merchantKeyFromScopeOrNull round-trip and reject invalid scopes`() {
        val scope = PassbookMonthlyBudgetEntity.merchantScopeKey("  Swiggy   Instamart ")
        assertEquals("MERCHANT:swiggy instamart", scope)
        assertEquals("swiggy instamart", PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scope))
        assertNull(PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull("MERCHANT:"))
        assertNull(PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull("MERCHANT:   "))
        assertNull(PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull("OVERALL"))
        assertNull(PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull("CATEGORY:FOOD_AND_DINING"))
    }

    @Test
    fun `PassbookMonthlyBudgetDao persists recurring and month-only MERCHANT scopes without schema bump`() =
        runBlocking {
            val readableDb = db.openHelper.readableDatabase
            assertTrue(readableDb.version >= 55)

            val columns =
                readableDb.query("PRAGMA table_info(passbook_monthly_budgets)").use { cursor ->
                    buildSet {
                        val nameIndex = cursor.getColumnIndexOrThrow("name")
                        while (cursor.moveToNext()) {
                            add(cursor.getString(nameIndex))
                        }
                    }
                }
            assertTrue("scope_key" in columns)
            assertTrue("year_month" in columns)
            assertTrue(columns.none { it.contains("merchant", ignoreCase = true) })

            val dao = db.passbookMonthlyBudgetDao()
            val scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
            dao.upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = scopeKey,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 500_000L,
                    rolloverPolicy = "SURPLUS_ONLY",
                    rolloverStartYearMonth = "2026-01",
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
            )
            dao.upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = scopeKey,
                    yearMonth = "2026-04",
                    limitPaise = 650_000L,
                    rolloverPolicy = "NONE",
                    rolloverStartYearMonth = "",
                    updatedAtEpochMillis = 1_765_000_010_000L,
                ),
            )

            val all = dao.observeAll().first()
            assertEquals(2, all.size)
            assertTrue(all.any { it.scopeKey == "MERCHANT:swiggy" && it.yearMonth == "" && it.limitPaise == 500_000L })
            assertTrue(all.any { it.scopeKey == "MERCHANT:swiggy" && it.yearMonth == "2026-04" && it.limitPaise == 650_000L })

            dao.deleteBudget(scopeKey, "2026-04")
            val remaining = dao.observeAll().first()
            assertEquals(1, remaining.size)
            assertEquals(PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH, remaining.first().yearMonth)
        }
}
