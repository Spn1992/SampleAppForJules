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
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNotificationManager

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
    shadows = [WaveN464NotificationCancelDeduplicationTest.CountingShadowNotificationManager::class],
)
class WaveN464NotificationCancelDeduplicationTest {
    @Test
    fun `cancelAllActiveNotifications cancels each unique notification id at most once when tracked active and summary ids overlap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val countingShadow = Shadow.extract<CountingShadowNotificationManager>(manager)

        val db = buildInMemoryPrivacyDb(context)
        try {
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao()),
                )
            postOverlappingNotifications(context, manager, dispatcher)

            val activeIdsBeforeCancel = manager.activeNotifications.map { it.id }.toSet()
            assertTrue(
                "Expected multiple overlapping active notifications before cancel",
                activeIdsBeforeCancel.size >= 3,
            )
            assertTrue(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID in activeIdsBeforeCancel)
            assertTrue(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID in activeIdsBeforeCancel)

            countingShadow.cancelledIds.clear()
            dispatcher.cancelAllActiveNotifications()

            assertEquals(0, manager.activeNotifications.size)
            val cancelledIds = countingShadow.cancelledIds
            assertEquals(
                "Expected every active notification ID to be cancelled",
                activeIdsBeforeCancel,
                cancelledIds.toSet(),
            )
            assertEquals(
                "NotificationManager.cancel(id) must be called at most once per unique notification ID",
                cancelledIds.distinct().size,
                cancelledIds.size,
            )
        } finally {
            db.close()
        }
    }

    private fun buildInMemoryPrivacyDb(context: Context): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private fun postOverlappingNotifications(
        context: Context,
        manager: NotificationManager,
        dispatcher: AndroidSmsNotificationDispatcher,
    ) {
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/501"),
            sender = "+15550100501",
            body = "Hello overlap one",
            subId = 1,
            threadId = 501L,
        )
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/502"),
            sender = "+15550100502",
            body = "Hello overlap two",
            subId = 1,
            threadId = 502L,
        )
        val discreetVaultNotification =
            Notification
                .Builder(context, NotificationChannelRouter.CHANNEL_VAULT_DISCREET)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle("New update")
                .build()
        manager.notify(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID, discreetVaultNotification)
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

    @Implements(NotificationManager::class)
    class CountingShadowNotificationManager : ShadowNotificationManager() {
        val cancelledIds: MutableList<Int> = mutableListOf()

        @Implementation
        override fun cancel(id: Int) {
            cancelledIds.add(id)
            super.cancel(id)
        }
    }
}
