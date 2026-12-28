@file:Suppress("LongMethod", "LongParameterList")

package com.mysmsapp.privatesms.core.telephony.autoreply

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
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
import org.robolectric.annotation.Config
import java.io.File
import java.time.DayOfWeek
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AwayModePreferencesCacheAndPrivacyHandoffTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "away_mode_cache_test_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `ten consecutive disabled inbound SMS messages after warm-up perform zero getByKeys and zero parseSettings calls`() =
        runTest {
            val countingDao = CountingAppMetadataDao(database.appMetadataDao())
            val parseCalls = AtomicInteger(0)
            val store =
                AwayModePreferencesStore(
                    appMetadataDao = countingDao,
                    isUserUnlocked = { true },
                    settingsParser = { values ->
                        parseCalls.incrementAndGet()
                        AwayModePreferencesStore.parseSettings(values)
                    },
                )
            try {
                val evaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { _, _, subId, _ ->
                            OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                        },
                        clockMillis = { 1_750_000_000_000L },
                    )

                // Warm-up load populates the in-memory cache once.
                val warmUpOutcome =
                    evaluator.evaluateAndReplyIfEligible(
                        AwayModeInboundCandidate(
                            senderAddress = "+14155550100",
                            body = "Warm up message",
                            subId = 1,
                            threadId = 1L,
                            receivedAtEpochMs = 1_750_000_000_000L,
                            isSavedContact = true,
                        ),
                    )
                assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DISABLED), warmUpOutcome)
                assertEquals(1, countingDao.getByKeysCount.get())
                assertEquals(1, parseCalls.get())

                // Reset counters and send 10 consecutive inbound SMS messages with Away Mode disabled.
                countingDao.getByKeysCount.set(0)
                parseCalls.set(0)
                repeat(10) { index ->
                    val outcome =
                        evaluator.evaluateAndReplyIfEligible(
                            AwayModeInboundCandidate(
                                senderAddress = "+141555501${10 + index}",
                                body = "Hello #$index",
                                subId = 1,
                                threadId = 10L + index,
                                receivedAtEpochMs = 1_750_000_001_000L + index,
                                isSavedContact = true,
                            ),
                        )
                    assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DISABLED), outcome)
                }

                assertEquals(0, countingDao.getByKeysCount.get())
                assertEquals(0, parseCalls.get())
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `every AwayModePreferencesStore mutator invalidates cache immediately for subsequent loadSettings`() =
        runTest {
            val now = 1_750_000_000_000L
            val store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
            try {
                assertFalse(store.loadSettings().isEnabled)

                store.setEnabled(true, nowMillis = now)
                assertTrue(store.loadSettings().isEnabled)

                store.setExpiresAtEpochMillis(now + 3_600_000L, nowMillis = now)
                assertEquals(now + 3_600_000L, store.loadSettings().expiresAtEpochMillis)

                store.deactivateAwayMode(nowMillis = now)
                val deactivated = store.loadSettings()
                assertFalse(deactivated.isEnabled)
                assertNull(deactivated.expiresAtEpochMillis)

                val rule =
                    AwayModeScheduleRule(
                        id = "night",
                        label = "Night",
                        enabled = true,
                        activeDays = setOf(DayOfWeek.MONDAY),
                        startMinutesOfDay = 22 * 60,
                        endMinutesOfDay = 7 * 60,
                        preset = AwayModePreset.MEETING,
                    )
                store.setScheduleRules(listOf(rule), nowMillis = now)
                assertEquals(1, store.loadSettings().scheduleRules.size)

                store.setSchedulePausedUntilEpochMillis(now + 600_000L, nowMillis = now)
                assertEquals(now + 600_000L, store.loadSettings().schedulePausedUntilEpochMillis)

                store.setActivePreset(AwayModePreset.VACATION, nowMillis = now)
                assertEquals(AwayModePreset.VACATION, store.loadSettings().activePreset)

                store.setPresetMessage(AwayModePreset.VACATION, "Out on vacation", nowMillis = now)
                assertEquals("Out on vacation", store.loadSettings().messageForPreset(AwayModePreset.VACATION))

                store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)
                assertEquals(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, store.loadSettings().audienceScope)

                store.setDoNotReplyExclusions(listOf("+14155550199"), nowMillis = now)
                assertEquals(listOf("+14155550199"), store.loadSettings().doNotReplyExclusions)

                store.setCooldownMinutes(60, nowMillis = now)
                assertEquals(60, store.loadSettings().cooldownMinutes)

                store.setPauseWhileRoaming(false, nowMillis = now)
                assertFalse(store.loadSettings().pauseWhileRoaming)

                store.setCarrierCostAcknowledged(true, nowMillis = now)
                assertTrue(store.loadSettings().carrierCostAcknowledged)

                store.setSimEnabled(subscriptionId = 2, enabled = false, nowMillis = now)
                assertEquals(setOf(2), store.loadSettings().disabledSubscriptionIds)
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `external AppMetadataDao write such as backup restore refreshes cached settings via Room observer`() =
        runTest {
            val countingDao = CountingAppMetadataDao(database.appMetadataDao())
            val store = AwayModePreferencesStore(appMetadataDao = countingDao, isUserUnlocked = { true })
            try {
                // Warm up cache with Away Mode disabled.
                assertFalse(store.loadSettings().isEnabled)
                assertEquals(1, countingDao.getByKeysCount.get())

                // Simulate backup restore writing directly to AppMetadataDao.
                database.appMetadataDao().upsertValue(
                    key = AwayModeMetadataKeys.KEY_ENABLED,
                    value = "true",
                    nowMillis = 1_750_000_010_000L,
                )

                // Wait for the Room observer on Dispatchers.IO to refresh the cache.
                var refreshed = false
                repeat(50) {
                    if (store.loadSettings().isEnabled) {
                        refreshed = true
                        return@repeat
                    }
                    delay(20L)
                }
                assertTrue("Expected Room observer to refresh cached AwayModeSettings after direct DAO write", refreshed)
                assertEquals(1, countingDao.getByKeysCount.get())
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `Direct Boot locked state returns defaults and never populates or serves cached settings`() =
        runTest {
            val countingDao = CountingAppMetadataDao(database.appMetadataDao())
            val unlocked = AtomicBoolean(false)
            val store = AwayModePreferencesStore(appMetadataDao = countingDao, isUserUnlocked = { unlocked.get() })
            try {
                database.appMetadataDao().upsertValue(
                    key = AwayModeMetadataKeys.KEY_ENABLED,
                    value = "true",
                    nowMillis = 1_750_000_000_000L,
                )

                // While locked: fail closed without querying DB or populating cache.
                assertEquals(AwayModeSettings(), store.loadSettings())
                assertEquals(0, countingDao.getByKeysCount.get())

                // Once unlocked: loads real settings and caches them.
                unlocked.set(true)
                assertTrue(store.loadSettings().isEnabled)
                assertEquals(1, countingDao.getByKeysCount.get())

                // If locked again: never serves cached settings.
                unlocked.set(false)
                assertEquals(AwayModeSettings(), store.loadSettings())
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `observer error clears cache and cancels observer so subsequent loadSettings falls back to getByKeys`() =
        runTest {
            val failObserver = AtomicBoolean(true)
            val countingDao =
                CountingAppMetadataDao(
                    delegate = database.appMetadataDao(),
                    observeOverride = { keys ->
                        if (failObserver.get()) {
                            flow { throw IllegalStateException("Simulated Room observer failure") }
                        } else {
                            database.appMetadataDao().observeByKeys(keys)
                        }
                    },
                )
            val store = AwayModePreferencesStore(appMetadataDao = countingDao, isUserUnlocked = { true })
            try {
                assertFalse(store.loadSettings().isEnabled)
                assertEquals(1, countingDao.getByKeysCount.get())

                // Write directly to DB after the failing observer clears the cache.
                database.appMetadataDao().upsertValue(
                    key = AwayModeMetadataKeys.KEY_ENABLED,
                    value = "true",
                    nowMillis = 1_750_000_020_000L,
                )

                // Wait briefly for the IO observer failure to clear the cache, then verify fallback to getByKeys.
                var sawFallbackReload = false
                repeat(50) {
                    if (store.loadSettings().isEnabled) {
                        sawFallbackReload = true
                        return@repeat
                    }
                    delay(20L)
                }
                assertTrue("Expected loadSettings to fall back to getByKeys after observer error", sawFallbackReload)
                assertTrue(countingDao.getByKeysCount.get() >= 2)
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `coordinator with MessageNotificationPrivacyFilter skips redundant vault and blocklist queries in evaluator`() =
        runTest {
            val now = 1_750_000_000_000L
            val store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
            try {
                store.setEnabled(true, nowMillis = now)
                store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)

                val evaluatorVaultDao = CountingVaultTrashDao(database.vaultTrashDao())
                val evaluatorBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao())
                val repliesSent = mutableListOf<String>()
                val evaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { recipient, _, subId, _ ->
                            repliesSent += recipient
                            OutboundSmsResult.Sent(
                                messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, 1L)),
                                resolvedSubId = subId,
                            )
                        },
                        blockRuleMatcher = BlockRuleMatcher(evaluatorBlockRuleDao, database.trustedSenderDao()),
                        vaultTrashDao = evaluatorVaultDao,
                        clockMillis = { now },
                    )
                val privacyFilter =
                    MessageNotificationPrivacyFilter(
                        dao = database.vaultTrashDao(),
                        threadTriageStateDao = database.threadTriageStateDao(),
                        blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                    )
                assertTrue(privacyFilter.checksBlockRules)

                val coordinator =
                    InboundMessagePostPersistenceCoordinator(
                        context = null,
                        notificationDispatcher = NoOpNotificationDispatcher,
                        backgroundInboxSorter = NoOpInboxSorter,
                        notificationPrivacyFilter = privacyFilter,
                        awayModeAutoReplyEvaluator = evaluator,
                        isUserUnlocked = { true },
                    )

                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 101L),
                        sender = "+14155550199",
                        body = "Are you available?",
                        subId = 1,
                        threadId = 42L,
                        receivedAtEpochMs = now,
                    ),
                )

                assertEquals(listOf("+14155550199"), repliesSent)
                assertEquals(0, evaluatorVaultDao.vaultCheckCount.get())
                assertEquals(0, evaluatorBlockRuleDao.getAllRulesCount.get())
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `coordinator keeps evaluator checks enabled when predicate overrides filter or checksBlockRules is false`() =
        runTest {
            val now = 1_750_000_000_000L
            val store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
            try {
                store.setEnabled(true, nowMillis = now)
                store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)

                // Case 1: notificationAllowPredicate overrides MessageNotificationPrivacyFilter -> both checks run.
                val predicateVaultDao = CountingVaultTrashDao(database.vaultTrashDao())
                val predicateBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao())
                val predicateEvaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { _, _, subId, _ ->
                            OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                        },
                        blockRuleMatcher = BlockRuleMatcher(predicateBlockRuleDao, database.trustedSenderDao()),
                        vaultTrashDao = predicateVaultDao,
                        clockMillis = { now },
                    )
                val predicateCoordinator =
                    InboundMessagePostPersistenceCoordinator(
                        context = null,
                        notificationDispatcher = NoOpNotificationDispatcher,
                        backgroundInboxSorter = NoOpInboxSorter,
                        notificationAllowPredicate = { _, _, _ -> true },
                        awayModeAutoReplyEvaluator = predicateEvaluator,
                        isUserUnlocked = { true },
                    )
                predicateCoordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 201L),
                        sender = "+14155550201",
                        body = "Hello via predicate",
                        subId = 1,
                        threadId = 51L,
                        receivedAtEpochMs = now,
                    ),
                )
                assertEquals(1, predicateVaultDao.vaultCheckCount.get())
                assertEquals(1, predicateBlockRuleDao.getAllRulesCount.get())

                // Case 2: filter without BlockRuleMatcher (checksBlockRules == false) -> vault skipped, blocklist runs.
                val vaultOnlyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
                assertFalse(vaultOnlyFilter.checksBlockRules)
                val partialVaultDao = CountingVaultTrashDao(database.vaultTrashDao())
                val partialBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao())
                val partialEvaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { _, _, subId, _ ->
                            OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                        },
                        blockRuleMatcher = BlockRuleMatcher(partialBlockRuleDao, database.trustedSenderDao()),
                        vaultTrashDao = partialVaultDao,
                        clockMillis = { now },
                    )
                val partialCoordinator =
                    InboundMessagePostPersistenceCoordinator(
                        context = null,
                        notificationDispatcher = NoOpNotificationDispatcher,
                        backgroundInboxSorter = NoOpInboxSorter,
                        notificationPrivacyFilter = vaultOnlyFilter,
                        awayModeAutoReplyEvaluator = partialEvaluator,
                        isUserUnlocked = { true },
                    )
                partialCoordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 202L),
                        sender = "+14155550202",
                        body = "Hello via vault-only filter",
                        subId = 1,
                        threadId = 52L,
                        receivedAtEpochMs = now,
                    ),
                )
                assertEquals(0, partialVaultDao.vaultCheckCount.get())
                assertEquals(1, partialBlockRuleDao.getAllRulesCount.get())
            } finally {
                store.clearSettingsCache()
            }
        }

    @Test
    fun `direct evaluateAndReplyIfEligible with default candidate flags queries vault and blocklist and fails closed on errors`() =
        runTest {
            val now = 1_750_000_000_000L
            val store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
            try {
                store.setEnabled(true, nowMillis = now)
                store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)

                val countingVaultDao = CountingVaultTrashDao(database.vaultTrashDao())
                val countingBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao())
                val evaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { _, _, subId, _ ->
                            OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                        },
                        blockRuleMatcher = BlockRuleMatcher(countingBlockRuleDao, database.trustedSenderDao()),
                        vaultTrashDao = countingVaultDao,
                        clockMillis = { now },
                    )
                val defaultCandidate =
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550300",
                        body = "Direct call",
                        subId = 1,
                        threadId = 60L,
                        receivedAtEpochMs = now,
                    )
                assertFalse(defaultCandidate.vaultPreVerified)
                assertFalse(defaultCandidate.blocklistPreVerified)

                val okOutcome = evaluator.evaluateAndReplyIfEligible(defaultCandidate)
                assertTrue(okOutcome is AwayModeEvaluationOutcome.Replied)
                assertEquals(1, countingVaultDao.vaultCheckCount.get())
                assertEquals(1, countingBlockRuleDao.getAllRulesCount.get())

                // Vault DAO failure fails closed as VAULTED_THREAD.
                val failingVaultEvaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { _, _, subId, _ ->
                            OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                        },
                        vaultTrashDao =
                            CountingVaultTrashDao(database.vaultTrashDao(), throwOnVaultCheck = true),
                        clockMillis = { now },
                    )
                val vaultErrorOutcome =
                    failingVaultEvaluator.evaluateAndReplyIfEligible(
                        defaultCandidate.copy(senderAddress = "+14155550301"),
                    )
                assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD), vaultErrorOutcome)

                // BlockRuleMatcher failure fails closed as BLOCKED_SENDER.
                val failingBlockEvaluator =
                    AwayModeAutoReplyEvaluator(
                        preferencesStore = store,
                        sendOutboundSms = { _, _, subId, _ ->
                            OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                        },
                        blockRuleMatcher =
                            BlockRuleMatcher(
                                CountingBlockRuleDao(database.blockRuleDao(), throwOnGetAllRules = true),
                                database.trustedSenderDao(),
                            ),
                        vaultTrashDao = database.vaultTrashDao(),
                        clockMillis = { now },
                    )
                val blockErrorOutcome =
                    failingBlockEvaluator.evaluateAndReplyIfEligible(
                        defaultCandidate.copy(senderAddress = "+14155550302"),
                    )
                assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.BLOCKED_SENDER), blockErrorOutcome)
            } finally {
                store.clearSettingsCache()
            }
        }

    private class CountingAppMetadataDao(
        private val delegate: AppMetadataDao,
        private val observeOverride: ((List<String>) -> Flow<List<AppMetadataEntity>>)? = null,
    ) : AppMetadataDao by delegate {
        val getByKeysCount = AtomicInteger(0)

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
            getByKeysCount.incrementAndGet()
            return delegate.getByKeys(keys)
        }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> =
            observeOverride?.invoke(keys) ?: delegate.observeByKeys(keys)
    }

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
        private val throwOnVaultCheck: Boolean = false,
    ) : VaultTrashDao by delegate {
        val vaultCheckCount = AtomicInteger(0)

        override suspend fun isThreadOrNormalizedAddressVaulted(
            threadId: Long?,
            normalizedAddressKey: String?,
        ): Boolean {
            vaultCheckCount.incrementAndGet()
            if (throwOnVaultCheck) {
                throw IllegalStateException("Simulated vault DAO error")
            }
            return delegate.isThreadOrNormalizedAddressVaulted(threadId, normalizedAddressKey)
        }
    }

    private class CountingBlockRuleDao(
        private val delegate: BlockRuleDao,
        private val throwOnGetAllRules: Boolean = false,
    ) : BlockRuleDao by delegate {
        val getAllRulesCount = AtomicInteger(0)

        override suspend fun getAllRules(): List<BlockRuleEntity> {
            getAllRulesCount.incrementAndGet()
            if (throwOnGetAllRules) {
                throw IllegalStateException("Simulated block rule DAO error")
            }
            return delegate.getAllRules()
        }
    }

    private object NoOpNotificationDispatcher : SmsNotificationDispatcher {
        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private object NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }
}
