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
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationInlineReplyFailureDispatcherTest {
    private lateinit var privacyDb: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        privacyDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(privacyDb.vaultTrashDao())
    }

    @After
    fun tearDown() {
        privacyDb.close()
    }

    @Test
    fun `notifyInlineReplyFailedSuspend replaces thread notification with default-role guidance and clears group summary`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            registerLauncherActivity(context)

            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/901"),
                sender = "+15550109001",
                body = "Can you reply?",
                subId = 1,
                threadId = 901L,
            )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val threadNotifId =
                manager.activeNotifications
                    .first { it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID }
                    .id

            dispatcher.notifyInlineReplyFailedSuspend(
                notificationId = threadNotifId,
                sender = "+15550109001",
                threadId = 901L,
                senderDisplayName = "Alice",
                failureReason = "Default SMS role required",
            )

            assertEquals(1, manager.activeNotifications.size)
            val failedSbn = manager.activeNotifications.single()
            assertEquals(threadNotifId, failedSbn.id)
            assertEquals(NotificationChannelRouter.CHANNEL_FAILED, failedSbn.notification.channelId)
            val text =
                failedSbn.notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals(
                context.getString(R.string.notification_failed_reply_default_role_to_recipient, "Alice"),
                text,
            )
            val launchIntent = shadowOf(failedSbn.notification.contentIntent).savedIntent
            assertTrue(launchIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
            assertEquals("+15550109001", launchIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        }

    @Test
    fun `notifyInlineReplyFailedSuspend redacts recipient when whole-app lock is active and suppresses vaulted threads`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            registerLauncherActivity(context)

            val lockManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val lockedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    vaultAuthSessionManager = lockManager,
                )
            lockedDispatcher.notifyInlineReplyFailedSuspend(
                notificationId = 9020,
                sender = "+15550109002",
                threadId = 902L,
                senderDisplayName = "Secret Contact",
                failureReason = "Default SMS role required",
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val lockedNotif = manager.activeNotifications.single { it.id == 9020 }.notification
            val title =
                lockedNotif.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                lockedNotif.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals(AppBrandConfig.DEFAULT_APP_NAME, title)
            assertEquals(context.getString(R.string.notification_failed_message_title), text)
            assertNotNull(lockedNotif.publicVersion)
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(lockedNotif))
            assertFalse(text.contains("Secret Contact"))
            assertFalse(text.contains("+15550109002"))
            val lockedIntent = shadowOf(lockedNotif.contentIntent).savedIntent
            assertFalse(lockedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))

            privacyDb.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 903L,
                    normalizedAddressKey = "15550109003",
                    lockedAtMillis = 1_000L,
                ),
            )
            val unlockedDispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            unlockedDispatcher.notifyInlineReplyFailedSuspend(
                notificationId = 9030,
                sender = "+15550109003",
                threadId = 903L,
                senderDisplayName = "Vaulted Person",
                failureReason = "Default SMS role required",
            )
            assertTrue(manager.activeNotifications.none { it.id == 9030 })
        }

    private fun registerLauncherActivity(context: Context) {
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
                exported = true
            }
        pm.addOrUpdateActivity(activityInfo)
        val launcherFilter =
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
    }
}
