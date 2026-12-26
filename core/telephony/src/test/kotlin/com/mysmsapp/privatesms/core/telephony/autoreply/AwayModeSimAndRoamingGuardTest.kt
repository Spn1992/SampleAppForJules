package com.mysmsapp.privatesms.core.telephony.autoreply

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.custody.CellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SystemCellularRoamingChecker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSubscriptionManager
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AwayModeSimAndRoamingGuardTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: AwayModePreferencesStore
    private val sentReplies = mutableListOf<RecordedReply>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "away_mode_sim_roaming_test_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
        sentReplies.clear()
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    }

    @After
    fun tearDown() {
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `isSimEnabled handles INVALID_SUBSCRIPTION_ID when all SIMs enabled vs specific SIMs disabled`() {
        val allEnabled = AwayModeSettings(disabledSubscriptionIds = emptySet())
        assertTrue(allEnabled.isSimEnabled(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertTrue(allEnabled.isSimEnabled(-5))
        assertTrue(allEnabled.isSimEnabled(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID))
        assertTrue(allEnabled.isSimEnabled(1))

        val sim2Disabled = AwayModeSettings(disabledSubscriptionIds = setOf(2))
        assertFalse(sim2Disabled.isSimEnabled(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertFalse(sim2Disabled.isSimEnabled(-5))
        assertFalse(sim2Disabled.isSimEnabled(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID))
        assertFalse(sim2Disabled.isSimEnabled(2))
        assertTrue(sim2Disabled.isSimEnabled(1))
    }

    @Test
    fun `isSimEnabled with fallback resolves effective target SIM and fails closed when unresolvable`() {
        val sim2Disabled = AwayModeSettings(disabledSubscriptionIds = setOf(2))
        assertFalse(
            sim2Disabled.isSimEnabled(
                subscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                fallbackSubscriptionId = 2,
            ),
        )
        assertTrue(
            sim2Disabled.isSimEnabled(
                subscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                fallbackSubscriptionId = 1,
            ),
        )
        assertFalse(
            sim2Disabled.isSimEnabled(
                subscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                fallbackSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            ),
        )
        assertFalse(
            sim2Disabled.isSimEnabled(
                subscriptionId = 2,
                fallbackSubscriptionId = 1,
            ),
        )
        assertEquals(
            2,
            AwayModeSettings.resolveEffectiveSubscriptionId(
                subscriptionId = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
                fallbackSubscriptionId = 2,
            ),
        )
        assertTrue(AwayModeSettings.isValidSubscriptionId(0))
        assertFalse(AwayModeSettings.isValidSubscriptionId(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertFalse(AwayModeSettings.isValidSubscriptionId(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID))
    }

    @Test
    fun `SystemCellularRoamingChecker resolves default SMS SIM via createForSubscriptionId on invalid subId`() {
        val defaultTm = context.getSystemService(TelephonyManager::class.java)!!
        shadowOf(defaultTm).setIsNetworkRoaming(false)

        val sim2Tm = Shadow.newInstanceOf(TelephonyManager::class.java)
        shadowOf(sim2Tm).setIsNetworkRoaming(true)
        shadowOf(defaultTm).setTelephonyManagerForSubscriptionId(2, sim2Tm)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(2)

        val checker = SystemCellularRoamingChecker(context)
        assertTrue(checker.isNetworkRoaming(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertTrue(checker.isNetworkRoaming(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID))

        // Flip: default manager is roaming (e.g. SIM 1), but default SMS SIM 2 is NOT roaming.
        shadowOf(defaultTm).setIsNetworkRoaming(true)
        shadowOf(sim2Tm).setIsNetworkRoaming(false)
        assertFalse(checker.isNetworkRoaming(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertFalse(checker.isNetworkRoaming(2))
    }

    @Test
    fun `SystemCellularRoamingChecker handles dual-SIM per-sub queries and unresolvable fallback`() {
        val defaultTm = context.getSystemService(TelephonyManager::class.java)!!
        shadowOf(defaultTm).setIsNetworkRoaming(false)

        val queriedSubIds = mutableListOf<Int>()
        val dualSimChecker =
            SystemCellularRoamingChecker(
                context = context,
                perSubRoamingQuery = { _, subId ->
                    queriedSubIds += subId
                    subId == 2
                },
                defaultSmsSubIdProvider = { 2 },
            )

        assertTrue(dualSimChecker.isNetworkRoaming(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertFalse(dualSimChecker.isNetworkRoaming(1))
        assertFalse(dualSimChecker.isNetworkRoaming(0))
        assertEquals(listOf(2, 1, 0), queriedSubIds)

        // When neither subId nor default SMS subId is valid, falls back to defaultManager.isNetworkRoaming.
        shadowOf(defaultTm).setIsNetworkRoaming(true)
        val unresolvableChecker =
            SystemCellularRoamingChecker(
                context = context,
                defaultSmsSubIdProvider = { SubscriptionManager.INVALID_SUBSCRIPTION_ID },
            )
        assertTrue(unresolvableChecker.isNetworkRoaming(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
    }

    @Test
    fun `evaluator skips when inbound subId is INVALID and default SMS SIM is disabled`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setSimEnabled(subscriptionId = 2, enabled = false, nowMillis = now)

            val evaluator =
                createEvaluator(
                    activeSimProvider = dualSimProvider(defaultSmsSubId = 2),
                    cellularRoamingChecker = CellularRoamingChecker { false },
                    clockMillis = { now },
                )

            val outcome =
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID, now = now),
                )

            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SIM_DISABLED), outcome)
            assertTrue(sentReplies.isEmpty())
        }

    @Test
    fun `evaluator skips when inbound subId is INVALID and default SMS SIM is roaming`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setPauseWhileRoaming(true, nowMillis = now)

            val checkedSubIds = mutableListOf<Int>()
            val evaluator =
                createEvaluator(
                    activeSimProvider = dualSimProvider(defaultSmsSubId = 2),
                    cellularRoamingChecker =
                        CellularRoamingChecker { subId ->
                            checkedSubIds += subId
                            subId == 2
                        },
                    clockMillis = { now },
                )

            val outcome =
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID, now = now),
                )

            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.ROAMING_PAUSED), outcome)
            assertEquals(listOf(2), checkedSubIds)
            assertTrue(sentReplies.isEmpty())
        }

    @Test
    fun `evaluator replies using resolved default SMS SIM when enabled and non-roaming`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setPauseWhileRoaming(true, nowMillis = now)
            store.setSimEnabled(subscriptionId = 2, enabled = false, nowMillis = now)

            val checkedSubIds = mutableListOf<Int>()
            val evaluator =
                createEvaluator(
                    activeSimProvider = dualSimProvider(defaultSmsSubId = 1),
                    cellularRoamingChecker =
                        CellularRoamingChecker { subId ->
                            checkedSubIds += subId
                            subId == 2
                        },
                    clockMillis = { now },
                )

            val outcome =
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID, now = now),
                )

            assertTrue(outcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(1, (outcome as AwayModeEvaluationOutcome.Replied).subId)
            assertEquals(listOf(1), checkedSubIds)
            assertEquals(1, sentReplies.size)
            assertEquals(1, sentReplies.single().subId)
        }

    @Test
    fun `evaluator fails closed when target SIM is unresolvable and SIM filtering or roaming pause applies`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setPauseWhileRoaming(true, nowMillis = now)
            store.setSimEnabled(subscriptionId = 2, enabled = false, nowMillis = now)

            val evaluator =
                createEvaluator(
                    activeSimProvider = EmptyActiveSimProvider,
                    cellularRoamingChecker = CellularRoamingChecker { false },
                    clockMillis = { now },
                )

            // Per-SIM restriction active + unresolvable subId -> SIM_DISABLED
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SIM_DISABLED),
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID, now = now),
                ),
            )

            // Re-enable SIM 2 (no disabled SIMs), but pauseWhileRoaming is still true + unresolvable subId -> ROAMING_PAUSED
            store.setSimEnabled(subscriptionId = 2, enabled = true, nowMillis = now)
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.ROAMING_PAUSED),
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID, now = now),
                ),
            )

            // Disable pauseWhileRoaming + no disabled SIMs -> allowed
            store.setPauseWhileRoaming(false, nowMillis = now)
            val allowedOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID, now = now),
                )
            assertTrue(allowedOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(1, sentReplies.size)
        }

    @Test
    fun `evaluator fails closed when roaming checker throws`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setPauseWhileRoaming(true, nowMillis = now)

            val evaluator =
                createEvaluator(
                    activeSimProvider = dualSimProvider(defaultSmsSubId = 1),
                    cellularRoamingChecker = CellularRoamingChecker { error("Telephony service unavailable") },
                    clockMillis = { now },
                )

            val outcome =
                evaluator.evaluateAndReplyIfEligible(
                    inboundCandidate(subId = 1, now = now),
                )

            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.ROAMING_PAUSED), outcome)
            assertTrue(sentReplies.isEmpty())
        }

    private fun inboundCandidate(
        subId: Int,
        now: Long,
    ): AwayModeInboundCandidate =
        AwayModeInboundCandidate(
            senderAddress = "+14155550199",
            body = "Are you available?",
            subId = subId,
            threadId = 42L,
            receivedAtEpochMs = now,
            isSavedContact = true,
        )

    private fun dualSimProvider(defaultSmsSubId: Int): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getDefaultSmsSubscriptionId(): Int = defaultSmsSubId

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Carrier A",
                        displayName = "SIM 1",
                        isDefaultSms = defaultSmsSubId == 1,
                    ),
                    ActiveSimSlot(
                        subscriptionId = 2,
                        simSlotIndex = 1,
                        carrierName = "Carrier B",
                        displayName = "SIM 2",
                        isDefaultSms = defaultSmsSubId == 2,
                    ),
                )
        }

    private fun createEvaluator(
        activeSimProvider: ActiveSimProvider,
        cellularRoamingChecker: CellularRoamingChecker,
        clockMillis: () -> Long,
    ): AwayModeAutoReplyEvaluator =
        AwayModeAutoReplyEvaluator(
            preferencesStore = store,
            statusNotifier = NoOpAwayModeStatusNotifier,
            sendOutboundSms = { recipient, body, subId, timestamp ->
                sentReplies += RecordedReply(recipient, body, subId, timestamp)
                OutboundSmsResult.Sent(
                    messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, sentReplies.size.toLong())),
                    resolvedSubId = subId,
                )
            },
            cellularRoamingChecker = cellularRoamingChecker,
            activeSimProvider = activeSimProvider,
            clockMillis = clockMillis,
        )

    private data class RecordedReply(
        val recipient: String,
        val body: String,
        val subId: Int,
        val timestampEpochMs: Long,
    )
}
