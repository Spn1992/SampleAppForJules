package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1319SafeSenderExemptionTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var matcher: BlockRuleMatcher

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        matcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `verified TRAI T S G headers, 160 service numeric, and saved contacts are exempt from KEYWORD and REGEX rules`() =
        runTest {
            seedRule("kw-loan", BlockRuleType.KEYWORD, "instant loan")
            seedRule(
                "rx-loan",
                BlockRuleType.KEYWORD,
                "regex:\\b(avail|apply|get)\\s+(instant|quick|pre-approved)\\s+(loan|credit)\\b",
            )
            val snapshot = matcher.loadCompiledSnapshot()

            // Safe senders exempt from body-only rules:
            assertFalse(
                "TRAI -T transactional header must be exempt from body rules",
                matcher.isBlocked(snapshot, "VM-SBIINB-T", "Apply instant loan disbursement alert", isSavedContact = false),
            )
            assertFalse(
                "TRAI -S service header must be exempt from body rules",
                matcher.isBlocked(snapshot, "AX-HDFCBK-S", "Your instant loan EMI statement is ready", isSavedContact = false),
            )
            assertFalse(
                "TRAI -G government header must be exempt from body rules",
                matcher.isBlocked(snapshot, "AD-GOVIND-G", "Apply instant credit subsidy update", isSavedContact = false),
            )
            assertFalse(
                "TRAI 160 service numeric must be exempt from body rules",
                matcher.isBlocked(snapshot, "1600123456", "Your instant loan verification code is 123456", isSavedContact = false),
            )
            assertFalse(
                "Saved contact must be exempt from body rules",
                matcher.isBlocked(
                    snapshot = snapshot,
                    senderAddress = "+919876543210",
                    messageBody = "Did you get an instant loan from the bank?",
                    isSavedContact = true,
                ),
            )

            // Unverified / promotional senders are still blocked:
            assertTrue(
                "TRAI -P promotional header must still match body rules",
                matcher.isBlocked(snapshot, "VM-SPAMLO-P", "Avail instant loan today", isSavedContact = false),
            )
            assertTrue(
                "Unknown unsaved number must still match body rules",
                matcher.isBlocked(
                    snapshot = snapshot,
                    senderAddress = "+919876543210",
                    messageBody = "Avail instant loan today",
                    isSavedContact = false,
                ),
            )
        }

    @Test
    fun `explicit SENDER, HEADER, and PREFIX rules still block safe senders and saved contacts`() =
        runTest {
            seedRule("hdr-hdfc", BlockRuleType.HEADER, "HDFCBK", "hdfcbk")
            seedRule("sender-contact", BlockRuleType.SENDER, "+919876543210")
            seedRule("prefix-160", BlockRuleType.PREFIX, "1600")
            val snapshot = matcher.loadCompiledSnapshot()

            assertTrue(
                "Explicit HEADER rule must override TRAI -S exemption",
                matcher.isBlocked(snapshot, "AX-HDFCBK-S", "Account alert", isSavedContact = false),
            )
            assertTrue(
                "Explicit SENDER rule must override saved contact exemption",
                matcher.isBlocked(
                    snapshot = snapshot,
                    senderAddress = "+919876543210",
                    messageBody = "Hello",
                    isSavedContact = true,
                ),
            )
            assertTrue(
                "Explicit PREFIX rule must override 160 service numeric exemption",
                matcher.isBlocked(snapshot, "1600123456", "Service alert", isSavedContact = false),
            )
        }

    private suspend fun seedRule(
        ruleId: String,
        ruleType: BlockRuleType,
        pattern: String,
        normalizedPattern: String = pattern,
    ) {
        val now = 1_800_000_000_000L
        db.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = ruleId,
                ruleType = ruleType.name,
                pattern = pattern,
                normalizedPattern = normalizedPattern,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                isEnabled = true,
            ),
        )
    }
}
