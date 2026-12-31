@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookRecurringRenewalNotificationHelperTest {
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

    private fun fakePassbookPrivacyStore(
        hideBalancesDefault: Boolean = false,
        throwOnRead: Boolean = false,
    ): PassbookPrivacyPreferencesStore {
        val dao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

                override suspend fun getByKey(key: String): AppMetadataEntity? {
                    if (throwOnRead) throw IOException("simulated storage error")
                    return AppMetadataEntity(
                        metadataKey = key,
                        metadataValue = hideBalancesDefault.toString(),
                        createdAtEpochMillis = 1L,
                        updatedAtEpochMillis = 1L,
                    )
                }

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun upsertAll(entities: List<AppMetadataEntity>) = Unit

                override suspend fun deleteByKey(key: String) = Unit

                override suspend fun deleteByKeys(keys: List<String>) = Unit
            }
        return PassbookPrivacyPreferencesStore(dao)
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

    private fun lockedFinanceManager(): FinanceAuthSessionManager =
        FinanceAuthSessionManager().apply {
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            lockSession()
        }

    private fun registerLauncherActivity() {
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName),
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = "com.mysmsapp.privatesms.MainActivity"
                    }
            },
        )
    }

    private fun Notification.titleAndBody(): Pair<String, String> =
        extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty() to
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    @Test
    fun `unlocked renewal posts on bills channel with VISIBILITY_PRIVATE, redacted publicVersion, and Passbook intent`() =
        runTest {
            registerLauncherActivity()
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_OTP_CODES),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "detected:netflix",
                    merchantDisplayName = "Netflix",
                    amountPaise = 64_900L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 3,
                )

            assertTrue(helper.postRenewalNotification(payload))
            val notification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(ScheduleNotificationHelper.CHANNEL_BILLS, notification.channelId)
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)

            val (title, body) = notification.titleAndBody()
            assertTrue("Expected merchant name in unlocked title: $title", title.contains("Netflix"))
            assertTrue("Expected lead days in unlocked title: $title", title.contains("3"))
            assertTrue("Expected amount in unlocked body: $body", body.contains("649"))

            val publicVersion = notification.publicVersion
            assertNotNull(publicVersion)
            assertEquals(NotificationCompat.VISIBILITY_PUBLIC, publicVersion!!.visibility)
            val (publicTitle, publicBody) = publicVersion.titleAndBody()
            assertFalse("Public title must not leak merchant: $publicTitle", publicTitle.contains("Netflix"))
            assertFalse("Public body must not leak amount: $publicBody", publicBody.contains("649"))

            val launchIntent = shadowOf(notification.contentIntent).savedIntent
            assertEquals(
                NotificationActionContract.DESTINATION_PASSBOOK,
                launchIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        }

    @Test
    fun `redacts merchant and amount when Whole-App Lock is active`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = lockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "manual:tpl-rent",
                    merchantDisplayName = "House Rent",
                    amountPaise = 2_500_000L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 0,
                )

            assertTrue(helper.postRenewalNotification(payload))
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
            assertFalse("Locked title must not leak merchant: $title", title.contains("House Rent"))
            assertFalse("Locked body must not leak amount: $body", body.contains("25,000"))
            assertEquals(app.getString(R.string.notification_recurring_renewal_redacted_title), title)
        }

    @Test
    fun `redacts merchant and amount when Finance Lock is active`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    financeAuthSessionManager = lockedFinanceManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "detected:spotify",
                    merchantDisplayName = "Spotify",
                    amountPaise = 11_900L,
                    dueLocalDateIso = "2026-12-31",
                    daysUntilDue = 1,
                )

            assertTrue(helper.postRenewalNotification(payload))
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
            assertFalse("Finance-locked title must not leak merchant: $title", title.contains("Spotify"))
            assertFalse("Finance-locked body must not leak amount: $body", body.contains("119"))
        }

    @Test
    fun `redacts merchant and amount when Passbook hide-balances default is enabled or unreadable`() =
        runTest {
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "detected:icloud",
                    merchantDisplayName = "iCloud",
                    amountPaise = 21_900L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 0,
                )

            val hiddenHelper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = true),
                )
            assertTrue(hiddenHelper.postRenewalNotification(payload))
            val hiddenNotification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(
                app.getString(R.string.notification_recurring_renewal_redacted_title),
                hiddenNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )

            notificationManager.cancelAll()

            val failingHelper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(throwOnRead = true),
                )
            assertTrue(failingHelper.postRenewalNotification(payload))
            val failingNotification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(
                app.getString(R.string.notification_recurring_renewal_redacted_title),
                failingNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
        }

    @Test
    fun `redacts merchant and amount when NotificationPreviewPrivacyMode is HIDE_SENDER_AND_CONTENT`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "detected:jiofiber",
                    merchantDisplayName = "JioFiber",
                    amountPaise = 99_900L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 0,
                )

            assertTrue(helper.postRenewalNotification(payload))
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
            assertFalse("Redacted mode must not leak merchant: $title", title.contains("JioFiber"))
            assertFalse("Redacted mode must not leak amount: $body", body.contains("999"))
        }

    @Test
    fun `cancelling renewal notifications leaves unrelated bills channel notifications intact`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            helper.ensureChannelsRegistered()

            // Post an unrelated Smart Reminder notification on the shared `bills` channel.
            val unrelatedBill =
                NotificationCompat
                    .Builder(app, ScheduleNotificationHelper.CHANNEL_BILLS)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("Electricity bill")
                    .setContentText("Due tomorrow")
                    .build()
            notificationManager.notify(9_001, unrelatedBill)

            assertTrue(
                helper.postRenewalNotification(
                    PassbookRecurringRenewalNotificationPayload(
                        commitmentKey = "detected:netflix",
                        merchantDisplayName = "Netflix",
                        amountPaise = 64_900L,
                        dueLocalDateIso = "2026-12-30",
                        daysUntilDue = 1,
                    ),
                ),
            )
            assertEquals(2, shadowOf(notificationManager).allNotifications.size)

            helper.cancelRenewalNotification("detected:netflix")
            val remaining = shadowOf(notificationManager).allNotifications
            assertEquals(1, remaining.size)
            assertEquals(
                "Electricity bill",
                remaining
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString(),
            )
        }

    @Test
    fun `redacts merchant and amount when NotificationPreviewPrivacyMode is SHOW_SENDER_ONLY`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "detected:hotstar",
                    merchantDisplayName = "Disney+ Hotstar",
                    amountPaise = 149_900L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 2,
                )

            assertTrue(helper.postRenewalNotification(payload))
            val notification = shadowOf(notificationManager).allNotifications.single()
            val (title, body) = notification.titleAndBody()
            assertEquals(app.getString(R.string.notification_recurring_renewal_redacted_title), title)
            assertFalse("SHOW_SENDER_ONLY title must not leak merchant: $title", title.contains("Hotstar"))
            assertFalse("SHOW_SENDER_ONLY body must not leak amount: $body", body.contains("1,499"))
        }

    @Test
    fun `fails closed to redacted copy when Lazy NotificationPreviewPreferencesStore throws`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = dagger.Lazy { unlockedVaultManager() },
                    financeAuthSessionManager = dagger.Lazy { FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) } },
                    previewPreferencesStore = dagger.Lazy { throw IllegalStateException("preview store unavailable") },
                    passbookPrivacyPreferencesStore = dagger.Lazy { fakePassbookPrivacyStore(hideBalancesDefault = false) },
                )
            val payload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "detected:youtube",
                    merchantDisplayName = "YouTube Premium",
                    amountPaise = 14_900L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 1,
                )

            assertTrue(helper.postRenewalNotification(payload))
            val notification = shadowOf(notificationManager).allNotifications.single()
            val (title, body) = notification.titleAndBody()
            assertEquals(app.getString(R.string.notification_recurring_renewal_redacted_title), title)
            assertFalse("Failing preview store must not leak merchant: $title", title.contains("YouTube"))
            assertFalse("Failing preview store must not leak amount: $body", body.contains("149"))
        }

    @Test
    fun `unlocked non-INR renewal formats amount using commitment currency and device locale`() =
        runTest {
            val previousLocale = java.util.Locale.getDefault()
            try {
                java.util.Locale.setDefault(java.util.Locale.US)
                val helper =
                    PassbookRecurringRenewalNotificationHelper(
                        context = app,
                        vaultAuthSessionManager = unlockedVaultManager(),
                        previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                        passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                    )
                val payload =
                    PassbookRecurringRenewalNotificationPayload(
                        commitmentKey = "detected:github",
                        merchantDisplayName = "GitHub",
                        amountPaise = 1_000L,
                        dueLocalDateIso = "2026-12-30",
                        daysUntilDue = 1,
                        currencyCode = "USD",
                    )

                assertTrue(helper.postRenewalNotification(payload))
                val notification = shadowOf(notificationManager).allNotifications.single()
                val (title, body) = notification.titleAndBody()
                assertTrue("Expected merchant in title: $title", title.contains("GitHub"))
                assertTrue("Expected USD formatting in body: $body", body.contains("$10"))
                assertFalse("Must not hardcode rupee symbol for USD: $body", body.contains("₹"))
            } finally {
                java.util.Locale.setDefault(previousLocale)
            }
        }

    @Test
    fun `cancelAllRenewalNotifications clears active renewal notifications while preserving unrelated bills notifications`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            helper.ensureChannelsRegistered()

            val unrelatedBill =
                NotificationCompat
                    .Builder(app, ScheduleNotificationHelper.CHANNEL_BILLS)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("Water bill")
                    .setContentText("Due next week")
                    .build()
            notificationManager.notify(9_002, unrelatedBill)

            assertTrue(
                helper.postRenewalNotification(
                    PassbookRecurringRenewalNotificationPayload(
                        commitmentKey = "detected:netflix",
                        merchantDisplayName = "Netflix",
                        amountPaise = 64_900L,
                        dueLocalDateIso = "2026-12-30",
                        daysUntilDue = 1,
                    ),
                ),
            )
            assertTrue(
                helper.postRenewalNotification(
                    PassbookRecurringRenewalNotificationPayload(
                        commitmentKey = "detected:spotify",
                        merchantDisplayName = "Spotify",
                        amountPaise = 11_900L,
                        dueLocalDateIso = "2026-12-31",
                        daysUntilDue = 2,
                    ),
                ),
            )
            assertEquals(3, notificationManager.activeNotifications.size)

            helper.cancelAllRenewalNotifications()

            val remaining = notificationManager.activeNotifications
            assertEquals(1, remaining.size)
            assertEquals(
                "Water bill",
                remaining
                    .single()
                    .notification
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString(),
            )
        }

    @Test
    fun `postRenewalNotification returns false without posting when commitmentKey is blank`() =
        runTest {
            val helper =
                PassbookRecurringRenewalNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            val blankPayload =
                PassbookRecurringRenewalNotificationPayload(
                    commitmentKey = "   ",
                    merchantDisplayName = "Netflix",
                    amountPaise = 64_900L,
                    dueLocalDateIso = "2026-12-30",
                    daysUntilDue = 1,
                )

            assertFalse(helper.postRenewalNotification(blankPayload))
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }
}
