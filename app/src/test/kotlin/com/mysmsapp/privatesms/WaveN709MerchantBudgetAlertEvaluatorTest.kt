package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN709MerchantBudgetAlertEvaluatorTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager
    private lateinit var vaultAuthSessionManager: VaultAuthSessionManager
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private var currentTimeMillis: Long = 0L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        vaultAuthSessionManager =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(false)
            }
        val previewStore = AppMetadataNotificationPreviewPreferencesStore(database.appMetadataDao())
        val passbookRepo = OfflinePassbookRepository(database.passbookDao())
        val ledgerEngine = PassbookLedgerEngine()
        val scopedInboxRepo =
            ScopedInboxRepository(
                database = database,
                passbookLedgerEngine = ledgerEngine,
                passbookRepository = passbookRepo,
            )
        val helper =
            BudgetAlertNotificationHelper(
                context = app,
                vaultAuthSessionManager = vaultAuthSessionManager,
                previewPreferencesStore = previewStore,
            )
        val evaluator =
            PassbookBudgetAlertEvaluator(
                offlinePassbookRepository = passbookRepo,
                passbookMonthlyBudgetDao = database.passbookMonthlyBudgetDao(),
                passbookCategoryOverrideDao = database.passbookCategoryOverrideDao(),
                appMetadataDao = database.appMetadataDao(),
                budgetAlertNotificationHelper = helper,
                zoneId = zone,
            )
        val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 12), zone)
        currentTimeMillis = decBounds.first + 24L * 60L * 60L * 1000L
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepo,
                offlinePassbookRepository = passbookRepo,
                ledgerEngine = ledgerEngine,
                clockMillis = { currentTimeMillis },
                budgetAlertEvaluator = evaluator,
            )
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        database.close()
    }

    @Test
    fun `merchant budget posts 80 percent warning with merchant label deduplicates and escalates at 100 percent`() =
        runTest {
            val scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = scopeKey,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )

            // 1. Bootstrap debit of ₹500 -> 0 alerts
            ingestSwiggyDebit("sms:m1", "500.00", "Swiggy", "711111111111")
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // 2. Post-bootstrap debit of ₹350 -> ₹850 (85%) -> posts WARNING_80 with "Swiggy"
            currentTimeMillis += 60_000L
            ingestSwiggyDebit("sms:m2", "350.00", "Swiggy", "711111111112")
            val warningNotifs = shadowOf(notificationManager).allNotifications
            assertEquals(1, warningNotifs.size)
            assertEquals(NotificationChannelRouter.CHANNEL_BUDGET_ALERTS, warningNotifs.single().channelId)
            val extras = warningNotifs.single().extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            assertTrue("Expected Swiggy in warning notification: $title | $text", "$title $text".contains("Swiggy"))

            // 3. Another debit of ₹50 -> ₹900 (90%, still WARNING_80) -> deduplicated
            notificationManager.cancelAll()
            currentTimeMillis += 60_000L
            ingestSwiggyDebit("sms:m3", "50.00", "SWIGGY", "711111111113")
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // 4. Crossing 100% (₹200 -> ₹1,100) -> escalates to EXCEEDED_100
            currentTimeMillis += 60_000L
            ingestSwiggyDebit("sms:m4", "200.00", "Swiggy", "711111111114")
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `legacy spaced multi-word merchant budget matches extracted spend and posts warning alert`() =
        runTest {
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = "MERCHANT:swiggy instamart",
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )

            ingestSwiggyDebit("sms:im1", "500.00", "Swiggy Instamart", "722222222201")
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            currentTimeMillis += 60_000L
            ingestSwiggyDebit("sms:im2", "350.00", "Swiggy Instamart", "722222222202")
            val warningNotifs = shadowOf(notificationManager).allNotifications
            assertEquals(1, warningNotifs.size)
            assertEquals(NotificationChannelRouter.CHANNEL_BUDGET_ALERTS, warningNotifs.single().channelId)
        }

    private suspend fun ingestSwiggyDebit(
        smsId: String,
        amountRupees: String,
        merchant: String,
        ref: String,
    ) {
        ingestAndFinalize(
            smsId = smsId,
            body = "Rs.$amountRupees debited from A/c XX1234 via UPI to $merchant. Avl Bal Rs.44000.00 Ref $ref",
            timestampMs = currentTimeMillis,
        )
    }

    private suspend fun ingestAndFinalize(
        smsId: String,
        body: String,
        timestampMs: Long,
    ) {
        ingestor.ingestBatch(
            listOf(
                IngestedTelephonyMessage(
                    smsId = smsId,
                    threadId = 42L,
                    senderAddress = "VM-HDFCBK-T",
                    body = body,
                    timestampEpochMs = timestampMs,
                    formattedTime = "10:00 AM",
                    simSlot = 0,
                    isMms = false,
                ),
            ),
        )
        ingestor.finalizePassbookSnapshot()
    }
}
