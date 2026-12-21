package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.BudgetAlertLevel
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertKeys
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN131BudgetAlertFinancialCycleTest {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var ledgerEngine: PassbookLedgerEngine
    private lateinit var evaluator: PassbookBudgetAlertEvaluator
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        passbookRepository = OfflinePassbookRepository(database.passbookDao())
        ledgerEngine = PassbookLedgerEngine()
        val vaultAuth = VaultAuthSessionManager().apply { setAppLockEnabled(false) }
        val previewStore = AppMetadataNotificationPreviewPreferencesStore(database.appMetadataDao())
        val helper =
            BudgetAlertNotificationHelper(
                context = app,
                vaultAuthSessionManager = vaultAuth,
                previewPreferencesStore = previewStore,
            )
        evaluator =
            PassbookBudgetAlertEvaluator(
                offlinePassbookRepository = passbookRepository,
                passbookMonthlyBudgetDao = database.passbookMonthlyBudgetDao(),
                passbookCategoryOverrideDao = database.passbookCategoryOverrideDao(),
                appMetadataDao = database.appMetadataDao(),
                budgetAlertNotificationHelper = helper,
                zoneId = zone,
            )
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        database.close()
    }

    private fun istNoon(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun debitSms(
        id: String,
        amountRupees: String,
        merchant: String,
        occurredAtMillis: Long,
        rrn: String,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "VM-HDFCBK",
            body = "Rs.$amountRupees debited from A/c XX4321 to $merchant via UPI. Ref $rrn. Avl Bal Rs.50,000.00.",
            timestampEpochMillis = occurredAtMillis,
        )

    @Suppress("LongMethod")
    @Test
    fun evaluator_usesCustomFinancialCycleWindowAndCycleScopedDedupKeysWithoutPriorCycleCarryover() =
        runBlocking {
            // Configure financial month start day = 25 and overall recurring budget = ₹2,500
            database.appMetadataDao().upsertValue(
                key = PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                value = "25",
                nowMillis = istNoon(2026, 11, 1),
            )
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 250_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = istNoon(2026, 11, 1),
                ),
            )

            // Persist a ₹1,800 debit on Nov 20 (previous cycle: 25 Oct – 24 Nov) and ₹500 on Dec 5 (active cycle: 25 Nov – 24 Dec)
            val step1Messages =
                listOf(
                    debitSms("sms_nov20", "1,800.00", "SWIGGY", istNoon(2026, 11, 20), "911122223331"),
                    debitSms("sms_dec05", "500.00", "ZOMATO", istNoon(2026, 12, 5), "911122223332"),
                )
            val step1Summary = ledgerEngine.processCorpus(step1Messages, referenceTimeEpochMillis = istNoon(2026, 12, 5))
            passbookRepository.persistComputedLedger(
                messages = step1Messages,
                summary = step1Summary,
                nowMillis = istNoon(2026, 12, 5),
                clearExistingDerived = true,
            )

            // Active cycle spend is only ₹500 (20% of ₹2,500) — Nov 20 ₹1,800 MUST NOT carry over!
            val postedStep1 =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = istNoon(2026, 12, 5),
                    updatedTransactions = step1Summary.allTransactions,
                    dirtySmsIds = listOf("sms_dec05"),
                )
            assertEquals(0, postedStep1)
            val cycleDedupKey =
                PassbookBudgetAlertKeys.notifiedLevelKey("2026-11", PassbookMonthlyBudgetEntity.SCOPE_OVERALL, 25)
            assertNull(database.appMetadataDao().getByKey(cycleDedupKey))

            // Add ₹1,600 on Nov 25 -> active cycle spend = ₹2,100 (84% of ₹2,500) -> triggers WARNING_80
            val step2Messages =
                step1Messages + debitSms("sms_nov25", "1,600.00", "BIGBASKET", istNoon(2026, 11, 25), "911122223333")
            val step2Summary = ledgerEngine.processCorpus(step2Messages, referenceTimeEpochMillis = istNoon(2026, 12, 6))
            passbookRepository.persistComputedLedger(
                messages = step2Messages,
                summary = step2Summary,
                nowMillis = istNoon(2026, 12, 6),
                clearExistingDerived = true,
            )

            val postedStep2 =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = istNoon(2026, 12, 6),
                    updatedTransactions = step2Summary.allTransactions,
                    dirtySmsIds = listOf("sms_nov25"),
                )
            assertEquals(1, postedStep2)
            assertEquals(
                BudgetAlertLevel.WARNING_80.name,
                database.appMetadataDao().getByKey(cycleDedupKey)?.metadataValue,
            )

            // Re-evaluating at WARNING_80 is deduplicated (0 notifications)
            val postedDup =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = istNoon(2026, 12, 7),
                    updatedTransactions = step2Summary.allTransactions,
                    dirtySmsIds = listOf("sms_dec05"),
                )
            assertEquals(0, postedDup)

            // Add ₹600 on Dec 10 -> active cycle spend = ₹2,700 (108% of ₹2,500) -> escalates to EXCEEDED_100
            val step3Messages =
                step2Messages + debitSms("sms_dec10", "600.00", "UBER", istNoon(2026, 12, 10), "911122223334")
            val step3Summary = ledgerEngine.processCorpus(step3Messages, referenceTimeEpochMillis = istNoon(2026, 12, 10))
            passbookRepository.persistComputedLedger(
                messages = step3Messages,
                summary = step3Summary,
                nowMillis = istNoon(2026, 12, 10),
                clearExistingDerived = true,
            )

            val postedStep3 =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = istNoon(2026, 12, 10),
                    updatedTransactions = step3Summary.allTransactions,
                    dirtySmsIds = listOf("sms_dec10"),
                )
            assertEquals(1, postedStep3)
            assertEquals(
                BudgetAlertLevel.EXCEEDED_100.name,
                database.appMetadataDao().getByKey(cycleDedupKey)?.metadataValue,
            )
        }
}
