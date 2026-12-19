package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalHit
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalSeverity
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalType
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
