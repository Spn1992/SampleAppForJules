package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN857InlineReplyVaultPrivacyTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `appendInlineReplySuspend cancels notification and posts no public text for vaulted thread`() =
        runTest {
            val privacyFilter = MessageNotificationPrivacyFilter(vaultDao)
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                val notificationId = dispatcher.threadNotificationId(threadId = 301L, sender = SENDER_A)
                dispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/301"),
                    sender = SENDER_A,
                    body = "Original public message",
                    subId = 1,
                    threadId = 301L,
                )
                assertNotNull(shadowOf(notificationManager).getNotification(notificationId))

                // Move thread into Vault after the notification was posted
                vaultDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 301L,
                        normalizedAddressKey = "+919900000099",
                        lockedAtMillis = 1_000L,
                    ),
                )

                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = SENDER_A,
                    replyText = "Secret reply that must not appear in shade",
                    threadId = 301L,
                    subId = 1,
                    senderDisplayName = "Vaulted Contact",
                )

                assertNull(
                    "Stale public notification must be cancelled for vaulted thread",
                    shadowOf(notificationManager).getNotification(notificationId),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `appendInlineReplySuspend cancels notification and posts no public text for vaulted sender address`() =
        runTest {
            val privacyFilter = MessageNotificationPrivacyFilter(vaultDao)
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                val notificationId = dispatcher.threadNotificationId(threadId = 302L, sender = SENDER_A)
                dispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/302"),
                    sender = SENDER_A,
                    body = "Before vaulting",
                    subId = 1,
                    threadId = 302L,
                )
                assertNotNull(shadowOf(notificationManager).getNotification(notificationId))

                vaultDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 999L,
                        normalizedAddressKey = SENDER_A,
                        lockedAtMillis = 1_000L,
                    ),
                )

                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = SENDER_A,
                    replyText = "Reply to vaulted sender",
                    threadId = null,
                    subId = 1,
                    senderDisplayName = "Vaulted Sender",
                )

                assertNull(
                    "Stale public notification must be cancelled for vaulted sender",
                    shadowOf(notificationManager).getNotification(notificationId),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `appendInlineReplySuspend fails closed and cancels notification when VaultTrashDao throws`() =
        runTest {
            val throwingDao =
                object : VaultTrashDao by vaultDao {
                    override suspend fun isThreadOrNormalizedAddressesVaulted(
                        threadId: Long?,
                        normalizedAddressKeys: Collection<String>,
                    ): Boolean = error("Simulated SQLCipher read failure")
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(throwingDao),
                )
            try {
                val notificationId = dispatcher.threadNotificationId(threadId = 303L, sender = SENDER_B)
                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = SENDER_B,
                    replyText = "Should fail closed",
                    threadId = 303L,
                    subId = 1,
                    senderDisplayName = "Contact",
                )

                assertNull(shadowOf(notificationManager).getNotification(notificationId))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `appendInlineReplySuspend preserves inline reply rendering for non-vaulted thread and sender`() =
        runTest {
            val privacyFilter = MessageNotificationPrivacyFilter(vaultDao)
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                val notificationId = dispatcher.threadNotificationId(threadId = 304L, sender = SENDER_B)
                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = SENDER_B,
                    replyText = "See you at 6pm",
                    threadId = 304L,
                    subId = 1,
                    senderDisplayName = "Public Friend",
                )

                val posted = shadowOf(notificationManager).getNotification(notificationId)
                assertNotNull(posted)
                val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
                assertNotNull(style)
                assertEquals(
                    "See you at 6pm",
                    style!!
                        .messages
                        .last()
                        .text
                        .toString(),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    companion object {
        private const val SENDER_A = "+919876543210"
        private const val SENDER_B = "+919811122233"
    }
}
