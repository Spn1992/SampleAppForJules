@file:Suppress("LongMethod", "LongParameterList")

package com.mysmsapp.privatesms.core.telephony.autoreply

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AwayModeSchedulesAndReplyLogTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: AwayModePreferencesStore
    private lateinit var statusNotifier: RecordingNotifier
    private lateinit var expirationScheduler: RecordingExpirationScheduler
    private val sentBodies = mutableListOf<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "away_mode_schedules_test_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
        statusNotifier = RecordingNotifier()
        expirationScheduler = RecordingExpirationScheduler()
        sentBodies.clear()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `midnight rollover matches evening segment and next-morning rollover segment only for active days`() {
        val utc = ZoneId.of("UTC")
        val overnightRule =
            AwayModeScheduleRule(
                id = "overnight",
                label = "Overnight",
                enabled = true,
                activeDays = setOf(DayOfWeek.FRIDAY),
                startMinutesOfDay = 22 * 60,
                endMinutesOfDay = 7 * 60,
                preset = AwayModePreset.VACATION,
            )

        // Friday 21:59 UTC -> inactive
        val friBefore = ZonedDateTime.of(2026, 5, 15, 21, 59, 0, 0, utc).toInstant().toEpochMilli()
        assertFalse(overnightRule.isActiveAt(friBefore, utc))

        // Friday 22:30 UTC -> active, ends Saturday 07:00 UTC
        val friEvening = ZonedDateTime.of(2026, 5, 15, 22, 30, 0, 0, utc).toInstant().toEpochMilli()
        val satEnd = ZonedDateTime.of(2026, 5, 16, 7, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertTrue(overnightRule.isActiveAt(friEvening, utc))
        assertEquals(satEnd, overnightRule.currentWindowEndEpochMillis(friEvening, utc))

        // Saturday 02:15 UTC -> active via Friday rollover, ends Saturday 07:00 UTC
        val satMorning = ZonedDateTime.of(2026, 5, 16, 2, 15, 0, 0, utc).toInstant().toEpochMilli()
        assertTrue(overnightRule.isActiveAt(satMorning, utc))
        assertEquals(satEnd, overnightRule.currentWindowEndEpochMillis(satMorning, utc))

        // Saturday 07:00 UTC -> exact end boundary is inactive
        assertFalse(overnightRule.isActiveAt(satEnd, utc))

        // Saturday 23:00 UTC -> Saturday not in activeDays, inactive
        val satEvening = ZonedDateTime.of(2026, 5, 16, 23, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertFalse(overnightRule.isActiveAt(satEvening, utc))
    }

    @Test
    fun `overlapping schedule rules pick first matching rule in display order and manual mode takes precedence`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayNine = ZonedDateTime.of(2026, 5, 18, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val commuteRule =
                AwayModeScheduleRule(
                    id = "rule-1",
                    label = "Morning commute",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 10 * 60,
                    preset = AwayModePreset.DRIVING,
                )
            val standupRule =
                AwayModeScheduleRule(
                    id = "rule-2",
                    label = "Team standup",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60 + 30,
                    endMinutesOfDay = 9 * 60 + 30,
                    preset = AwayModePreset.MEETING,
                )
            store.setScheduleRules(listOf(commuteRule, standupRule), nowMillis = mondayNine)
            store.setEnabled(false, nowMillis = mondayNine)

            val evaluator = createEvaluator(clockMillis = { mondayNine }, zoneIdProvider = { utc })

            // Manual mode is OFF -> first matching rule (commuteRule / DRIVING) wins
            val scheduledOutcome =
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550101", mondayNine))
            assertTrue(scheduledOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(AwayModePreset.DRIVING.defaultReplyText, sentBodies.last())
            val logAfterScheduled = store.loadReplyLog()
            assertEquals(1, logAfterScheduled.size)
            assertEquals(AwayModePreset.DRIVING, logAfterScheduled.first().preset)
            assertEquals("Morning commute", logAfterScheduled.first().ruleLabel)
            assertEquals(AwayModeReplyDeliveryOutcome.SENT, logAfterScheduled.first().outcome)

            // Disable first rule -> second overlapping rule (standupRule / MEETING) wins
            store.setScheduleRuleEnabled("rule-1", enabled = false, nowMillis = mondayNine)
            val secondRuleOutcome =
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550102", mondayNine))
            assertTrue(secondRuleOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(AwayModePreset.MEETING.defaultReplyText, sentBodies.last())
            assertEquals("Team standup", store.loadReplyLog().first().ruleLabel)

            // Enable manual mode with VACATION preset -> manual mode takes precedence over active schedule
            store.setActivePreset(AwayModePreset.VACATION, nowMillis = mondayNine)
            store.setEnabled(true, nowMillis = mondayNine)
            val manualOutcome =
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550103", mondayNine))
            assertTrue(manualOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(AwayModePreset.VACATION.defaultReplyText, sentBodies.last())
            assertEquals(AwayModePreset.VACATION, store.loadReplyLog().first().preset)
            assertNull(store.loadReplyLog().first().ruleLabel)
        }

    @Test
    fun `schedule evaluation handles DST spring-forward and fall-back transitions accurately`() {
        val nyZone = ZoneId.of("America/New_York")
        val overnightRule =
            AwayModeScheduleRule(
                id = "dst-overnight",
                label = "Night",
                enabled = true,
                activeDays = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
                startMinutesOfDay = 23 * 60,
                endMinutesOfDay = 7 * 60,
                preset = AwayModePreset.MEETING,
            )

        // Spring forward in America/New_York: 2026-03-08 02:00 jumps to 03:00 (EDT)
        val springSatNight = ZonedDateTime.of(2026, 3, 7, 23, 30, 0, 0, nyZone).toInstant().toEpochMilli()
        val expectedSpringEnd = ZonedDateTime.of(2026, 3, 8, 7, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        assertTrue(overnightRule.isActiveAt(springSatNight, nyZone))
        assertEquals(expectedSpringEnd, overnightRule.currentWindowEndEpochMillis(springSatNight, nyZone))

        // Fall back in America/New_York: 2026-11-01 01:00..02:00 occurs twice
        val fallBackOverlapRule =
            AwayModeScheduleRule(
                id = "dst-fallback",
                label = "Late",
                enabled = true,
                activeDays = setOf(DayOfWeek.SUNDAY),
                startMinutesOfDay = 0,
                endMinutesOfDay = 90, // 01:30
                preset = AwayModePreset.DRIVING,
            )
        val secondPass115 =
            ZonedDateTime
                .of(2026, 11, 1, 1, 15, 0, 0, nyZone)
                .withLaterOffsetAtOverlap()
                .toInstant()
                .toEpochMilli()
        val expectedSecondPassEnd =
            ZonedDateTime
                .of(2026, 11, 1, 1, 30, 0, 0, nyZone)
                .withLaterOffsetAtOverlap()
                .toInstant()
                .toEpochMilli()
        assertTrue(fallBackOverlapRule.isActiveAt(secondPass115, nyZone))
        assertEquals(expectedSecondPassEnd, fallBackOverlapRule.currentWindowEndEpochMillis(secondPass115, nyZone))
    }

    @Test
    fun `pausing current scheduled window suppresses rest of window and resumes next occurrence without disabling rule`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayNine = ZonedDateTime.of(2026, 5, 18, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val mondayNineThirty = ZonedDateTime.of(2026, 5, 18, 9, 30, 0, 0, utc).toInstant().toEpochMilli()
            val tuesdayNine = ZonedDateTime.of(2026, 5, 19, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val mondayTen = ZonedDateTime.of(2026, 5, 18, 10, 0, 0, 0, utc).toInstant().toEpochMilli()

            val rule =
                AwayModeScheduleRule(
                    id = "weekday-commute",
                    label = "Commute",
                    enabled = true,
                    activeDays = AwayModeScheduleRule.WEEKDAYS,
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 10 * 60,
                    preset = AwayModePreset.DRIVING,
                )
            store.setScheduleRules(listOf(rule), nowMillis = mondayNine)

            var now = mondayNine
            val evaluator = createEvaluator(clockMillis = { now }, zoneIdProvider = { utc })

            // Tap Turn Off during Monday's window
            store.pauseCurrentScheduledWindowOrDeactivate(nowMillis = mondayNine, zoneId = utc)
            val afterPause = store.loadSettings()
            assertEquals(mondayTen, afterPause.schedulePausedUntilEpochMillis)
            assertTrue("Recurring rule must remain enabled after Turn Off pause", afterPause.scheduleRules.single().enabled)

            // 09:30 Monday -> skipped because window is paused, nothing logged
            now = mondayNineThirty
            val pausedOutcome =
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550111", now))
            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SCHEDULE_PAUSED), pausedOutcome)
            assertTrue(sentBodies.isEmpty())
            assertTrue(store.loadReplyLog().isEmpty())

            // Next day Tuesday 09:00 -> resumes normally!
            now = tuesdayNine
            val resumedOutcome =
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550111", now))
            assertTrue(resumedOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(1, sentBodies.size)
            assertEquals(1, store.loadReplyLog().size)
        }

    @Test
    fun `NotificationActionReceiver Turn Off pauses active scheduled window without deleting rule`() =
        runTest {
            val allDayRule =
                AwayModeScheduleRule(
                    id = "all-day",
                    label = "Always On Schedule",
                    enabled = true,
                    activeDays = DayOfWeek.entries.toSet(),
                    startMinutesOfDay = 0,
                    endMinutesOfDay = 0,
                    preset = AwayModePreset.MEETING,
                )
            store.setScheduleRules(listOf(allDayRule))

            val receiver =
                NotificationActionReceiver(
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(),
                    awayModePreferencesStoreOverride = store,
                    awayModeStatusNotifierOverride = statusNotifier,
                    userUnlockedOverride = { true },
                )
            receiver.onReceive(context, AwayModeStatusNotifier.buildTurnOffIntent(context))
            receiver.lastAsyncJob?.join()

            val updated = store.loadSettings()
            assertNotNull("Expected schedulePausedUntilEpochMillis to be set", updated.schedulePausedUntilEpochMillis)
            assertTrue("Expected recurring rule to remain enabled", updated.scheduleRules.single().enabled)
            assertTrue("Expected notification cancel to be invoked", statusNotifier.cancelCount > 0)
        }

    @Test
    fun `AndroidAwayModeStatusNotifier shows scheduled preset and end time and preserves VISIBILITY_PRIVATE when locked`() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val utc = ZoneId.of("UTC")
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

            val nowMs = ZonedDateTime.of(2026, 5, 18, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
            val expectedEndMs = ZonedDateTime.of(2026, 5, 18, 9, 45, 0, 0, utc).toInstant().toEpochMilli()
            val settings =
                AwayModeSettings(
                    isEnabled = false,
                    scheduleRules =
                        listOf(
                            AwayModeScheduleRule(
                                id = "commute",
                                label = "Morning Drive",
                                enabled = true,
                                activeDays = setOf(DayOfWeek.MONDAY),
                                startMinutesOfDay = 8 * 60,
                                endMinutesOfDay = 9 * 60 + 45,
                                preset = AwayModePreset.DRIVING,
                            ),
                        ),
                )

            val unlockedNotifier = AndroidAwayModeStatusNotifier(app, VaultAuthSessionManager())
            unlockedNotifier.showOrUpdate(settings = settings, nowEpochMillis = nowMs)
            val posted =
                Shadows
                    .shadowOf(notificationManager)
                    .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
            assertNotNull(posted)
            assertEquals(
                app.getString(R.string.away_mode_notification_title, app.getString(R.string.away_mode_preset_driving)),
                posted!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            val formattedEnd =
                Instant
                    .ofEpochMilli(expectedEndMs)
                    .atZone(utc)
                    .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.US))
            assertEquals(
                app.getString(R.string.away_mode_notification_body_scheduled_labeled, "Morning Drive", formattedEnd),
                posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertEquals(NotificationCompat.VISIBILITY_PUBLIC, posted.visibility)

            // When whole-app lock is active -> VISIBILITY_PRIVATE and no Turn Off action
            val lockedAuth =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val lockedNotifier = AndroidAwayModeStatusNotifier(app, lockedAuth)
            lockedNotifier.showOrUpdate(settings = settings, nowEpochMillis = nowMs)
            val lockedPosted =
                Shadows
                    .shadowOf(notificationManager)
                    .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
            assertNotNull(lockedPosted)
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, lockedPosted!!.visibility)
            assertTrue(lockedPosted.actions.isNullOrEmpty())
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun `reply log enforces 50-entry newest-first ring buffer eviction and clears immediately`() =
        runTest {
            val baseTime = 1_750_000_000_000L
            for (i in 1..55) {
                store.appendReplyLogEntry(
                    AwayModeReplyLogEntry(
                        sentAtEpochMillis = baseTime + i * 1_000L,
                        normalizedSender = "+1415555${i.toString().padStart(4, '0')}",
                        preset = AwayModePreset.DRIVING,
                        ruleLabel = "Commute",
                        subscriptionId = 1,
                        outcome = AwayModeReplyDeliveryOutcome.SENT,
                    ),
                )
            }

            val loaded = store.loadReplyLog()
            assertEquals(AwayModeSettings.MAX_REPLY_LOG_ENTRIES, loaded.size)
            assertEquals("+14155550055", loaded.first().normalizedSender)
            assertEquals("+14155550006", loaded.last().normalizedSender)
            assertEquals(loaded, store.observeReplyLog().first())

            store.clearReplyLog()
            assertTrue(store.loadReplyLog().isEmpty())
            assertTrue(store.observeReplyLog().first().isEmpty())
        }

    @Test
    fun `schedule rules are capped at 5 and round-trip cleanly through encrypted AppMetadataDao`() =
        runTest {
            val rules =
                (1..7).map { i ->
                    AwayModeScheduleRule(
                        id = "rule-$i",
                        label = "Rule $i",
                        enabled = i % 2 == 1,
                        activeDays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                        startMinutesOfDay = (8 + i) * 60,
                        endMinutesOfDay = (9 + i) * 60,
                        preset = AwayModePreset.entries[i % AwayModePreset.entries.size],
                    )
                }
            store.setScheduleRules(rules)
            val loaded = store.loadSettings().scheduleRules
            assertEquals(AwayModeSettings.MAX_SCHEDULE_RULES, loaded.size)
            assertEquals(listOf("rule-1", "rule-2", "rule-3", "rule-4", "rule-5"), loaded.map { it.id })
        }

    @Test
    fun `vaulted, OTP, spam, blocked, excluded, and Direct Boot locked states never reply or write log entries`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val now = ZonedDateTime.of(2026, 5, 18, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            store.setScheduleRules(
                listOf(
                    AwayModeScheduleRule(
                        id = "active",
                        label = "Work",
                        enabled = true,
                        activeDays = DayOfWeek.entries.toSet(),
                        startMinutesOfDay = 0,
                        endMinutesOfDay = 0,
                        preset = AwayModePreset.MEETING,
                    ),
                ),
                nowMillis = now,
            )
            store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)
            store.addDoNotReplyExclusion("+14155550904", nowMillis = now)
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 777L,
                    normalizedAddressKey = "+14155550901",
                    lockedAtMillis = now,
                ),
            )
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-blocked-1",
                    ruleType = "SENDER",
                    pattern = "+14155550903",
                    normalizedPattern = "+14155550903",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val evaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    sendOutboundSms = { _, body, subId, _ ->
                        sentBodies += body
                        OutboundSmsResult.Sent(
                            messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, 1L)),
                            resolvedSubId = subId,
                        )
                    },
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    vaultTrashDao = database.vaultTrashDao(),
                    clockMillis = { now },
                    zoneIdProvider = { utc },
                )

            // 1. Vaulted flag
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD),
                evaluator.evaluateAndReplyIfEligible(
                    savedContactCandidate("+14155550900", now).copy(isVaulted = true),
                ),
            )
            // 2. Vaulted in DB
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD),
                evaluator.evaluateAndReplyIfEligible(
                    savedContactCandidate("+14155550901", now).copy(threadId = 777L),
                ),
            )
            // 3. OTP message
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.OTP_MESSAGE),
                evaluator.evaluateAndReplyIfEligible(
                    savedContactCandidate("+14155550902", now).copy(body = "Your verification code is 482910"),
                ),
            )
            // 4. Spam / scam flagged
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SCAM_FLAGGED),
                evaluator.evaluateAndReplyIfEligible(
                    savedContactCandidate("+14155550905", now).copy(category = SmsCategory.SPAM),
                ),
            )
            // 5. Blocked sender
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.BLOCKED_SENDER),
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550903", now)),
            )
            // 6. Excluded sender
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.EXCLUDED_SENDER),
                evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550904", now)),
            )
            // 7. Direct Boot locked
            val lockedEvaluator =
                createEvaluator(
                    clockMillis = { now },
                    zoneIdProvider = { utc },
                    isUserUnlocked = { false },
                )
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DIRECT_BOOT_LOCKED),
                lockedEvaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550906", now)),
            )

            assertTrue("None of the excluded cases should send an SMS", sentBodies.isEmpty())
            assertTrue("None of the excluded cases should write reply log entries", store.loadReplyLog().isEmpty())
        }

    @Test
    fun `scheduled inbound auto-reply posts status notification and schedules expiration for window end`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayAt0830 = ZonedDateTime.of(2026, 5, 18, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt0945 = ZonedDateTime.of(2026, 5, 18, 9, 45, 0, 0, utc).toInstant().toEpochMilli()
            store.setScheduleRules(
                listOf(
                    AwayModeScheduleRule(
                        id = "commute",
                        label = "Morning Drive",
                        enabled = true,
                        activeDays = setOf(DayOfWeek.MONDAY),
                        startMinutesOfDay = 8 * 60,
                        endMinutesOfDay = 9 * 60 + 45,
                        preset = AwayModePreset.DRIVING,
                    ),
                ),
                nowMillis = mondayAt0830,
            )

            val evaluator = createEvaluator(clockMillis = { mondayAt0830 }, zoneIdProvider = { utc })
            val outcome = evaluator.evaluateAndReplyIfEligible(savedContactCandidate("+14155550155", mondayAt0830))

            assertTrue(outcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(1, statusNotifier.showCount)
            assertEquals(listOf(mondayAt0945), expirationScheduler.scheduledExpiries)
        }

    @Test
    fun `resolveStatus distinguishes manual active, scheduled active, schedule paused, schedules armed, and off`() {
        val utc = ZoneId.of("UTC")
        val mondayAt0830 = ZonedDateTime.of(2026, 5, 18, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
        val mondayAt0945 = ZonedDateTime.of(2026, 5, 18, 9, 45, 0, 0, utc).toInstant().toEpochMilli()
        val mondayAt1100 = ZonedDateTime.of(2026, 5, 18, 11, 0, 0, 0, utc).toInstant().toEpochMilli()

        val morningRule =
            AwayModeScheduleRule(
                id = "commute",
                label = "Morning Drive",
                enabled = true,
                activeDays = setOf(DayOfWeek.MONDAY),
                startMinutesOfDay = 8 * 60,
                endMinutesOfDay = 9 * 60 + 45,
                preset = AwayModePreset.DRIVING,
            )
        val disabledRule =
            AwayModeScheduleRule(
                id = "disabled",
                label = "Disabled Rule",
                enabled = false,
                activeDays = DayOfWeek.entries.toSet(),
                startMinutesOfDay = 0,
                endMinutesOfDay = 0,
                preset = AwayModePreset.MEETING,
            )

        // 1. Manual active takes precedence over an active recurring schedule
        val manualSettings =
            AwayModeSettings(
                isEnabled = true,
                activePreset = AwayModePreset.VACATION,
                expiresAtEpochMillis = mondayAt1100,
                scheduleRules = listOf(morningRule),
            )
        assertEquals(
            AwayModeStatus.ManualActive(preset = AwayModePreset.VACATION, expiresAtEpochMillis = mondayAt1100),
            manualSettings.resolveStatus(nowEpochMillis = mondayAt0830, zoneId = utc),
        )

        // 2. Scheduled active when manual is off (or expired) and inside rule window
        val scheduledSettings =
            AwayModeSettings(
                isEnabled = false,
                scheduleRules = listOf(morningRule, disabledRule),
            )
        assertEquals(
            AwayModeStatus.ScheduledActive(rule = morningRule, windowEndsAtEpochMillis = mondayAt0945),
            scheduledSettings.resolveStatus(nowEpochMillis = mondayAt0830, zoneId = utc),
        )
        val expiredManualWithActiveSchedule =
            manualSettings.copy(expiresAtEpochMillis = mondayAt0830)
        assertEquals(
            AwayModeStatus.ScheduledActive(rule = morningRule, windowEndsAtEpochMillis = mondayAt0945),
            expiredManualWithActiveSchedule.resolveStatus(nowEpochMillis = mondayAt0830, zoneId = utc),
        )

        // 3. Schedule paused when pausedUntil is in the future
        val pausedSettings =
            scheduledSettings.copy(schedulePausedUntilEpochMillis = mondayAt0945)
        assertEquals(
            AwayModeStatus.SchedulePaused(rule = morningRule, pausedUntilEpochMillis = mondayAt0945),
            pausedSettings.resolveStatus(nowEpochMillis = mondayAt0830, zoneId = utc),
        )

        // 4. Schedules armed when enabled rules exist outside their active window
        assertEquals(
            AwayModeStatus.SchedulesArmed(enabledCount = 1),
            scheduledSettings.resolveStatus(nowEpochMillis = mondayAt1100, zoneId = utc),
        )

        // 5. Off when manual is off and no rules are enabled (even if disabled rules exist)
        val offSettings =
            AwayModeSettings(
                isEnabled = false,
                scheduleRules = listOf(disabledRule),
                schedulePausedUntilEpochMillis = mondayAt0945,
            )
        assertEquals(
            AwayModeStatus.Off,
            offSettings.resolveStatus(nowEpochMillis = mondayAt0830, zoneId = utc),
        )
    }

    private fun createEvaluator(
        clockMillis: () -> Long,
        zoneIdProvider: () -> ZoneId,
        isUserUnlocked: () -> Boolean = { true },
    ): AwayModeAutoReplyEvaluator =
        AwayModeAutoReplyEvaluator(
            preferencesStore = store,
            statusNotifier = statusNotifier,
            expirationScheduler = expirationScheduler,
            sendOutboundSms = { _, body, subId, _ ->
                sentBodies += body
                OutboundSmsResult.Sent(
                    messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, 1L)),
                    resolvedSubId = subId,
                )
            },
            isUserUnlocked = isUserUnlocked,
            clockMillis = clockMillis,
            zoneIdProvider = zoneIdProvider,
        )

    private fun savedContactCandidate(
        sender: String,
        receivedAt: Long,
    ): AwayModeInboundCandidate =
        AwayModeInboundCandidate(
            senderAddress = sender,
            body = "Hey, are you free?",
            subId = 2,
            threadId = 42L,
            receivedAtEpochMs = receivedAt,
            isSavedContact = true,
        )

    private class RecordingNotifier : AwayModeStatusNotifier {
        var showCount: Int = 0
        var cancelCount: Int = 0

        override fun showOrUpdate(
            settings: AwayModeSettings,
            nowEpochMillis: Long,
        ) {
            showCount++
        }

        override fun cancel() {
            cancelCount++
        }
    }

    private class RecordingExpirationScheduler : AwayModeExpirationScheduler {
        val scheduledExpiries = mutableListOf<Long>()
        var cancelCount: Int = 0

        override fun scheduleExpiration(
            expiresAtEpochMillis: Long,
            nowEpochMillis: Long,
        ) {
            scheduledExpiries += expiresAtEpochMillis
        }

        override fun cancelExpiration() {
            cancelCount++
        }
    }
}
