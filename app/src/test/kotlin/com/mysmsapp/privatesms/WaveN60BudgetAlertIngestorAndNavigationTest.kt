package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionEntryPoint
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import com.mysmsapp.privatesms.feature.finance.BudgetAlertLevel
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertKeys
import com.mysmsapp.privatesms.feature.finance.PassbookExpenseCategory
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN60BudgetAlertIngestorAndNavigationTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager
    private lateinit var vaultAuthSessionManager: VaultAuthSessionManager
    private lateinit var previewStore: AppMetadataNotificationPreviewPreferencesStore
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
        previewStore = AppMetadataNotificationPreviewPreferencesStore(database.appMetadataDao())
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
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `bootstrap sync emits zero alerts then post-bootstrap debits notify once at 80 percent and escalate once at 100 percent`() =
        runTest {
            // Configure ₹10,000 overall monthly budget
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 1_000_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )

            // 1. Initial bootstrap sync with ₹5,000 debit -> 0 notifications
            ingestAndFinalize(
                smsId = "sms:1001",
                body = "Rs.5000.00 debited from A/c XX1234 via UPI to Swiggy. Avl Bal Rs.45000.00 Ref 611111111111",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // 2. Post-bootstrap debit of ₹3,500 -> ₹8,500 (85%) -> posts 1 WARNING_80 notification
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:1002",
                body = "Rs.3500.00 debited from A/c XX1234 via UPI to Zomato. Avl Bal Rs.41500.00 Ref 611111111112",
                timestampMs = currentTimeMillis,
            )
            val afterWarning = shadowOf(notificationManager).allNotifications
            assertEquals(1, afterWarning.size)
            assertEquals(NotificationChannelRouter.CHANNEL_BUDGET_ALERTS, afterWarning.single().channelId)
            val warningTitle =
                afterWarning
                    .single()
                    .extras
                    .getCharSequence(android.app.Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected 85% in warning title: $warningTitle", warningTitle.contains("85%"))

            // 3. Another debit of ₹500 -> ₹9,000 (90%, still WARNING_80) -> 0 duplicate notifications
            notificationManager.cancelAll()
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:1003",
                body = "Rs.500.00 debited from A/c XX1234 via UPI to Starbucks. Avl Bal Rs.41000.00 Ref 611111111113",
                timestampMs = currentTimeMillis,
            )
            assertTrue(
                "Duplicate 80% notification must not be posted",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )

            // 4. Debit of ₹1,500 -> ₹10,500 (105%) -> escalates cleanly to EXCEEDED_100
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:1004",
                body = "Rs.1500.00 debited from A/c XX1234 via UPI to Blinkit. Avl Bal Rs.39500.00 Ref 611111111114",
                timestampMs = currentTimeMillis,
            )
            val afterExceeded = shadowOf(notificationManager).allNotifications
            assertEquals(1, afterExceeded.size)
            val exceededTitle =
                afterExceeded
                    .single()
                    .extras
                    .getCharSequence(android.app.Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected 105% in exceeded title: $exceededTitle", exceededTitle.contains("105%"))

            // 5. Further debit at 110% -> 0 duplicate EXCEEDED_100 notifications
            notificationManager.cancelAll()
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:1005",
                body = "Rs.500.00 debited from A/c XX1234 via UPI to Zepto. Avl Bal Rs.39000.00 Ref 611111111115",
                timestampMs = currentTimeMillis,
            )
            assertTrue(
                "Duplicate 100% notification must not be posted",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
        }

    @Test
    fun `initial bootstrap sync with spend already over 100 percent produces zero notifications`() =
        runTest {
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )
            ingestAndFinalize(
                smsId = "sms:2001",
                body = "Rs.2500.00 debited from A/c XX1234 via UPI to Amazon. Avl Bal Rs.20000.00 Ref 622222222221",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `disabled opt-out toggle, dismissed alert, non-debit SMS, and suppressed VAULT_OWNED messages suppress notifications`() =
        runTest {
            // Complete bootstrap with small debit
            ingestAndFinalize(
                smsId = "sms:3001",
                body = "Rs.1000.00 debited from A/c XX1234 via UPI to Swiggy. Avl Bal Rs.49000.00 Ref 633333333331",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // Set FOOD_AND_DINING budget to ₹1,200 (current ₹1,000 is already 83%, no new debit yet)
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 120_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )

            // Non-debit credit SMS should NOT trigger alert even though budget was lowered below current spend
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:3002",
                body = "Rs.5000.00 credited to A/c XX1234 via IMPS. Avl Bal Rs.54000.00 Ref 633333333332",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // Disable budget alerts opt-out toggle -> incoming debit crossing 100% is suppressed
            database.appMetadataDao().upsertValue(
                key = PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                value = "false",
                nowMillis = currentTimeMillis,
            )
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:3003",
                body = "Rs.500.00 debited from A/c XX1234 via UPI to Swiggy. Avl Bal Rs.53500.00 Ref 633333333333",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // Re-enable toggle, mark alert dismissed -> still suppressed
            database.appMetadataDao().upsertValue(
                key = PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                value = "true",
                nowMillis = currentTimeMillis,
            )
            val activeMonth = PassbookBudgetAlertEvaluationSupport.yearMonthOf(currentTimeMillis)
            database.passbookMonthlyBudgetDao().updateDismissedAlertLevel(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                dismissedAlertLevel = BudgetAlertLevel.EXCEEDED_100.name,
                updatedAtEpochMillis = currentTimeMillis,
                dismissedYearMonth = activeMonth.toString(),
            )
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:3004",
                body = "Rs.200.00 debited from A/c XX1234 via UPI to Zomato. Avl Bal Rs.53300.00 Ref 633333333334",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // Advancing into next month reactivates the recurring FOOD_AND_DINING alert notification
            val nextMonthBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(activeMonth.plusMonths(1))
            val nextMonthTs = nextMonthBounds.first + 3_600_000L
            currentTimeMillis = nextMonthTs
            ingestAndFinalize(
                smsId = "sms:3006",
                body = "Rs.1300.00 debited from A/c XX1234 via UPI to Zomato. Avl Bal Rs.52000.00 Ref 633333333336",
                timestampMs = nextMonthTs,
            )
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
            notificationManager.cancelAll()

            // VAULT_OWNED suppressed SMS is excluded from Passbook spend and triggers 0 notifications
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.SHOPPING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )
            val vaultedMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 42L,
                        address = "VM-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = currentTimeMillis,
                        isRead = true,
                        displayTitle = "VM-HDFCBK-T",
                        previewSummary = "Private message",
                        createdAtMillis = currentTimeMillis,
                        updatedAtMillis = currentTimeMillis,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultedMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 3005L,
                    suppressedProviderUri = "content://sms/3005",
                    envelopeFingerprint = "fp_3005",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = currentTimeMillis,
                ),
            )
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:3005",
                body = "Rs.2000.00 debited from A/c XX1234 via UPI to Amazon. Avl Bal Rs.51300.00 Ref 633333333335",
                timestampMs = currentTimeMillis,
            )
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun `HIDE_SENDER_AND_CONTENT redacts post-sync budget alert notification`() =
        runTest {
            database.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                nowMillis = currentTimeMillis,
            )
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )
            ingestAndFinalize(
                smsId = "sms:4001",
                body = "Rs.500.00 debited from A/c XX1234 via UPI to Swiggy. Avl Bal Rs.45000.00 Ref 644444444441",
                timestampMs = currentTimeMillis,
            )
            currentTimeMillis += 60_000L
            ingestAndFinalize(
                smsId = "sms:4002",
                body = "Rs.1500.00 debited from A/c XX1234 via UPI to Swiggy. Avl Bal Rs.43500.00 Ref 644444444442",
                timestampMs = currentTimeMillis,
            )
            val notification = shadowOf(notificationManager).allNotifications.single()
            val title =
                notification.extras
                    .getCharSequence(android.app.Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(android.app.Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Budget alert", title)
            assertFalse(title.contains("Food"))
            assertFalse(body.contains("2,000"))
            assertFalse(body.contains("₹"))
        }

    @Test
    fun `DESTINATION_PASSBOOK cold-start intent opens Passbook tab and clears intent extra cleanly`() {
        prepareActivityTestState()
        val intent =
            Intent(app, MainActivity::class.java).apply {
                putExtra(
                    NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                    NotificationActionContract.DESTINATION_PASSBOOK,
                )
            }
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitForText("Passbook")
            scenario.onActivity { activity ->
                assertFalse(
                    "DESTINATION_PASSBOOK extra must be cleared once consumed",
                    activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                )
            }
        }
    }

    @Test
    fun `DESTINATION_PASSBOOK warm-start intent waits behind AppLockGateOverlay then opens Passbook on unlock`() {
        val auth = prepareActivityTestState()
        auth.setAppLockEnabled(true)
        auth.lockSession()
        runBlocking { auth.flushPendingPersistence() }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            waitForTag(AppLockTestTags.GATE_OVERLAY)
            val warmIntent =
                Intent(app, MainActivity::class.java).apply {
                    putExtra(
                        NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                        NotificationActionContract.DESTINATION_PASSBOOK,
                    )
                }
            controller.newIntent(warmIntent)
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
            assertTrue(
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )

            auth.unlockAppWithBiometricSuccess()
            waitForText("Passbook")
            assertFalse(
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        } finally {
            controller.pause().stop().destroy()
            auth.unlockAppWithBiometricSuccess()
            auth.setAppLockEnabled(false)
            runBlocking { auth.flushPendingPersistence() }
        }
    }

    private fun prepareActivityTestState(): VaultAuthSessionManager {
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        val roleManager = app.getSystemService(RoleManager::class.java)!!
        shadowOf(roleManager).addAvailableRole(RoleManager.ROLE_SMS)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        val onboardingStore = (app as PrivateSmsApplication).onboardingStateStoreProvider.get()
        val auth =
            EntryPointAccessors
                .fromApplication(app, NotificationActionEntryPoint::class.java)
                .vaultAuthSessionManager()
        runBlocking {
            onboardingStore.markOnboardingCompleted()
            auth.awaitHydration()
        }
        return auth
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

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }
}
