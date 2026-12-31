package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.notifications.ConversationBubbleSupport
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationLaunchIntentSupport
import com.mysmsapp.privatesms.core.security.InMemoryLauncherAliasPreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AndroidAwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MainActivityLaunchIntentContractTest {
    @Test
    fun sharedMainActivityClassNameConstant_matchesMainActivityClassName() {
        assertEquals(
            MainActivity::class.java.name,
            AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME,
        )
    }

    @Test
    fun notificationPendingIntentsAndConversationShortcuts_targetMainActivityAcrossAllLauncherIconPresets() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val expectedComponent = ComponentName(app.packageName, MainActivity::class.java.name)
        val aliasManager = LauncherAliasManager(app, InMemoryLauncherAliasPreferencesStore())
        val awayNotifier = AndroidAwayModeStatusNotifier(app)

        for (preset in LauncherIconPreset.entries) {
            aliasManager.selectPreset(preset)
            assertOnlySelectedAliasEnabled(app, aliasManager, preset)
            assertNotificationPendingIntentsTargetMainActivity(app, expectedComponent, preset)
            assertConversationShortcutTargetsMainActivity(app, expectedComponent, preset)
            assertAwayModeNotificationTargetsMainActivity(
                app = app,
                notificationManager = notificationManager,
                awayNotifier = awayNotifier,
                expectedComponent = expectedComponent,
                preset = preset,
            )
        }
    }

    private fun assertOnlySelectedAliasEnabled(
        app: Application,
        aliasManager: LauncherAliasManager,
        selectedPreset: LauncherIconPreset,
    ) {
        for (other in LauncherIconPreset.entries) {
            val expectedState =
                if (other == selectedPreset) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
            assertEquals(
                "Expected alias $other state after selecting $selectedPreset",
                expectedState,
                app.packageManager.getComponentEnabledSetting(aliasManager.componentNameFor(other)),
            )
        }
    }

    private fun assertNotificationPendingIntentsTargetMainActivity(
        app: Application,
        expectedComponent: ComponentName,
        preset: LauncherIconPreset,
    ) {
        val destinationPendingIntent =
            NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                context = app,
                requestCode = 1000 + preset.ordinal,
                destination = NotificationActionContract.DESTINATION_PASSBOOK,
            )
        assertNotNull("Destination PendingIntent must be non-null for preset $preset", destinationPendingIntent)
        val destinationShadow = Shadows.shadowOf(destinationPendingIntent!!)
        assertEquals(expectedComponent, destinationShadow.savedIntent.component)
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            destinationShadow.flags,
        )
        assertNotNull(
            "Destination intent must resolve cleanly after selecting preset $preset",
            app.packageManager.resolveActivity(destinationShadow.savedIntent, 0),
        )

        val conversationPendingIntent =
            NotificationLaunchIntentSupport.buildLaunchPendingIntent(
                context = app,
                requestCode = 2000 + preset.ordinal,
            ) {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+15550199")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 77L)
            }
        assertNotNull("Conversation PendingIntent must be non-null for preset $preset", conversationPendingIntent)
        val conversationShadow = Shadows.shadowOf(conversationPendingIntent!!)
        assertEquals(expectedComponent, conversationShadow.savedIntent.component)
        assertTrue(
            conversationShadow.savedIntent.getBooleanExtra(
                NotificationActionContract.EXTRA_OPEN_CONVERSATION,
                false,
            ),
        )
        assertNotNull(
            "Conversation intent must resolve cleanly after selecting preset $preset",
            app.packageManager.resolveActivity(conversationShadow.savedIntent, 0),
        )
    }

    private fun assertConversationShortcutTargetsMainActivity(
        app: Application,
        expectedComponent: ComponentName,
        preset: LauncherIconPreset,
    ) {
        val shortcutIntent =
            ConversationBubbleSupport.buildConversationShortcutIntent(
                context = app,
                sender = "+15550199",
                threadId = 77L,
            )
        assertEquals(expectedComponent, shortcutIntent.component)
        assertEquals(Intent.ACTION_VIEW, shortcutIntent.action)
        assertTrue(shortcutIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals(
            "+15550199",
            shortcutIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER),
        )
        assertEquals(
            77L,
            shortcutIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L),
        )
        assertNotNull(
            "Shortcut intent must resolve cleanly after selecting preset $preset",
            app.packageManager.resolveActivity(shortcutIntent, 0),
        )
    }

    private fun assertAwayModeNotificationTargetsMainActivity(
        app: Application,
        notificationManager: NotificationManager,
        awayNotifier: AndroidAwayModeStatusNotifier,
        expectedComponent: ComponentName,
        preset: LauncherIconPreset,
    ) {
        awayNotifier.showOrUpdate(
            settings =
                AwayModeSettings(
                    isEnabled = true,
                    activePreset = AwayModePreset.MEETING,
                    expiresAtEpochMillis = null,
                ),
            nowEpochMillis = 1_750_000_000_000L,
        )
        val awayNotification =
            Shadows
                .shadowOf(notificationManager)
                .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
        assertNotNull("Away Mode notification must be posted for preset $preset", awayNotification)
        val awayContentIntent = awayNotification!!.contentIntent
        assertNotNull("Away Mode notification must have contentIntent for preset $preset", awayContentIntent)
        val awaySavedIntent = Shadows.shadowOf(awayContentIntent!!).savedIntent
        assertEquals(expectedComponent, awaySavedIntent.component)
        assertNotNull(
            "Away Mode contentIntent must resolve cleanly after selecting preset $preset",
            app.packageManager.resolveActivity(awaySavedIntent, 0),
        )
    }

    @Test
    fun suffixedPackageNames_stillTargetCanonicalMainActivityClassName() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val variantPackageNames =
            listOf(
                "com.mysmsapp.privatesms",
                "com.mysmsapp.privatesms.debug",
                "com.mysmsapp.privatesms.offline",
                "com.mysmsapp.privatesms.offline.debug",
            )

        for (variantPackage in variantPackageNames) {
            val wrappedContext =
                object : ContextWrapper(baseContext) {
                    override fun getPackageName(): String = variantPackage
                }
            val expectedComponent = ComponentName(variantPackage, MainActivity::class.java.name)

            val directIntent = AppLaunchIntentContract.buildMainActivityIntent(wrappedContext)
            assertEquals(expectedComponent, directIntent.component)

            val notifPendingIntent =
                NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                    context = wrappedContext,
                    requestCode = 9001,
                    destination = NotificationActionContract.DESTINATION_SCHEDULER,
                )
            assertNotNull(notifPendingIntent)
            assertEquals(expectedComponent, Shadows.shadowOf(notifPendingIntent!!).savedIntent.component)

            val shortcutIntent =
                ConversationBubbleSupport.buildConversationShortcutIntent(
                    context = wrappedContext,
                    sender = "+919820111222",
                    threadId = 42L,
                )
            assertEquals(expectedComponent, shortcutIntent.component)
        }
    }

    @Test
    fun notificationReminderIdIntentHelpers_extractTrimAndClearExtras() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val validIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(
                    NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                    NotificationActionContract.DESTINATION_REMINDERS,
                )
                putExtra(NotificationActionContract.EXTRA_REMINDER_ID, "  bill-42  ")
            }
        assertEquals("bill-42", extractNotificationReminderIdFromIntent(validIntent))

        clearNotificationDestinationIntentExtras(validIntent)
        assertEquals(null, extractNotificationReminderIdFromIntent(validIntent))
        assertEquals(
            false,
            validIntent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )
        assertEquals(false, validIntent.hasExtra(NotificationActionContract.EXTRA_REMINDER_ID))

        val blankIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(NotificationActionContract.EXTRA_REMINDER_ID, "   ")
            }
        assertEquals(null, extractNotificationReminderIdFromIntent(blankIntent))
        assertEquals(null, extractNotificationReminderIdFromIntent(null))
    }
}
