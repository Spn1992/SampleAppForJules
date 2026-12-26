package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
    shadows = [WaveN713NotificationChannelRegistrationBatchingTest.CountingShadowNotificationManager::class],
)
class WaveN713NotificationChannelRegistrationBatchingTest {
    private lateinit var context: Context
    private lateinit var manager: NotificationManager

    @Before
    fun setUp() {
        NotificationChannelSupport.resetRegistrationCacheForTesting()
        CountingShadowNotificationManager.reset()
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager = context.getSystemService(NotificationManager::class.java)!!
    }

    @After
    fun tearDown() {
        NotificationChannelSupport.resetRegistrationCacheForTesting()
        CountingShadowNotificationManager.reset()
    }

    @Test
    fun `initial registration uses one batched IPC and preserves all static channel attributes`() {
        NotificationChannelSupport.ensureChannelsRegistered(context)

        assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)
        assertEquals(1, CountingShadowNotificationManager.batchChannelCalls.size)
        assertEquals(
            NotificationChannelsContract.allChannels.size,
            CountingShadowNotificationManager.batchChannelCalls.single().size,
        )

        for (spec in NotificationChannelsContract.allChannels) {
            val channel = manager.getNotificationChannel(spec.channelId)
            assertNotNull("Expected channel ${spec.channelId}", channel)
            val expectedImportance =
                if (spec.silentByDefault) {
                    NotificationManager.IMPORTANCE_LOW
                } else {
                    NotificationManager.IMPORTANCE_HIGH
                }
            val expectedVisibility =
                when {
                    spec.hideCompletelyOnLockScreen -> Notification.VISIBILITY_SECRET
                    spec.redactSensitiveLockScreenPreview -> Notification.VISIBILITY_PRIVATE
                    else -> Notification.VISIBILITY_PUBLIC
                }
            assertEquals(context.getString(spec.displayNameResId!!), channel.name.toString())
            assertEquals(context.getString(spec.descriptionResId!!), channel.description)
            assertEquals(expectedImportance, channel.importance)
            assertEquals(expectedVisibility, channel.lockscreenVisibility)
            assertEquals(spec.allowBubbles, channel.canBubble())
            if (spec.silentByDefault) {
                assertNull(channel.sound)
                assertFalse(channel.shouldVibrate())
            }
        }
    }

    @Test
    fun `burst of 20 incoming notifications performs zero additional channel registration IPCs`() {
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
            dispatcher.ensureChannelsRegistered()
            assertEquals(1, CountingShadowNotificationManager.batchChannelCalls.size)
            assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)

            repeat(20) { index ->
                dispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/inbox/${700 + index}"),
                    sender = "+1555010${1000 + index}",
                    body = "Burst message $index",
                    subId = 1,
                    threadId = 700L + index,
                    senderDisplayName = "Sender $index",
                    category = SmsCategory.PERSONAL,
                )
            }

            assertEquals(1, CountingShadowNotificationManager.batchChannelCalls.size)
            assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)
            assertTrue(manager.activeNotifications.size >= 20)
        } finally {
            db.close()
        }
    }

    @Test
    fun `locale change and explicit cache reset trigger batched re-registration`() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
        NotificationChannelSupport.ensureChannelsRegistered(context)
        assertEquals(1, CountingShadowNotificationManager.batchChannelCalls.size)

        val hindiConfig =
            Configuration(context.resources.configuration).apply {
                setLocales(LocaleList(Locale.forLanguageTag("hi-IN")))
            }
        val hindiContext = context.createConfigurationContext(hindiConfig)

        NotificationChannelSupport.ensureChannelsRegistered(hindiContext)
        assertEquals(2, CountingShadowNotificationManager.batchChannelCalls.size)
        NotificationChannelSupport.ensureChannelsRegistered(hindiContext)
        assertEquals(2, CountingShadowNotificationManager.batchChannelCalls.size)

        NotificationChannelSupport.resetRegistrationCacheForTesting()
        NotificationChannelSupport.ensureChannelsRegistered(hindiContext)
        assertEquals(3, CountingShadowNotificationManager.batchChannelCalls.size)
        assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)
    }

    @Test
    fun `null NotificationManager and IPC failure do not poison registration cache`() {
        val nullManagerContext =
            object : ContextWrapper(context) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.NOTIFICATION_SERVICE) null else super.getSystemService(name)
            }

        NotificationChannelSupport.ensureChannelsRegistered(nullManagerContext)
        assertEquals(0, CountingShadowNotificationManager.batchChannelCalls.size)

        CountingShadowNotificationManager.throwOnNextBatch = true
        val thrown =
            runCatching {
                NotificationChannelSupport.ensureChannelsRegistered(context)
            }.exceptionOrNull()
        assertNotNull("Expected simulated IPC failure to propagate", thrown)
        assertEquals(0, CountingShadowNotificationManager.batchChannelCalls.size)

        NotificationChannelSupport.ensureChannelsRegistered(context)
        assertEquals(1, CountingShadowNotificationManager.batchChannelCalls.size)
        assertEquals(NotificationChannelsContract.allChannels.size, manager.notificationChannels.size)
    }

    @Test
    fun `ensureSimSlotChannelsRegistered batches calls, skips empty lists, and updates carrier labels`() {
        val emptyResult =
            NotificationChannelSupport.ensureSimSlotChannelsRegistered(
                context = context,
                slots = listOf(SimSlotChannelDescriptor(slotNumber = 99, carrierLabel = "Invalid")),
            )
        assertTrue(emptyResult.isEmpty())
        assertEquals(0, CountingShadowNotificationManager.batchChannelCalls.size)
        assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)

        val registered =
            NotificationChannelSupport.ensureSimSlotChannelsRegistered(
                context = context,
                slots =
                    listOf(
                        SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Airtel"),
                        SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Jio"),
                    ),
            )
        assertEquals(listOf("messages_sim_slot_1", "messages_sim_slot_2"), registered)
        assertEquals(1, CountingShadowNotificationManager.batchChannelCalls.size)
        assertEquals(2, CountingShadowNotificationManager.batchChannelCalls.single().size)
        assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)
        assertEquals("SIM 1 · Jio", manager.getNotificationChannel("messages_sim_slot_1").name.toString())

        NotificationChannelSupport.ensureSimSlotChannelsRegistered(
            context = context,
            slots = listOf(SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Vi")),
        )
        assertEquals(2, CountingShadowNotificationManager.batchChannelCalls.size)
        assertEquals(0, CountingShadowNotificationManager.singleChannelCalls.size)
        assertEquals("SIM 1 · Vi", manager.getNotificationChannel("messages_sim_slot_1").name.toString())
    }

    @Implements(NotificationManager::class)
    class CountingShadowNotificationManager : ShadowNotificationManager() {
        @Implementation
        override fun createNotificationChannel(channel: NotificationChannel) {
            if (!insideBatchCall) {
                singleChannelCalls += channel
            }
            super.createNotificationChannel(channel)
        }

        @Implementation
        override fun createNotificationChannels(channels: List<NotificationChannel>) {
            if (throwOnNextBatch) {
                throwOnNextBatch = false
                throw IllegalStateException("Simulated NotificationManager IPC failure")
            }
            batchChannelCalls += channels.toList()
            insideBatchCall = true
            try {
                super.createNotificationChannels(channels)
            } finally {
                insideBatchCall = false
            }
        }

        companion object {
            val singleChannelCalls: MutableList<NotificationChannel> = mutableListOf()
            val batchChannelCalls: MutableList<List<NotificationChannel>> = mutableListOf()
            var throwOnNextBatch: Boolean = false
            private var insideBatchCall: Boolean = false

            fun reset() {
                singleChannelCalls.clear()
                batchChannelCalls.clear()
                throwOnNextBatch = false
                insideBatchCall = false
            }
        }
    }
}
