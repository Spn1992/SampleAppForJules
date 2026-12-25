package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN648BudgetRolloverBackupTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var store: PersistentSmsRestoreStore

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val roleController =
            object : SmsRoleController {
                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = false

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()

                override val packageName: String = context.packageName

                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            }
        store =
            PersistentSmsRestoreStore(
                context = context,
                databaseProvider = Provider { db },
                smsRoleController = roleController,
                logger = PrivacySafeLogger(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun budgetRolloverPolicies_roundTripThroughJsonAndRestoreStore() =
        runTest {
            val records =
                listOf(
                    PassbookMonthlyBudgetBackupRecord(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 250_000L,
                        updatedAtEpochMillis = 1_700_000_000_000L,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                        rolloverStartYearMonth = "2026-01",
                    ),
                    PassbookMonthlyBudgetBackupRecord(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("DINING"),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 50_000L,
                        updatedAtEpochMillis = 1_700_000_000_001L,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT,
                        rolloverStartYearMonth = "2026-02",
                    ),
                    PassbookMonthlyBudgetBackupRecord(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("GROCERIES"),
                        yearMonth = "2026-03",
                        limitPaise = 80_000L,
                        updatedAtEpochMillis = 1_700_000_000_002L,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE,
                        rolloverStartYearMonth = null,
                    ),
                )

            val serialized = records.map { json.encodeToString(PassbookMonthlyBudgetBackupRecord.serializer(), it) }
            val deserialized =
                serialized.map { json.decodeFromString(PassbookMonthlyBudgetBackupRecord.serializer(), it) }

            store.restorePassbookMonthlyBudgetsBatch(deserialized)

            val restored = db.passbookMonthlyBudgetDao().getAllSnapshot()
            assertEquals(3, restored.size)

            val overall = restored.firstOrNull { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertNotNull(overall)
            assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY, overall!!.rolloverPolicy)
            assertEquals("2026-01", overall.rolloverStartYearMonth)

            val dining = restored.firstOrNull { it.scopeKey == PassbookMonthlyBudgetEntity.categoryScopeKey("DINING") }
            assertNotNull(dining)
            assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT, dining!!.rolloverPolicy)
            assertEquals("2026-02", dining.rolloverStartYearMonth)

            val groceries =
                restored.firstOrNull { it.scopeKey == PassbookMonthlyBudgetEntity.categoryScopeKey("GROCERIES") }
            assertNotNull(groceries)
            assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE, groceries!!.rolloverPolicy)
            assertNull(groceries.rolloverStartYearMonth)
        }

    @Test
    fun legacyArchiveWithoutRolloverFields_deserializesAndRestoresWithNoneDefault() =
        runTest {
            val legacyJson =
                """{"scopeKey":"OVERALL","yearMonth":"*","limitPaise":180000,"updatedAtEpochMillis":1700000000100}"""
            val decoded = json.decodeFromString(PassbookMonthlyBudgetBackupRecord.serializer(), legacyJson)

            assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE, decoded.rolloverPolicy)
            assertNull(decoded.rolloverStartYearMonth)

            store.restorePassbookMonthlyBudgetsBatch(listOf(decoded))

            val restored = db.passbookMonthlyBudgetDao().getAllSnapshot().single()
            assertEquals(180_000L, restored.limitPaise)
            assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE, restored.rolloverPolicy)
            assertNull(restored.rolloverStartYearMonth)
        }

    @Test
    fun unknownRolloverPolicyInArchive_normalizesSafelyToNoneOnRestore() =
        runTest {
            val corruptRecord =
                PassbookMonthlyBudgetBackupRecord(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 120_000L,
                    updatedAtEpochMillis = 1_700_000_000_200L,
                    rolloverPolicy = "UNKNOWN_FUTURE_POLICY",
                    rolloverStartYearMonth = "2026-01",
                )

            store.restorePassbookMonthlyBudgetsBatch(listOf(corruptRecord))

            val restored = db.passbookMonthlyBudgetDao().getAllSnapshot().single()
            assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE, restored.rolloverPolicy)
            assertNull(restored.rolloverStartYearMonth)
        }
}
