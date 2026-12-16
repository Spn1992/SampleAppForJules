package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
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
class WaveBNotificationsTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `suppresses notifications for muted threads and SENDER, HEADER, PREFIX, KEYWORD block rules`() =
        runBlocking {
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:88",
                    isMuted = true,
                    updatedAtMillis = 1_000L,
                ),
            )
            db.blockRuleDao().upsertRule(
                BlockRuleEntity("b1", BlockRuleType.SENDER.name, "+919811112222", "+919811112222", 1L, 1L),
            )
            db.blockRuleDao().upsertRule(
                BlockRuleEntity("b2", BlockRuleType.HEADER.name, "SPAMCO", "SPAMCO", 1L, 1L),
            )
            db.blockRuleDao().upsertRule(
                BlockRuleEntity("b3", BlockRuleType.PREFIX.name, "140", "140", 1L, 1L),
            )
            db.blockRuleDao().upsertRule(
                BlockRuleEntity("b4", BlockRuleType.KEYWORD.name, "free lottery", "free lottery", 1L, 1L),
            )

            assertFalse(privacyFilter.shouldPostIncomingNotification(threadId = 88L, senderAddress = "+919900001111"))
            assertFalse(privacyFilter.shouldPostIncomingNotification(threadId = 1L, senderAddress = "+919811112222"))
            assertFalse(privacyFilter.shouldPostIncomingNotification(threadId = 2L, senderAddress = "VM-SPAMCO-P"))
            assertFalse(privacyFilter.shouldPostIncomingNotification(threadId = 3L, senderAddress = "1409988776"))
            assertFalse(
                privacyFilter.shouldPostIncomingNotification(
                    threadId = 4L,
                    senderAddress = "+919900002222",
                    messageBody = "Claim your FREE LOTTERY prize now!",
                ),
            )
            assertTrue(
                privacyFilter.shouldPostIncomingNotification(
                    threadId = 5L,
                    senderAddress = "AD-HDFCBK-S",
                    messageBody = "Your account statement is ready",
                ),
            )
        }

    @Test
    fun `attaches Copy and Delete action alongside Copy OTP with EXTRA_MESSAGE_URI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val messageUri = Uri.parse("content://sms/inbox/909")
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = messageUri,
            sender = "AD-HDFCBK-S",
            body = "Your OTP is 614829 for HDFC NetBanking login.",
            subId = 1,
            threadId = 55L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val otpNotification =
            shadowOf(manager)
                .allNotifications
                .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        val actions = otpNotification.actions?.toList().orEmpty()
        val copyAction = actions.firstOrNull { it.title == "Copy OTP" }
        val copyAndDeleteAction = actions.firstOrNull { it.title == "Copy & Delete" }

        assertNotNull("Expected Copy OTP action", copyAction)
        assertNotNull("Expected Copy & Delete action", copyAndDeleteAction)

        val savedIntent = shadowOf(copyAndDeleteAction!!.actionIntent).savedIntent
        assertEquals(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP, savedIntent.action)
        assertEquals("614829", savedIntent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE))
        assertEquals(messageUri.toString(), savedIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI))
    }
}
