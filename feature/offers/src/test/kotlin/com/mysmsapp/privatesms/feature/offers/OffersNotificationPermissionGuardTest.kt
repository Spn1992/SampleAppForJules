package com.mysmsapp.privatesms.feature.offers

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OffersNotificationPermissionGuardTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val anchorNowMillis = 1_765_886_400_000L

    @Test
    fun manualRemindBeforeExpiry_requestsPermission_blocksFalseConfirmationOnDeny_andRecoversOnResume() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(app).clearNextStartedActivities()

        val offer = sampleOffer()
        val scheduledRequests = mutableListOf<OfferExpiryReminderRequest>()
        val permissionRequests = AtomicInteger(0)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }

        setOfferDetailContent(
            lifecycleRegistry = lifecycleRegistry,
            offer = offer,
            onScheduleExpiryReminder = { scheduledRequests.add(it) },
            onRequestNotificationPermission = { callback ->
                permissionRequests.incrementAndGet()
                pendingPermissionCallback = callback
            },
        )

        assertEquals(0, permissionRequests.get())
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_PERMISSION_BANNER).assertDoesNotExist()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequests.get())
        assertTrue("Must not schedule before permission is granted", scheduledRequests.isEmpty())

        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(false) }
        composeRule.waitForIdle()
        assertTrue(scheduledRequests.isEmpty())
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_SUCCESS).assertDoesNotExist()

        assertIsolatedPolitePermissionBanner()

        val settingsButton = composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_OPEN_SETTINGS_BUTTON)
        settingsButton.assertIsDisplayed()
        settingsButton.assertHeightIsAtLeast(48.dp)
        settingsButton.performClick()
        composeRule.waitForIdle()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedIntent?.action)
        assertEquals(app.packageName, startedIntent?.getStringExtra(Settings.EXTRA_APP_PACKAGE))

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_PERMISSION_BANNER).assertDoesNotExist()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, scheduledRequests.size)
        assertEquals(1, permissionRequests.get())
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_SUCCESS).performScrollTo().assertIsDisplayed()
    }

    private fun setOfferDetailContent(
        lifecycleRegistry: LifecycleRegistry,
        offer: OfferCardItem,
        onScheduleExpiryReminder: suspend (OfferExpiryReminderRequest) -> Unit,
        onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit),
    ) {
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                MySmsTheme {
                    OffersScreen(
                        state =
                            OffersUiState(
                                isLoading = false,
                                visibleOffers = listOf(offer),
                                activeCount = 1,
                                selectedOffer = offer,
                            ),
                        onBackClick = {},
                        onQueryChange = {},
                        onSelectFilter = {},
                        onSelectOffer = {},
                        onCopyCode = {},
                        onMarkAsUsed = {},
                        onMarkAsActive = {},
                        onDismissOffer = {},
                        onOpenSourceSms = { _, _ -> },
                        onScheduleExpiryReminder = onScheduleExpiryReminder,
                        nowEpochMillisProvider = { anchorNowMillis },
                        onRequestNotificationPermission = onRequestNotificationPermission,
                    )
                }
            }
        }
    }

    @Test
    fun autoRemindToggle_blocksEnablingWhenOsNotificationsDisabled_andOffersSettingsRecovery() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)
        Shadows.shadowOf(app).clearNextStartedActivities()

        val toggledValues = mutableListOf<Boolean>()

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            autoRemindBookmarkedOffers = false,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onToggleAutoRemindBookmarkedOffers = { toggledValues.add(it) },
                    onRequestNotificationPermission = { callback -> callback(false) },
                )
            }
        }

        composeRule.onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE).performClick()
        composeRule.waitForIdle()

        assertTrue("Must not enable auto-remind when OS notifications are disabled", toggledValues.isEmpty())
        composeRule.onNodeWithText("Settings").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedIntent?.action)
    }

    private fun sampleOffer(): OfferCardItem =
        OfferCardItem(
            offerId = "offer-permission-guard",
            sourceSmsId = "sms:offer-permission-guard",
            senderAddress = "VM-PROMO-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            merchantInitial = "S",
            couponCode = "SWIGGY150",
            discountSummary = "Flat Rs.150 OFF",
            expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
            expiryLabel = "2 days left",
            isExpiringTonight = false,
            isExpiringSoon = false,
            isUsed = false,
            sourceBodyPreview = "Use SWIGGY150 to get Rs.150 OFF",
            receivedAtEpochMillis = anchorNowMillis - 3_600_000L,
        )

    private fun assertIsolatedPolitePermissionBanner() {
        val banner = composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_PERMISSION_BANNER)
        banner.performScrollTo()
        banner.assertIsDisplayed()
        banner.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                androidx.compose.ui.test.hasParent(
                    androidx.compose.ui.test
                        .hasTestTag(OffersTestTags.SHEET_REMINDER_PERMISSION_BANNER),
                ) and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
    }
}
