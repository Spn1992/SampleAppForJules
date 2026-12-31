@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BudgetAlertNotificationHelperTest {
    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
    }

    private fun fakePreviewStore(mode: NotificationPreviewPrivacyMode): NotificationPreviewPreferencesStore =
        object : NotificationPreviewPreferencesStore {
            private val flow = MutableStateFlow(mode)

            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flow

            override suspend fun getMode(): NotificationPreviewPrivacyMode = flow.value
        }

    private fun unlockedVaultManager(): VaultAuthSessionManager =
        VaultAuthSessionManager().apply {
            setAppLockEnabled(false)
        }

    private fun lockedVaultManager(): VaultAuthSessionManager =
        VaultAuthSessionManager().apply {
            setAppLockEnabled(true)
            lockSession()
        }

    @Test
    @Suppress("LongMethod")
    fun `unlocked 80 percent warning posts formatted copy on budget_alerts with VISIBILITY_PRIVATE and redacted publicVersion`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_OTP_CODES),
                )
            val payload =
                BudgetAlertNotificationPayload(
                    scopeKey = "CATEGORY:FOOD_AND_DINING",
                    yearMonth = "2026-12",
                    scopeLabel = "Food & Dining",
                    isExceeded = false,
                    utilizationPercent = 85,
                    spentPaise = 425_000L,
                    limitPaise = 500_000L,
                    overspentPaise = 0L,
                )

            val posted = helper.postBudgetAlertNotification(payload)
            assertTrue(posted)

            val channel = notificationManager.getNotificationChannel(NotificationChannelRouter.CHANNEL_BUDGET_ALERTS)
            assertNotNull(channel)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
            assertEquals(Notification.VISIBILITY_PRIVATE, channel.lockscreenVisibility)

            val active = shadowOf(notificationManager).allNotifications
            assertEquals(1, active.size)
            val notification = active.single()
            assertEquals(NotificationChannelRouter.CHANNEL_BUDGET_ALERTS, notification.channelId)
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)

            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected category label in unlocked title: $title", title.contains("Food & Dining"))
            assertTrue("Expected 85% in unlocked title: $title", title.contains("85%"))
            assertTrue("Expected spent rupee amount in unlocked body: $body", body.contains("4,250"))
            assertTrue("Expected limit rupee amount in unlocked body: $body", body.contains("5,000"))

            val publicVersion = notification.publicVersion
            assertNotNull("Public lock-screen fallback must be set", publicVersion)
            val publicTitle =
                publicVersion.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val publicBody =
                publicVersion.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Budget alert", publicTitle)
            assertFalse("Lock-screen fallback must omit category", publicTitle.contains("Food"))
            assertFalse("Lock-screen fallback must omit rupee amounts", publicBody.contains("4,250"))
            assertFalse("Lock-screen fallback must omit rupee symbol", publicBody.contains("₹"))
        }

    @Test
    fun `unlocked 100 percent exceeded notification formats overspent copy and replaces prior 80 percent notification`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                )
            helper.postBudgetAlertNotification(
                BudgetAlertNotificationPayload(
                    scopeKey = "OVERALL",
                    yearMonth = "2026-12",
                    scopeLabel = null,
                    isExceeded = false,
                    utilizationPercent = 82,
                    spentPaise = 820_000L,
                    limitPaise = 1_000_000L,
                    overspentPaise = 0L,
                ),
            )
            helper.postBudgetAlertNotification(
                BudgetAlertNotificationPayload(
                    scopeKey = "OVERALL",
                    yearMonth = "2026-12",
                    scopeLabel = null,
                    isExceeded = true,
                    utilizationPercent = 112,
                    spentPaise = 1_120_000L,
                    limitPaise = 1_000_000L,
                    overspentPaise = 120_000L,
                ),
            )

            val active = shadowOf(notificationManager).allNotifications
            assertEquals(1, active.size)
            val notification = active.single()
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected Monthly budget in title: $title", title.contains("Monthly budget"))
            assertTrue("Expected 112% in title: $title", title.contains("112%"))
            assertTrue("Expected overspent amount in body: $body", body.contains("1,200"))
            assertTrue("Expected spent amount in body: $body", body.contains("11,200"))
            assertTrue("Expected limit amount in body: $body", body.contains("10,000"))
        }

    @Test
    fun `whole app lock redacts rupee amounts and category labels`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = lockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:SHOPPING",
                        yearMonth = "2026-12",
                        scopeLabel = "Shopping",
                        isExceeded = true,
                        utilizationPercent = 105,
                        spentPaise = 525_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 25_000L,
                    ),
                )
            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Budget alert", title)
            assertFalse(title.contains("Shopping"))
            assertFalse(body.contains("5,250"))
            assertFalse(body.contains("₹"))
        }

    @Test
    fun `HIDE_SENDER_AND_CONTENT preview privacy mode redacts rupee amounts and category labels`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT),
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:TRAVEL",
                        yearMonth = "2026-12",
                        scopeLabel = "Travel",
                        isExceeded = false,
                        utilizationPercent = 90,
                        spentPaise = 450_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 0L,
                    ),
                )
            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Budget alert", title)
            assertFalse(title.contains("Travel"))
            assertFalse(body.contains("4,500"))
            assertFalse(body.contains("₹"))
        }

    @Test
    fun `SHOW_SENDER_ONLY preview privacy mode redacts rupee amounts and category labels`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY),
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:DINING",
                        yearMonth = "2026-12",
                        scopeLabel = "Food & Dining",
                        isExceeded = true,
                        utilizationPercent = 115,
                        spentPaise = 575_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 75_000L,
                    ),
                )
            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals(app.getString(R.string.notification_budget_alert_redacted_title), title)
            assertEquals(app.getString(R.string.notification_budget_alert_redacted_body), body)
            assertFalse("Expected category omitted in SHOW_SENDER_ONLY title: $title", title.contains("Food"))
            assertFalse("Expected spent amount omitted in SHOW_SENDER_ONLY body: $body", body.contains("5,750"))
            assertFalse("Expected limit amount omitted in SHOW_SENDER_ONLY body: $body", body.contains("5,000"))
            assertFalse("Expected rupee symbol omitted in SHOW_SENDER_ONLY body: $body", body.contains("₹"))
            val publicVersion = notification.publicVersion
            assertNotNull("Lock-screen publicVersion must remain attached", publicVersion)
            assertEquals(
                app.getString(R.string.notification_budget_alert_redacted_title),
                publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertEquals(
                app.getString(R.string.notification_budget_alert_redacted_body),
                publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
        }

    @Test
    fun `missing POST_NOTIFICATIONS permission skips posting cleanly`() =
        runTest {
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "OVERALL",
                        yearMonth = "2026-12",
                        scopeLabel = null,
                        isExceeded = false,
                        utilizationPercent = 80,
                        spentPaise = 800_000L,
                        limitPaise = 1_000_000L,
                        overspentPaise = 0L,
                    ),
                )
            assertFalse(posted)
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun `contentIntent routes to DESTINATION_PASSBOOK when launch intent is available`() =
        runTest {
            val launchIntent = Intent("android.intent.action.MAIN").setPackage(app.packageName)
            shadowOf(app.packageManager).addResolveInfoForIntent(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName),
                android.content.pm.ResolveInfo().apply {
                    activityInfo =
                        android.content.pm.ActivityInfo().apply {
                            packageName = app.packageName
                            name = "com.mysmsapp.privatesms.MainActivity"
                        }
                },
            )
            assertNotNull(launchIntent)
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "OVERALL",
                        yearMonth = "2026-12",
                        scopeLabel = null,
                        isExceeded = false,
                        utilizationPercent = 80,
                        spentPaise = 800_000L,
                        limitPaise = 1_000_000L,
                        overspentPaise = 0L,
                    ),
                )
            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            val pendingIntent = notification.contentIntent
            assertNotNull(pendingIntent)
            val savedIntent = shadowOf(pendingIntent).savedIntent
            assertEquals(
                NotificationActionContract.DESTINATION_PASSBOOK,
                savedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        }

    @Test
    fun `finance lock enabled and locked redacts budget alert even when whole app lock is disabled`() =
        runTest {
            val financeAuth =
                FinanceAuthSessionManager().apply {
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    lockSession()
                }
            assertTrue(financeAuth.isFinanceLocked())
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    financeAuthSessionManager = financeAuth,
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:FOOD_AND_DINING",
                        yearMonth = "2026-12",
                        scopeLabel = "Food & Dining",
                        isExceeded = true,
                        utilizationPercent = 110,
                        spentPaise = 550_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 50_000L,
                    ),
                )
            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Budget alert", title)
            assertFalse("Expected category omitted from redacted title: $title", title.contains("Food"))
            assertFalse("Expected spent amount omitted from redacted body: $body", body.contains("5,500"))
            assertFalse("Expected limit amount omitted from redacted body: $body", body.contains("5,000"))
            assertFalse("Expected overspent amount omitted from redacted body: $body", body.contains("500"))
            assertFalse("Expected rupee symbol omitted from redacted body: $body", body.contains("₹"))
        }

    @Test
    @Suppress("LongMethod")
    fun `unhydrated finance auth state fails closed and resolves to unredacted once hydrated disabled`() =
        runTest {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val delayedStore =
                    object : FinancePinStore {
                        override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                        override fun read(): FinancePinRecord {
                            readStarted.countDown()
                            assertTrue(allowRead.await(5, TimeUnit.SECONDS))
                            return FinancePinRecord(financeLockEnabled = false)
                        }

                        override fun write(record: FinancePinRecord) = Unit

                        override fun clear() = Unit
                    }
                val financeAuth =
                    FinanceAuthSessionManager(
                        pinStore = delayedStore,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(financeAuth.isAuthStateHydrated.value)
                assertTrue(financeAuth.isFinanceLocked())

                val helper =
                    BudgetAlertNotificationHelper(
                        context = app,
                        vaultAuthSessionManager = unlockedVaultManager(),
                        previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_OTP_CODES),
                        financeAuthSessionManager = financeAuth,
                    )
                val payload =
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:FOOD_AND_DINING",
                        yearMonth = "2026-12",
                        scopeLabel = "Food & Dining",
                        isExceeded = true,
                        utilizationPercent = 110,
                        spentPaise = 550_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 50_000L,
                    )

                assertTrue(helper.postBudgetAlertNotification(payload))
                val redacted = shadowOf(notificationManager).allNotifications.single()
                val redactedTitle =
                    redacted.extras
                        .getCharSequence(Notification.EXTRA_TITLE)
                        ?.toString()
                        .orEmpty()
                val redactedBody =
                    redacted.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        .orEmpty()
                assertEquals("Budget alert", redactedTitle)
                assertFalse(redactedBody.contains("₹"))

                allowRead.countDown()
                financeAuth.awaitHydration()
                assertTrue(financeAuth.isAuthStateHydrated.value)
                assertFalse(financeAuth.isFinanceLocked())

                assertTrue(helper.postBudgetAlertNotification(payload))
                val unredacted = shadowOf(notificationManager).allNotifications.single()
                val unredactedTitle =
                    unredacted.extras
                        .getCharSequence(Notification.EXTRA_TITLE)
                        ?.toString()
                        .orEmpty()
                val unredactedBody =
                    unredacted.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        .orEmpty()
                assertTrue("Expected category in unredacted title: $unredactedTitle", unredactedTitle.contains("Food & Dining"))
                assertTrue("Expected spent amount in unredacted body: $unredactedBody", unredactedBody.contains("5,500"))
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `finance pin storage read error fails closed to redacted budget alert`() =
        runTest {
            val failingStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord = throw IOException("Simulated unreadable FinancePinStore")

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                }
            val financeAuth =
                FinanceAuthSessionManager(
                    pinStore = failingStore,
                    pbkdf2Iterations = 10_000,
                )
            financeAuth.awaitHydration()
            assertTrue(financeAuth.hasPinStorageReadError.value)
            assertTrue(financeAuth.isFinanceLocked())

            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    financeAuthSessionManager = financeAuth,
                )
            val posted =
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:UTILITIES",
                        yearMonth = "2026-12",
                        scopeLabel = "Utilities",
                        isExceeded = false,
                        utilizationPercent = 88,
                        spentPaise = 440_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 0L,
                    ),
                )
            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Budget alert", title)
            assertFalse(title.contains("Utilities"))
            assertFalse(body.contains("4,400"))
            assertFalse(body.contains("₹"))
        }

    @Test
    @Suppress("LongMethod")
    fun `cancelActiveBudgetAlertNotifications cancels budget alerts while preserving unrelated channel notifications`() =
        runTest {
            val vaultAuth = unlockedVaultManager()
            val financeAuth =
                FinanceAuthSessionManager().apply {
                    setFinanceLockEnabled(enabled = false)
                }
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = vaultAuth,
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_OTP_CODES),
                    financeAuthSessionManager = financeAuth,
                )
            val dispatcher = AndroidSmsNotificationDispatcher(app, vaultAuth)

            assertTrue(
                helper.postBudgetAlertNotification(
                    BudgetAlertNotificationPayload(
                        scopeKey = "CATEGORY:FOOD_AND_DINING",
                        yearMonth = "2026-12",
                        scopeLabel = "Food & Dining",
                        isExceeded = true,
                        utilizationPercent = 110,
                        spentPaise = 550_000L,
                        limitPaise = 500_000L,
                        overspentPaise = 50_000L,
                    ),
                ),
            )
            val unrelatedNotification =
                NotificationCompat
                    .Builder(app, NotificationChannelRouter.CHANNEL_PERSONAL)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("Personal message")
                    .setContentText("Hello")
                    .build()
            notificationManager.notify(99_001, unrelatedNotification)
            assertEquals(2, notificationManager.activeNotifications.size)

            dispatcher.cancelActiveBudgetAlertNotifications()
            assertEquals(1, notificationManager.activeNotifications.size)
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                notificationManager.activeNotifications
                    .single()
                    .notification.channelId,
            )

            // Re-post and confirm helper.cancelActiveBudgetAlertNotifications() also cancels budget alerts.
            val overallPayload =
                BudgetAlertNotificationPayload(
                    scopeKey = "OVERALL",
                    yearMonth = "2026-12",
                    scopeLabel = null,
                    isExceeded = false,
                    utilizationPercent = 85,
                    spentPaise = 850_000L,
                    limitPaise = 1_000_000L,
                    overspentPaise = 0L,
                )
            assertTrue(helper.postBudgetAlertNotification(overallPayload))
            assertEquals(2, notificationManager.activeNotifications.size)
            helper.cancelActiveBudgetAlertNotifications()
            assertEquals(1, notificationManager.activeNotifications.size)
            assertEquals(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                notificationManager.activeNotifications
                    .single()
                    .notification.channelId,
            )

            // Re-post and confirm cancelAllActiveNotifications also clears CHANNEL_BUDGET_ALERTS.
            assertTrue(helper.postBudgetAlertNotification(overallPayload))
            assertEquals(2, notificationManager.activeNotifications.size)
            dispatcher.cancelAllActiveNotifications()
            assertEquals(0, notificationManager.activeNotifications.size)
        }
}
