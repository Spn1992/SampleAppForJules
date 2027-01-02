package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1459ScheduledSmsConfirmationNotificationTest {
    private lateinit var context: Context
    private lateinit var manager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = context.getSystemService(NotificationManager::class.java)!!
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
                exported = true
            }
        pm.addOrUpdateActivity(activityInfo)
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
    }

    private fun fakePreviewStore(mode: NotificationPreviewPrivacyMode): NotificationPreviewPreferencesStore =
        object : NotificationPreviewPreferencesStore {
            private val flow = MutableStateFlow(mode)

            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flow

            override suspend fun getMode(): NotificationPreviewPrivacyMode = flow.value
        }

    @Test
    fun `unredacted confirmation notification posts on scheduled channel with VISIBILITY_PRIVATE and 3 actions`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            val posted =
                helper.postScheduledSmsConfirmationAlert(
                    scheduleUuid = UUID.randomUUID().toString(),
                    recipientDisplayName = "Alex Rivera",
                    bodyPreview = "Meet at 5pm sharp",
                    isVaultedConversation = false,
                )
            assertTrue(posted)

            val notifications = manager.activeNotifications.map { it.notification }
            assertEquals(1, notifications.size)
            val notification = notifications.single()
            assertEquals(ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES, notification.channelId)
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
            assertNotNull("Expected redacted publicVersion", notification.publicVersion)

            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue(title.contains("Alex Rivera"))
            assertTrue(text.contains("Meet at 5pm sharp"))

            val actions = notification.actions.orEmpty()
            assertEquals(3, actions.size)
            val actionIntents = actions.map { shadowOf(it.actionIntent).savedIntent.action }
            assertEquals(
                listOf(
                    NotificationActionContract.ACTION_CONFIRM_SCHEDULED_SMS,
                    NotificationActionContract.ACTION_SNOOZE_SCHEDULED_SMS,
                    NotificationActionContract.ACTION_CANCEL_SCHEDULED_SMS,
                ),
                actionIntents,
            )
        }

    @Test
    fun `Whole-App Lock redacts confirmation notification, omits quick actions, and deep-links to scheduler`() =
        runTest {
            val auth =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val helper = ScheduleNotificationHelper(context, auth)
            helper.postScheduledSmsConfirmationAlert(
                scheduleUuid = UUID.randomUUID().toString(),
                recipientDisplayName = "Secret Contact",
                bodyPreview = "OTP 992211",
                isVaultedConversation = false,
            )

            val notification = manager.activeNotifications.single().notification
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse(title.contains("Secret Contact"))
            assertFalse(text.contains("992211"))
            assertTrue("Expected zero quick actions while locked", notification.actions.isNullOrEmpty())
            val contentIntent = shadowOf(notification.contentIntent).savedIntent
            assertEquals(
                NotificationActionContract.DESTINATION_SCHEDULER,
                contentIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        }

    @Test
    fun `NotificationPreviewPrivacyMode hides body and omits quick actions`() =
        runTest {
            val auth = VaultAuthSessionManager().apply { setAppLockEnabled(false) }
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    vaultAuthSessionManager = auth,
                    previewPreferencesStore = fakePreviewStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT),
                )
            helper.postScheduledSmsConfirmationAlert(
                scheduleUuid = UUID.randomUUID().toString(),
                recipientDisplayName = "Jordan Lee",
                bodyPreview = "Bank PIN 4321",
                isVaultedConversation = false,
            )

            val notification = manager.activeNotifications.single().notification
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse(title.contains("Jordan Lee"))
            assertFalse(text.contains("4321"))
            assertTrue(notification.actions.isNullOrEmpty())
        }

    @Test
    fun `vaulted scheduled confirmation notification is completely suppressed`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            val posted =
                helper.postScheduledSmsConfirmationAlert(
                    scheduleUuid = UUID.randomUUID().toString(),
                    recipientDisplayName = "Vault Contact",
                    bodyPreview = "Private note",
                    isVaultedConversation = true,
                )

            assertFalse(posted)
            assertTrue(manager.activeNotifications.isEmpty())
        }
}
