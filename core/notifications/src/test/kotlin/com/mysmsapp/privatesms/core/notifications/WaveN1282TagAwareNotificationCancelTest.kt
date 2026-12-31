package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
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
import kotlinx.coroutines.runBlocking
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
    shadows = [WaveN1282TagAwareNotificationCancelTest.RecordingCancelShadowNotificationManager::class],
)
class WaveN1282TagAwareNotificationCancelTest {
    @Test
    fun `cancelAllActiveNotifications clears tagged recurring renewal alerts deduplicates untagged ids and preserves unrelated channels`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val recordingShadow = Shadow.extract<RecordingCancelShadowNotificationManager>(manager)

        val unrelatedChannelId = "unrelated_non_sensitive_status"
        manager.createNotificationChannel(
            NotificationChannel(
                unrelatedChannelId,
                "Status",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )

        val db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        try {
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao()),
                )

            val unrelatedId = 99_424
            postMixedSensitiveAndUnrelatedNotifications(
                context = context,
                manager = manager,
                dispatcher = dispatcher,
                unrelatedChannelId = unrelatedChannelId,
                unrelatedId = unrelatedId,
            )

            val expectedRenewalTag = PassbookRecurringRenewalNotificationHelper.notificationTagFor("netflix-monthly-plan")
            val expectedRenewalId = PassbookRecurringRenewalNotificationHelper.notificationIdFor("netflix-monthly-plan")
            assertTrue(
                "Expected tagged renewal alert in activeNotifications before cancel",
                manager.activeNotifications.any { it.tag == expectedRenewalTag && it.id == expectedRenewalId },
            )

            recordingShadow.untaggedCancelledIds.clear()
            recordingShadow.taggedCancelledPairs.clear()

            dispatcher.cancelAllActiveNotifications()

            val remaining = manager.activeNotifications
            assertEquals(1, remaining.size)
            assertEquals(unrelatedId, remaining.single().id)
            assertEquals("unrelated_tag", remaining.single().tag)
            assertEquals(listOf(expectedRenewalTag to expectedRenewalId), recordingShadow.taggedCancelledPairs)
            assertEquals(
                "NotificationManager.cancel(id) must be called at most once per unique untagged ID",
                recordingShadow.untaggedCancelledIds.distinct().size,
                recordingShadow.untaggedCancelledIds.size,
            )
        } finally {
            db.close()
        }
    }

    private fun postMixedSensitiveAndUnrelatedNotifications(
        context: Context,
        manager: NotificationManager,
        dispatcher: AndroidSmsNotificationDispatcher,
        unrelatedChannelId: String,
        unrelatedId: Int,
    ) {
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/701"),
            sender = "+15550100701",
            body = "Sensitive message",
            subId = 1,
            threadId = 701L,
        )
        val renewalHelper = PassbookRecurringRenewalNotificationHelper(context = context)
        val postedRenewal =
            runBlocking {
                renewalHelper.postRenewalNotification(
                    PassbookRecurringRenewalNotificationPayload(
                        commitmentKey = "netflix-monthly-plan",
                        merchantDisplayName = "Netflix",
                        amountPaise = 64_900L,
                        dueLocalDateIso = "2027-01-01",
                        daysUntilDue = 1,
                    ),
                )
            }
        assertTrue("Expected tagged renewal notification to be posted", postedRenewal)
        val unrelatedNotification =
            Notification
                .Builder(context, unrelatedChannelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Background status")
                .build()
        manager.notify("unrelated_tag", unrelatedId, unrelatedNotification)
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
    class RecordingCancelShadowNotificationManager : ShadowNotificationManager() {
        val untaggedCancelledIds: MutableList<Int> = mutableListOf()
        val taggedCancelledPairs: MutableList<Pair<String?, Int>> = mutableListOf()

        @Implementation
        override fun cancel(id: Int) {
            untaggedCancelledIds.add(id)
            super.cancel(id)
        }

        @Implementation
        override fun cancel(
            tag: String?,
            id: Int,
        ) {
            if (tag != null) {
                taggedCancelledPairs.add(tag to id)
            }
            super.cancel(tag, id)
        }
    }
}
