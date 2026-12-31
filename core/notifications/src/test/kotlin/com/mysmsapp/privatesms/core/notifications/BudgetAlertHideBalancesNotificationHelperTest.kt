package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BudgetAlertHideBalancesNotificationHelperTest {
    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()
    }

    private fun unlockedVaultManager(): VaultAuthSessionManager =
        VaultAuthSessionManager().apply {
            setAppLockEnabled(false)
        }

    private fun fakePreviewStore(mode: NotificationPreviewPrivacyMode): NotificationPreviewPreferencesStore {
        val flow = MutableStateFlow(mode)
        return object : NotificationPreviewPreferencesStore {
            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flow

            override suspend fun getMode(): NotificationPreviewPrivacyMode = flow.value
        }
    }

    private fun fakePassbookPrivacyStore(
        hideBalancesDefault: Boolean = false,
        throwOnRead: Boolean = false,
    ): PassbookPrivacyPreferencesStore {
        val dao =
            object : AppMetadataDao {
                override suspend fun getByKey(key: String): AppMetadataEntity? {
                    if (throwOnRead) error("Simulated SQLCipher read error")
                    return AppMetadataEntity(
                        metadataKey = key,
                        metadataValue = hideBalancesDefault.toString(),
                        createdAtEpochMillis = 0L,
                        updatedAtEpochMillis = 0L,
                    )
                }

                override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun upsertAll(entities: List<AppMetadataEntity>) = Unit

                override suspend fun deleteByKey(key: String) = Unit

                override suspend fun deleteByKeys(keys: List<String>) = Unit
            }
        return PassbookPrivacyPreferencesStore(dao)
    }

    private fun samplePayload(isExceeded: Boolean = false): BudgetAlertNotificationPayload =
        BudgetAlertNotificationPayload(
            scopeKey = "CATEGORY:FOOD_AND_DINING",
            yearMonth = "2026-12",
            scopeLabel = "Food & Dining",
            isExceeded = isExceeded,
            utilizationPercent = if (isExceeded) 110 else 85,
            spentPaise = if (isExceeded) 550_000L else 425_000L,
            limitPaise = 500_000L,
            overspentPaise = if (isExceeded) 50_000L else 0L,
        )

    @Test
    fun `hide balances default redacts warning and exceeded budget alerts`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = true),
                )
            listOf(samplePayload(isExceeded = false), samplePayload(isExceeded = true)).forEach { payload ->
                notificationManager.cancelAll()
                assertTrue(helper.postBudgetAlertNotification(payload))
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
                assertFalse("Hidden-balances title must not leak category: $title", title.contains("Food"))
                assertFalse("Hidden-balances body must not leak rupee symbol: $body", body.contains("₹"))
            }
        }

    @Test
    fun `hide balances store read failure fails closed and disabled allows full budget alert`() =
        runTest {
            val failingHelper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(throwOnRead = true),
                )
            assertTrue(failingHelper.postBudgetAlertNotification(samplePayload(isExceeded = true)))
            assertEquals(
                "Budget alert",
                shadowOf(notificationManager)
                    .allNotifications
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString(),
            )

            notificationManager.cancelAll()
            val visibleHelper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = unlockedVaultManager(),
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS),
                    passbookPrivacyPreferencesStore = fakePassbookPrivacyStore(hideBalancesDefault = false),
                )
            assertTrue(visibleHelper.postBudgetAlertNotification(samplePayload(isExceeded = false)))
            val visibleTitle =
                shadowOf(notificationManager)
                    .allNotifications
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected category label when hide balances is off: $visibleTitle", visibleTitle.contains("Food & Dining"))
        }

    @Test
    fun `fails closed to redacted budget alert when Lazy NotificationPreviewPreferencesStore throws`() =
        runTest {
            val helper =
                BudgetAlertNotificationHelper(
                    context = app,
                    vaultAuthSessionManager = dagger.Lazy { unlockedVaultManager() },
                    financeAuthSessionManager =
                        dagger.Lazy {
                            com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager().apply {
                                setFinanceLockEnabled(false)
                            }
                        },
                    previewPreferencesStore = dagger.Lazy { error("preview store init failed") },
                    passbookPrivacyPreferencesStore = dagger.Lazy { fakePassbookPrivacyStore(hideBalancesDefault = false) },
                )
            assertTrue(helper.postBudgetAlertNotification(samplePayload(isExceeded = true)))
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
            assertFalse("Failing Lazy preview store must not leak category: $title", title.contains("Food"))
            assertFalse("Failing Lazy preview store must not leak amount: $body", body.contains("₹"))
        }
}
