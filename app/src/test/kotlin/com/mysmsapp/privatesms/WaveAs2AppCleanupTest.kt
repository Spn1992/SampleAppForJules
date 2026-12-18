package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalHit
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalSeverity
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAs2AppCleanupTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `awaitAutoLockDeadline sleeps once to Vault deadline without 1Hz polling and re-arms on activity`() =
        runTest {
            val timeoutMs = 60_000L
            val session =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    clockMillis = { testScheduler.currentTime },
                    inactivityTimeoutMillis = timeoutMs,
                    pbkdf2Iterations = 10_000,
                )
            session.unlockVaultWithBiometricSuccess()
            assertTrue(session.isUnlocked.value)

            val checkCount = AtomicInteger(0)
            val job =
                launch {
                    awaitAutoLockDeadline(
                        nextDelayMillis = session::nextAutoLockDelayMillis,
                        checkAutoLockOnTimeout = {
                            checkCount.incrementAndGet()
                            session.checkAutoLockOnTimeout()
                        },
                    )
                }

            // Advance 30s — timer must NOT have woken up yet (zero 1Hz polling).
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(0, checkCount.get())
            assertTrue(session.isUnlocked.value)

            // User interacts at t=30s -> pushes deadline to t=90s.
            session.onUserInteraction()

            // Advance to t=60s -> timer wakes once, sees new remaining 30s, stays unlocked.
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(1, checkCount.get())
            assertTrue(session.isUnlocked.value)

            // Advance to t=90s -> timer wakes a second time and locks the session.
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(2, checkCount.get())
            assertFalse(session.isUnlocked.value)
            assertTrue(job.isCompleted)
        }

    @Test
    fun `awaitAutoLockDeadline locks FinanceAuthSessionManager on single wakeup`() =
        runTest {
            val timeoutMs = 120_000L
            val financeSession =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    clockMillis = { testScheduler.currentTime },
                    inactivityTimeoutMillis = timeoutMs,
                    pbkdf2Iterations = 10_000,
                )
            financeSession.configureFinancePin("654321".toCharArray())
            financeSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            financeSession.unlockWithBiometricSuccess()
            assertTrue(financeSession.isFinanceUnlocked.value)

            val checkCount = AtomicInteger(0)
            val job =
                launch {
                    awaitAutoLockDeadline(
                        nextDelayMillis = financeSession::nextAutoLockDelayMillis,
                        checkAutoLockOnTimeout = {
                            checkCount.incrementAndGet()
                            financeSession.checkAutoLockOnTimeout()
                        },
                    )
                }

            advanceTimeBy(119_999L)
            runCurrent()
            assertEquals(0, checkCount.get())
            assertTrue(financeSession.isFinanceUnlocked.value)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(1, checkCount.get())
            assertFalse(financeSession.isFinanceUnlocked.value)
            assertTrue(job.isCompleted)
        }

    @Test
    fun `awaitThrottleCountdown wakes only at whole-second boundaries and exits immediately when unthrottled`() =
        runTest {
            val emissions = mutableListOf<Long>()
            val throttleEndMs = 2_400L

            val job =
                launch {
                    awaitThrottleCountdown(
                        remainingThrottleMillis = { (throttleEndMs - testScheduler.currentTime).coerceAtLeast(0L) },
                        onSecondsChanged = { emissions += it },
                    )
                }

            runCurrent()
            assertEquals(listOf(3L), emissions)

            // 399ms later: still 2001ms remaining -> no wakeup yet (no 250ms polling).
            advanceTimeBy(399L)
            runCurrent()
            assertEquals(listOf(3L), emissions)

            // 1ms later (t=400ms): exact boundary to 2000ms -> emits 2s.
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf(3L, 2L), emissions)

            // 1000ms later (t=1400ms): exact boundary to 1000ms -> emits 1s.
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(3L, 2L, 1L), emissions)

            // 1000ms later (t=2400ms): expires -> emits 0s and completes.
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(3L, 2L, 1L, 0L), emissions)
            assertTrue(job.isCompleted)
        }

    @Test
    fun `SqlCipherTelephonySmsBatchIngestor delegates enrichment once via MessageEnrichmentPipeline with phishing-OTP guard`() =
        runTest {
            val scamCalls = AtomicInteger(0)
            val countingScamDetector =
                object : ScamSignalBoundary {
                    override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult {
                        scamCalls.incrementAndGet()
                        return if (input.body.contains("PHISH-MARKER")) {
                            ScamEvaluationResult(
                                severity = ScamSignalSeverity.HIGH,
                                score = 90,
                                signals = listOf(ScamSignalHit(ScamSignalType.RISKY_URL_SHORTENER, 90, "Synthetic phishing")),
                                summaryReason = "Phishing link detected.",
                            )
                        } else {
                            ScamEvaluationResult(
                                severity = ScamSignalSeverity.NONE,
                                score = 0,
                                signals = emptyList(),
                                summaryReason = null,
                            )
                        }
                    }
                }

            val nowMs = 1_763_500_000_000L
            val scopedRepo =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepository,
                    scamDetector = countingScamDetector,
                )
            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = scopedRepo,
                    offlinePassbookRepository = passbookRepository,
                    clockMillis = { nowMs },
                )

            val decisions =
                ingestor.ingestBatch(
                    listOf(
                        IngestedTelephonyMessage(
                            smsId = "sms:phish-otp",
                            threadId = 1L,
                            senderAddress = "+919876543211",
                            body = "Use 998877 to confirm your account. PHISH-MARKER",
                            timestampEpochMs = nowMs - 5_000L,
                            formattedTime = "Now",
                            simSlot = 0,
                            isMms = false,
                        ),
                        IngestedTelephonyMessage(
                            smsId = "sms:legit-otp",
                            threadId = 2L,
                            senderAddress = "AX-HDFCBK-S",
                            body = "Use 482910 as your one-time verification code to sign in.",
                            timestampEpochMs = nowMs - 2_000L,
                            formattedTime = "Now",
                            simSlot = 0,
                            isMms = false,
                        ),
                    ),
                )

            // Scam detector must be evaluated exactly ONCE per message (no duplicate pass in ingestor).
            assertEquals(2, scamCalls.get())

            // Phishing-OTP guard: phishing message has phishingBanner and MUST NOT carry MessageLabel.OTP.
            val phishDecision = decisions.getValue("sms:phish-otp")
            assertNotNull(phishDecision.phishingBanner)
            assertFalse(MessageLabel.OTP in phishDecision.labels)
            assertFalse(phishDecision.passbookEligible)

            // Legitimate OTP receives MessageLabel.OTP.
            val legitDecision = decisions.getValue("sms:legit-otp")
            assertTrue(MessageLabel.OTP in legitDecision.labels)
        }
}
