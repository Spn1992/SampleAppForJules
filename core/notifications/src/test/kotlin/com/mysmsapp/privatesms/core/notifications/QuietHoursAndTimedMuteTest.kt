package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietHoursAndTimedMuteTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var context: Context
    private val utc: ZoneId = ZoneId.of("UTC")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun epochUtc(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, minute)
            .atZone(utc)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `QuietHoursConfig handles midnight rollover and weekday filters deterministically`() {
        // 2026-06-01 is Monday, 2026-06-02 is Tuesday, 2026-06-03 is Wednesday.
        val config =
            QuietHoursConfig(
                enabled = true,
                startMinutesOfDay = 22 * 60,
                endMinutesOfDay = 7 * 60,
                activeDays = setOf(DayOfWeek.MONDAY),
                deliveryMode = QuietHoursDeliveryMode.SUPPRESS,
                allowOtpExceptions = true,
                allowVipExceptions = true,
            )

        // Monday 21:59 -> before window
        assertFalse(config.isActiveAt(epochUtc(2026, 6, 1, 21, 59), utc))
        // Monday 22:00 -> active
        assertTrue(config.isActiveAt(epochUtc(2026, 6, 1, 22, 0), utc))
        // Tuesday 02:30 -> active rollover from Monday night
        assertTrue(config.isActiveAt(epochUtc(2026, 6, 2, 2, 30), utc))
        // Tuesday 07:00 -> window ended (exclusive)
        assertFalse(config.isActiveAt(epochUtc(2026, 6, 2, 7, 0), utc))
        // Tuesday 22:30 -> Tuesday not enabled
        assertFalse(config.isActiveAt(epochUtc(2026, 6, 2, 22, 30), utc))
        // Wednesday 02:00 -> Tuesday not enabled, so no rollover
        assertFalse(config.isActiveAt(epochUtc(2026, 6, 3, 2, 0), utc))
    }

    @Test
    fun `QuietHoursPreferencesStore persists in encrypted AppMetadataDao and clears on full erasure`() =
        runTest {
            val store = AppMetadataQuietHoursPreferencesStore(db.appMetadataDao())
            assertFalse(store.getConfig().enabled)

            val updated =
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 23 * 60 + 15,
                    endMinutesOfDay = 6 * 60 + 30,
                    activeDays = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
                    deliveryMode = QuietHoursDeliveryMode.SUPPRESS,
                    allowOtpExceptions = false,
                    allowVipExceptions = true,
                )
            store.updateConfig(updated, nowMillis = 1_750_000_000_000L)
            assertEquals(updated, store.getConfig())
            assertEquals(updated, store.observeConfig().first())

            // Full app data erasure resets Quiet Hours back to defaults.
            db.clearAllTables()
            val reset = store.getConfig()
            assertFalse(reset.enabled)
            assertEquals(NotificationActionContract.DEFAULT_QUIET_HOURS_START_MINUTES, reset.startMinutesOfDay)
            assertEquals(NotificationActionContract.DEFAULT_QUIET_HOURS_END_MINUTES, reset.endMinutesOfDay)
            assertEquals(QuietHoursDeliveryMode.SILENT, reset.deliveryMode)
        }

    @Test
    fun `dispatcher suppresses non-exempt SMS during SUPPRESS Quiet Hours while allowing OTP and VIP`() =
        runTest {
            val quietStore = AppMetadataQuietHoursPreferencesStore(db.appMetadataDao())
            quietStore.updateConfig(
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 22 * 60,
                    endMinutesOfDay = 7 * 60,
                    activeDays = DayOfWeek.entries.toSet(),
                    deliveryMode = QuietHoursDeliveryMode.SUPPRESS,
                    allowOtpExceptions = true,
                    allowVipExceptions = true,
                ),
            )
            // Mark thread 90 as VIP with bypassDnd
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:90",
                    alertLevel = ConversationAlertLevel.DEFAULT.name,
                    isMuted = false,
                    bypassDnd = true,
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            val overnightMillis = epochUtc(2026, 6, 2, 1, 30)
            val dispatcher = createDispatcher(nowMillis = overnightMillis, quietStore = quietStore)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            // 1. Regular message -> suppressed completely
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/101"),
                sender = "+15550001111",
                body = "Hey, see you tomorrow!",
                subId = 1,
                threadId = 10L,
            )
            assertTrue(nonSummaryNotifications(manager).isEmpty())

            // 2. OTP message -> allowed by OTP exception
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/102"),
                sender = "AD-HDFCBK-S",
                body = "Your verification OTP is 842915",
                subId = 1,
                threadId = 11L,
            )
            assertEquals(1, nonSummaryNotifications(manager).size)

            // 3. VIP conversation with bypassDnd -> allowed by VIP exception
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/103"),
                sender = "+15559998888",
                body = "Urgent family update",
                subId = 1,
                threadId = 90L,
            )
            assertEquals(2, nonSummaryNotifications(manager).size)
        }

    @Test
    fun `dispatcher delivers non-exempt SMS silently during SILENT Quiet Hours`() =
        runTest {
            val quietStore = AppMetadataQuietHoursPreferencesStore(db.appMetadataDao())
            quietStore.updateConfig(
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 22 * 60,
                    endMinutesOfDay = 7 * 60,
                    activeDays = DayOfWeek.entries.toSet(),
                    deliveryMode = QuietHoursDeliveryMode.SILENT,
                    allowOtpExceptions = false,
                    allowVipExceptions = false,
                ),
            )
            val overnightMillis = epochUtc(2026, 6, 2, 2, 0)
            val dispatcher = createDispatcher(nowMillis = overnightMillis, quietStore = quietStore)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/201"),
                sender = "+15550002222",
                body = "Late night hello",
                subId = 1,
                threadId = 20L,
            )

            val posted = nonSummaryNotifications(manager)
            assertEquals(1, posted.size)
            assertEquals(Notification.GROUP_ALERT_SUMMARY, posted.first().groupAlertBehavior)
            assertNull(posted.first().sound)
        }

    @Test
    fun `Vault privacy takes precedence over Quiet Hours VIP and OTP exceptions`() =
        runTest {
            val quietStore = configureOvernightSuppressQuietHours()
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 77L, normalizedAddressKey = "+15557770000", lockedAtMillis = 1_000L),
            )
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:77",
                    alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                    isMuted = false,
                    bypassDnd = true,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            val dispatcher = createDispatcher(nowMillis = epochUtc(2026, 6, 2, 3, 0), quietStore = quietStore)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/301"),
                sender = "+15557770000",
                body = "Vault secret OTP 123456",
                subId = 1,
                threadId = 77L,
            )
            assertTrue(nonSummaryNotifications(manager).isEmpty())
        }

    @Test
    fun `Whole-App Lock redacts OTP previews even when Quiet Hours OTP exception allows delivery`() =
        runTest {
            val quietStore = configureOvernightSuppressQuietHours()
            val authManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val dispatcher =
                createDispatcher(
                    nowMillis = epochUtc(2026, 6, 2, 3, 0),
                    quietStore = quietStore,
                    vaultAuthSessionManager = authManager,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/302"),
                sender = "AD-BANK-S",
                body = "Your secret OTP is 654321",
                subId = 1,
                threadId = 78L,
            )
            val posted = nonSummaryNotifications(manager)
            assertEquals(1, posted.size)
            val text =
                posted
                    .first()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse("Locked preview must not contain OTP code", text.contains("654321"))
        }

    private suspend fun configureOvernightSuppressQuietHours(): AppMetadataQuietHoursPreferencesStore =
        AppMetadataQuietHoursPreferencesStore(db.appMetadataDao()).apply {
            updateConfig(
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 22 * 60,
                    endMinutesOfDay = 7 * 60,
                    activeDays = DayOfWeek.entries.toSet(),
                    deliveryMode = QuietHoursDeliveryMode.SUPPRESS,
                    allowOtpExceptions = true,
                    allowVipExceptions = true,
                ),
            )
        }

    @Test
    fun `timed mute suppresses while active and auto-expires cleaning DB and triage state`() =
        runTest {
            val baseTime = 1_800_000_000_000L
            val muteUntil = baseTime + 3_600_000L
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:55",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = muteUntil,
                    updatedAtEpochMillis = baseTime,
                ),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:55",
                    isMuted = true,
                    updatedAtMillis = baseTime,
                ),
            )

            var currentNow = baseTime + 1_000L
            val filter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    appMetadataDao = db.appMetadataDao(),
                    clockMillis = { currentNow },
                )

            // Active timed mute suppresses both single and batched checks.
            assertFalse(filter.shouldPostIncomingNotification(threadId = 55L, senderAddress = "+15551230000"))
            assertEquals(
                listOf(false),
                filter.evaluateIncomingNotifications(
                    listOf(IncomingNotificationCandidate(threadId = 55L, senderAddress = "+15551230000")),
                ),
            )

            // Advance past expiry -> notification allowed and stale muted flags cleaned up.
            currentNow = muteUntil + 1_000L
            assertTrue(filter.shouldPostIncomingNotification(threadId = 55L, senderAddress = "+15551230000"))

            val cleanedPref = db.conversationNotificationPreferenceDao().getByThreadKey("thread:55")!!
            assertFalse(cleanedPref.isMuted)
            assertNull(cleanedPref.mutedUntilEpochMillis)
            assertEquals(ConversationAlertLevel.DEFAULT.name, cleanedPref.alertLevel)
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:55")!!.isMuted)
        }

    private fun createDispatcher(
        nowMillis: Long,
        quietStore: QuietHoursPreferencesStore,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ): AndroidSmsNotificationDispatcher {
        val filter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                appMetadataDao = db.appMetadataDao(),
                clockMillis = { nowMillis },
            )
        val routingStores =
            NotificationRoutingStores(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            )
        return AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = filter,
            vaultAuthSessionManager = vaultAuthSessionManager,
            routingStores = routingStores,
            previewPreferencesStore = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao()),
            clockMillis = { nowMillis },
            quietHoursPreferencesStore = quietStore,
            zoneIdProvider = { utc },
        )
    }

    private fun nonSummaryNotifications(manager: NotificationManager): List<Notification> =
        shadowOf(manager).allNotifications.filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
}
