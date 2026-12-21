package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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

            override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
                flow.value = mode
            }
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
}
