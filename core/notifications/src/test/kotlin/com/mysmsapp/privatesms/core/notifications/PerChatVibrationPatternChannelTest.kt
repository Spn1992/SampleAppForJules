package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class PerChatVibrationPatternChannelTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        notificationManager = context.getSystemService(NotificationManager::class.java)
    }

    @After
    fun tearDown() {
        PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context)
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `ensurePerThreadChannel configures SHORT, LONG, and OFF vibration patterns with PII-free channel IDs`() {
        val threadKey = "sender:+919820199888"

        val shortId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        vibrationPattern = ConversationVibrationPattern.SHORT.name,
                    ),
            )
        assertTrue(PerThreadNotificationChannelManager.isPerThreadChannelId(shortId))
        assertFalse(shortId.contains("9820199888"))
        val shortChannel = notificationManager.getNotificationChannel(shortId)
        assertNotNull(shortChannel)
        assertTrue(shortChannel!!.shouldVibrate())
        assertArrayEquals(longArrayOf(0L, 100L, 100L, 100L), shortChannel.vibrationPattern)

        val longId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        vibrationPattern = ConversationVibrationPattern.LONG.name,
                        customChannelId = shortId,
                    ),
            )
        assertNotEquals(shortId, longId)
        assertNull("Superseded SHORT channel must be deleted on rotation", notificationManager.getNotificationChannel(shortId))
        val longChannel = notificationManager.getNotificationChannel(longId)
        assertNotNull(longChannel)
        assertTrue(longChannel!!.shouldVibrate())
        assertArrayEquals(longArrayOf(0L, 1000L), longChannel.vibrationPattern)

        val offId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        vibrationPattern = ConversationVibrationPattern.OFF.name,
                        customChannelId = longId,
                    ),
            )
        assertNotEquals(longId, offId)
        assertNull("Superseded LONG channel must be deleted on rotation", notificationManager.getNotificationChannel(longId))
        val offChannel = notificationManager.getNotificationChannel(offId)
        assertNotNull(offChannel)
        assertFalse(offChannel!!.shouldVibrate())

        val defaultId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                        vibrationPattern = null,
                        customChannelId = offId,
                    ),
            )
        assertEquals(PerThreadNotificationChannelManager.channelIdForThreadKey(threadKey), defaultId)
        assertNull("Superseded OFF channel must be deleted on rotation back to DEFAULT", notificationManager.getNotificationChannel(offId))
        assertNotNull(notificationManager.getNotificationChannel(defaultId))
    }

    @Test
    fun `SILENT and MUTED disable sound and vibration while preserving saved vibrationPattern`() {
        val threadKey = "thread:710"
        val silentPref =
            ConversationNotificationPreferenceEntity(
                threadKey = threadKey,
                alertLevel = ConversationAlertLevel.SILENT.name,
                isMuted = false,
                vibrationPattern = ConversationVibrationPattern.SHORT.name,
            )
        val silentChannelId = PerThreadNotificationChannelManager.ensurePerThreadChannel(context, silentPref)
        val silentChannel = notificationManager.getNotificationChannel(silentChannelId)
        assertNotNull(silentChannel)
        assertFalse(silentChannel!!.shouldVibrate())
        assertNull(silentChannel.sound)
        assertEquals(ConversationVibrationPattern.SHORT, silentPref.resolvedVibrationPattern())

        val mutedPref = silentPref.copy(isMuted = true, alertLevel = ConversationAlertLevel.MUTED.name)
        val mutedChannelId = PerThreadNotificationChannelManager.ensurePerThreadChannel(context, mutedPref)
        val mutedChannel = notificationManager.getNotificationChannel(mutedChannelId)
        assertNotNull(mutedChannel)
        assertFalse(mutedChannel!!.shouldVibrate())
        assertNull(mutedChannel.sound)
        assertEquals(ConversationVibrationPattern.SHORT, mutedPref.resolvedVibrationPattern())
    }

    @Test
    @Suppress("LongMethod")
    fun `dispatcher routes custom vibrationPattern to rotated per-thread channel and leaves default on shared channel`() =
        runTest {
            val prefDao = database.conversationNotificationPreferenceDao()
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleDao = database.blockRuleDao(),
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = NotificationRoutingStores(conversationNotificationPreferenceDao = prefDao),
                )
            try {
                // Default / null vibrationPattern without other overrides stays on shared personal channel.
                prefDao.upsert(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:711",
                        alertLevel = ConversationAlertLevel.DEFAULT.name,
                        vibrationPattern = null,
                        updatedAtEpochMillis = 1_796_400_000_000L,
                    ),
                )
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/711"),
                    sender = "+919820100711",
                    body = "Default vibration chat",
                    threadId = 711L,
                    category = SmsCategory.PERSONAL,
                )
                val shadowNm = shadowOf(notificationManager)
                val defaultNotif =
                    shadowNm.allNotifications.firstOrNull {
                        it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES &&
                            it.channelId == NotificationChannelRouter.CHANNEL_PERSONAL
                    }
                assertNotNull("Expected null vibrationPattern to remain on shared personal channel", defaultNotif)

                // Non-default vibrationPattern routes to rotated per-thread channel.
                prefDao.upsert(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:712",
                        alertLevel = ConversationAlertLevel.DEFAULT.name,
                        vibrationPattern = ConversationVibrationPattern.LONG.name,
                        updatedAtEpochMillis = 1_796_400_001_000L,
                    ),
                )
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/712"),
                    sender = "+919820100712",
                    body = "Long vibration chat",
                    threadId = 712L,
                    category = SmsCategory.PERSONAL,
                )
                val expectedLongChannelId =
                    PerThreadNotificationChannelManager.channelIdForThreadKey(
                        threadKey = "thread:712",
                        vibrationPattern = ConversationVibrationPattern.LONG,
                    )
                val longNotif =
                    shadowNm.allNotifications.firstOrNull {
                        it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES &&
                            it.channelId == expectedLongChannelId
                    }
                assertNotNull("Expected LONG vibrationPattern to route to rotated per-thread channel", longNotif)
                val longChannel = notificationManager.getNotificationChannel(expectedLongChannelId)
                assertNotNull(longChannel)
                assertArrayEquals(longArrayOf(0L, 1000L), longChannel!!.vibrationPattern)
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `switching from SILENT or MUTED to audible rotates to fresh IMPORTANCE_HIGH channel with sound and vibration`() {
        val threadKey = "thread:720"
        val silentPref =
            ConversationNotificationPreferenceEntity(
                threadKey = threadKey,
                alertLevel = ConversationAlertLevel.SILENT.name,
                vibrationPattern = ConversationVibrationPattern.SHORT.name,
            )
        val silentId = PerThreadNotificationChannelManager.ensurePerThreadChannel(context, silentPref)
        assertTrue(PerThreadNotificationChannelManager.isSilentOrMutedChannelId(silentId))
        val silentChannel = notificationManager.getNotificationChannel(silentId)
        assertNotNull(silentChannel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, silentChannel!!.importance)
        assertFalse(silentChannel.shouldVibrate())

        val restoredAudiblePref =
            silentPref.copy(
                alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                customChannelId = silentId,
            )
        val audibleId = PerThreadNotificationChannelManager.ensurePerThreadChannel(context, restoredAudiblePref)
        assertNotEquals(silentId, audibleId)
        assertFalse(PerThreadNotificationChannelManager.isSilentOrMutedChannelId(audibleId))
        assertNull("Old SILENT channel must be deleted on rotation", notificationManager.getNotificationChannel(silentId))

        val audibleChannel = notificationManager.getNotificationChannel(audibleId)
        assertNotNull(audibleChannel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, audibleChannel!!.importance)
        assertNotNull("Audible channel must retain notification sound", audibleChannel.sound)
        assertTrue("Audible channel must restore vibration", audibleChannel.shouldVibrate())
        assertArrayEquals(longArrayOf(0L, 100L, 100L, 100L), audibleChannel.vibrationPattern)
    }

    @Test
    fun `rotating vibration pattern copies custom sound, audioAttributes, DND bypass, lights, and bubbles before deleting old channel`() {
        val threadKey = "thread:721"
        val initialId =
            PerThreadNotificationChannelManager.channelIdForThreadKey(
                threadKey = threadKey,
                vibrationPattern = ConversationVibrationPattern.DEFAULT,
            )
        val customSound = Uri.parse("content://media/internal/audio/media/99")
        val customAudioAttrs =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        val initialChannel =
            NotificationChannel(initialId, "Custom chat", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(customSound, customAudioAttrs)
                setBypassDnd(true)
                enableLights(true)
                lightColor = Color.MAGENTA
                setAllowBubbles(false)
            }
        notificationManager.createNotificationChannel(initialChannel)

        val rotatedId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        alertLevel = ConversationAlertLevel.DEFAULT.name,
                        vibrationPattern = ConversationVibrationPattern.LONG.name,
                        customChannelId = initialId,
                    ),
            )
        assertNotEquals(initialId, rotatedId)
        assertNull("Previous channel must be deleted after copying overrides", notificationManager.getNotificationChannel(initialId))

        val rotatedChannel = notificationManager.getNotificationChannel(rotatedId)
        assertNotNull(rotatedChannel)
        assertEquals(customSound, rotatedChannel!!.sound)
        assertEquals(customAudioAttrs, rotatedChannel.audioAttributes)
        assertTrue(rotatedChannel.canBypassDnd())
        assertTrue(rotatedChannel.shouldShowLights())
        assertEquals(Color.MAGENTA, rotatedChannel.lightColor)
        assertFalse(rotatedChannel.canBubble())
        assertTrue(rotatedChannel.shouldVibrate())
        assertArrayEquals(longArrayOf(0L, 1000L), rotatedChannel.vibrationPattern)
    }

    @Test
    fun `dispatcher routes restored DEFAULT chat to baseChannelId instead of leftover silent per-thread channel`() =
        runTest {
            val threadId = 722L
            val threadKey = "thread:$threadId"
            val staleSilentId =
                PerThreadNotificationChannelManager.ensurePerThreadChannel(
                    context = context,
                    preference =
                        ConversationNotificationPreferenceEntity(
                            threadKey = threadKey,
                            alertLevel = ConversationAlertLevel.SILENT.name,
                        ),
                )
            assertNotNull(notificationManager.getNotificationChannel(staleSilentId))

            val prefDao = database.conversationNotificationPreferenceDao()
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = threadKey,
                    alertLevel = ConversationAlertLevel.DEFAULT.name,
                    isMuted = false,
                    customChannelId = staleSilentId,
                    updatedAtEpochMillis = 1_796_400_050_000L,
                ),
            )
            assertFalse(
                PerThreadNotificationChannelManager.hasEffectiveCustomChannelOverrides(
                    prefDao.getByThreadKey(threadKey)!!,
                ),
            )

            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleDao = database.blockRuleDao(),
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = NotificationRoutingStores(conversationNotificationPreferenceDao = prefDao),
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/722"),
                    sender = "+919820100722",
                    body = "Back to default audible alerts",
                    threadId = threadId,
                    category = SmsCategory.PERSONAL,
                )
                val shadowNm = shadowOf(notificationManager)
                val posted =
                    shadowNm.allNotifications.firstOrNull {
                        it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES &&
                            it.channelId == NotificationChannelRouter.CHANNEL_PERSONAL
                    }
                assertNotNull("Restored DEFAULT chat must route to shared baseChannelId, not stale silent channel", posted)
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }
}
