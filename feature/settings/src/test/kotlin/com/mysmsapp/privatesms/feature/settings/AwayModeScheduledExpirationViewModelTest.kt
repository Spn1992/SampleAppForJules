package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeExpirationScheduler
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwayModeScheduledExpirationViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var originalTimeZone: TimeZone

    @Before
    fun setUp() {
        originalTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun `SettingsViewModel syncs status notification and expiration across schedule rule upsert toggle and delete`() =
        runTest(testDispatcher) {
            val utc = ZoneId.of("UTC")
            val awayStore = AwayModePreferencesStore(appMetadataDao = InMemoryAppMetadataDao(), isUserUnlocked = { true })
            val statusNotifier = RecordingStatusNotifier()
            val expirationScheduler = RecordingExpirationScheduler()
            val mondayAt0830 = ZonedDateTime.of(2026, 6, 1, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt0900 = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt1000 = ZonedDateTime.of(2026, 6, 1, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
            awayStore.setCarrierCostAcknowledged(true, nowMillis = mondayAt0830)

            val viewModel =
                createSettingsViewModel(
                    awayModePreferencesStore = awayStore,
                    awayModeStatusNotifier = statusNotifier,
                    awayModeExpirationScheduler = expirationScheduler,
                    awayModeClockMillis = { mondayAt0830 },
                )
            advanceUntilIdle()

            val rule =
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Morning Commute",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                )

            viewModel.onUpsertAwayModeScheduleRule(rule)
            advanceUntilIdle()
            assertNotNull(statusNotifier.lastShown)
            assertEquals(mondayAt0900, expirationScheduler.scheduledExpiries.lastOrNull())

            viewModel.onUpsertAwayModeScheduleRule(rule.copy(endMinutesOfDay = 10 * 60))
            advanceUntilIdle()
            assertEquals(mondayAt1000, expirationScheduler.scheduledExpiries.lastOrNull())

            val notifCancelsBeforeDisable = statusNotifier.cancelCount
            val expiryCancelsBeforeDisable = expirationScheduler.cancelCount
            viewModel.onToggleAwayModeScheduleRuleEnabled(rule.id, enabled = false)
            advanceUntilIdle()
            assertTrue(statusNotifier.cancelCount > notifCancelsBeforeDisable)
            assertTrue(expirationScheduler.cancelCount > expiryCancelsBeforeDisable)

            viewModel.onToggleAwayModeScheduleRuleEnabled(rule.id, enabled = true)
            advanceUntilIdle()
            assertEquals(mondayAt1000, expirationScheduler.scheduledExpiries.lastOrNull())

            val notifCancelsBeforeDelete = statusNotifier.cancelCount
            val expiryCancelsBeforeDelete = expirationScheduler.cancelCount
            viewModel.onDeleteAwayModeScheduleRule(rule.id)
            advanceUntilIdle()
            assertTrue(statusNotifier.cancelCount > notifCancelsBeforeDelete)
            assertTrue(expirationScheduler.cancelCount > expiryCancelsBeforeDelete)
        }

    private fun createSettingsViewModel(
        awayModePreferencesStore: AwayModePreferencesStore,
        awayModeStatusNotifier: AwayModeStatusNotifier,
        awayModeExpirationScheduler: AwayModeExpirationScheduler,
        awayModeClockMillis: () -> Long,
    ): SettingsViewModel {
        val fakeSmsRoleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms.offline"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
            }
        val fakeOnboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val fakeTelephonyGuard =
            TelephonyAccessGuard(
                onboardingStateStore = fakeOnboardingStore,
                smsRoleController = fakeSmsRoleController,
            )
        val fakeInboxCounter =
            object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int = 0
            }
        val fakeInstallSourceDetector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = fakeInstallSourceDetector,
            smsRoleController = fakeSmsRoleController,
            backgroundInboxSorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = fakeOnboardingStore,
                    smsRoleController = fakeSmsRoleController,
                    accessGuard = fakeTelephonyGuard,
                    inboxCounter = fakeInboxCounter,
                    ioDispatcher = testDispatcher,
                ),
            activeSimProvider = EmptyActiveSimProvider,
            awayModePreferencesStore = awayModePreferencesStore,
            awayModeStatusNotifier = awayModeStatusNotifier,
            awayModeExpirationScheduler = awayModeExpirationScheduler,
            awayModeClockMillis = awayModeClockMillis,
            ioDispatcher = testDispatcher,
        )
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

    private class RecordingStatusNotifier : AwayModeStatusNotifier {
        var lastShown: AwayModeSettings? = null
        var cancelCount: Int = 0

        override fun showOrUpdate(
            settings: AwayModeSettings,
            nowEpochMillis: Long,
        ) {
            if (settings.resolveActiveActivation(nowEpochMillis) == null) {
                cancel()
            } else {
                lastShown = settings
            }
        }

        override fun cancel() {
            cancelCount += 1
        }
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun upsert(entry: AppMetadataEntity) {
            state.value = state.value + (entry.metadataKey to entry)
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = keys.mapNotNull { state.value[it] }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = state.map { map -> keys.mapNotNull { map[it] } }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }
}
