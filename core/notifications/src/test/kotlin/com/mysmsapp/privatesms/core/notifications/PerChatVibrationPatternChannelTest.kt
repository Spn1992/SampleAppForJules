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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNotificationManager
import java.security.MessageDigest
import java.util.Locale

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

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        shadows = [CountingShadowNotificationManager::class],
    )
    fun `burst of 100 standard messages triggers at most one notificationChannels hydration and zero getNotificationChannel calls`() =
        runTest {
            val shadow = Shadow.extract<CountingShadowNotificationManager>(notificationManager)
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
                    routingStores =
                        NotificationRoutingStores(
                            conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
                        ),
                )
            try {
                shadow.resetCallCounts()
                for (index in 1..100) {
                    dispatcher.notifyIncomingSmsSuspend(
                        messageUri = Uri.parse("content://sms/${9000 + index}"),
                        sender = "+91982010%04d".format(Locale.ROOT, index),
                        body = "Standard burst message #$index",
                        threadId = 9000L + index,
                        category = SmsCategory.PERSONAL,
                    )
                }
                assertEquals(
                    "Standard message burst must hydrate notificationChannels at most once",
                    1,
                    shadow.notificationChannelsCallCount,
                )
                assertEquals(
                    "Standard message burst must make zero getNotificationChannel IPCs",
                    0,
                    shadow.getNotificationChannelCallCount,
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        shadows = [CountingShadowNotificationManager::class],
    )
    fun `channel creation rotation and deletion update cached lookup results immediately`() {
        val shadow = Shadow.extract<CountingShadowNotificationManager>(notificationManager)
        val threadId = 801L
        val sender = "+919820100801"
        val threadKey = "thread:$threadId"

        assertNull(PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender))
        assertEquals(1, shadow.notificationChannelsCallCount)
        assertEquals(0, shadow.getNotificationChannelCallCount)

        val settingsIntent =
            PerThreadNotificationChannelManager.buildChannelSettingsIntent(
                context = context,
                threadId = threadId,
                sender = sender,
            )
        val defaultId = settingsIntent.getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID)!!
        assertEquals(defaultId, PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender))
        assertEquals(1, shadow.notificationChannelsCallCount)
        assertEquals(0, shadow.getNotificationChannelCallCount)

        val shortId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        vibrationPattern = ConversationVibrationPattern.SHORT.name,
                        customChannelId = defaultId,
                    ),
            )
        val getChannelBeforeShortLookup = shadow.getNotificationChannelCallCount
        assertEquals(shortId, PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender))
        assertEquals(getChannelBeforeShortLookup, shadow.getNotificationChannelCallCount)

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
        val getChannelBeforeLongLookup = shadow.getNotificationChannelCallCount
        assertEquals(longId, PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender))
        assertEquals(getChannelBeforeLongLookup, shadow.getNotificationChannelCallCount)

        PerThreadNotificationChannelManager.deleteChannelById(context, longId)
        val getChannelBeforeDeletedLookup = shadow.getNotificationChannelCallCount
        assertNull(PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender))
        assertEquals(1, shadow.notificationChannelsCallCount)
        assertEquals(getChannelBeforeDeletedLookup, shadow.getNotificationChannelCallCount)
    }

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        shadows = [CountingShadowNotificationManager::class],
    )
    fun `deleteAllPerThreadChannels resets cached lookup set immediately`() {
        val shadow = Shadow.extract<CountingShadowNotificationManager>(notificationManager)
        assertNull(PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 802L, "+919820100802"))

        val chA = PerThreadNotificationChannelManager.ensureChannelForConversation(context, 802L, "+919820100802")
        val chB = PerThreadNotificationChannelManager.ensureChannelForConversation(context, 803L, "+919820100803")
        assertEquals(chA, PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 802L, "+919820100802"))
        assertEquals(chB, PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 803L, "+919820100803"))

        assertEquals(2, PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context))
        val callsAfterDeleteAll = shadow.notificationChannelsCallCount
        val getChannelAfterDeleteAll = shadow.getNotificationChannelCallCount
        assertNull(PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 802L, "+919820100802"))
        assertNull(PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 803L, "+919820100803"))
        assertEquals(callsAfterDeleteAll, shadow.notificationChannelsCallCount)
        assertEquals(getChannelAfterDeleteAll, shadow.getNotificationChannelCallCount)
    }

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        shadows = [CountingShadowNotificationManager::class],
    )
    fun `hydration failure does not cache empty set and retries on subsequent lookup`() {
        val shadow = Shadow.extract<CountingShadowNotificationManager>(notificationManager)
        val expectedId =
            PerThreadNotificationChannelManager.ensureChannelForConversation(
                context = context,
                threadId = 810L,
                sender = "+919820100810",
            )

        shadow.throwOnGetNotificationChannels = true
        assertNull(PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 810L, "+919820100810"))
        assertEquals(1, shadow.notificationChannelsCallCount)

        shadow.throwOnGetNotificationChannels = false
        assertEquals(
            expectedId,
            PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 810L, "+919820100810"),
        )
        assertEquals(2, shadow.notificationChannelsCallCount)

        assertEquals(
            expectedId,
            PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, 810L, "+919820100810"),
        )
        assertEquals(2, shadow.notificationChannelsCallCount)
        assertEquals(0, shadow.getNotificationChannelCallCount)
    }

    @Test
    fun `cached lookup preserves candidateThreadKeys priority and hex encoding parity`() {
        val threadId = 820L
        val sender = "+91 98201-00820"
        val normalizedSenderId =
            PerThreadNotificationChannelManager.ensureChannelForConversation(
                context = context,
                threadId = null,
                sender = sender,
                vibrationPattern = ConversationVibrationPattern.LONG,
            )
        assertEquals(
            normalizedSenderId,
            PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender),
        )

        val threadLongId =
            PerThreadNotificationChannelManager.ensureChannelForConversation(
                context = context,
                threadId = threadId,
                sender = sender,
                vibrationPattern = ConversationVibrationPattern.LONG,
            )
        assertEquals(
            threadLongId,
            PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender),
        )

        val threadDefaultId =
            PerThreadNotificationChannelManager.ensureChannelForConversation(
                context = context,
                threadId = threadId,
                sender = sender,
                vibrationPattern = ConversationVibrationPattern.DEFAULT,
            )
        assertEquals(
            threadDefaultId,
            PerThreadNotificationChannelManager.findExistingPerThreadChannelId(context, threadId, sender),
        )

        val digest = MessageDigest.getInstance("SHA-256").digest("thread:$threadId".toByteArray(Charsets.UTF_8))
        val expectedHex = (0 until 8).joinToString("") { "%02x".format(Locale.ROOT, digest[it].toInt() and 0xFF) }
        assertEquals("thread_custom_$expectedHex", threadDefaultId)
        assertEquals("thread_custom_${expectedHex}_vib_long", threadLongId)
    }
}

@Implements(NotificationManager::class)
class CountingShadowNotificationManager : ShadowNotificationManager() {
    var notificationChannelsCallCount: Int = 0
        private set
    var getNotificationChannelCallCount: Int = 0
        private set
    var throwOnGetNotificationChannels: Boolean = false

    fun resetCallCounts() {
        notificationChannelsCallCount = 0
        getNotificationChannelCallCount = 0
    }

    @Implementation(minSdk = Build.VERSION_CODES.O)
    override fun getNotificationChannels(): MutableList<NotificationChannel> {
        notificationChannelsCallCount += 1
        if (throwOnGetNotificationChannels) {
            throw SecurityException("Simulated notificationChannels IPC failure")
        }
        return super.getNotificationChannels()
    }

    @Implementation(minSdk = Build.VERSION_CODES.O)
    override fun getNotificationChannel(channelId: String?): NotificationChannel? {
        getNotificationChannelCallCount += 1
        return super.getNotificationChannel(channelId)
    }
}
