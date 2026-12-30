package com.mysmsapp.privatesms

import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1141ApplicationErasureTest {
    @Test
    fun registerDataErasureCleanupListener_clearsPassbookLedgerEngineOnErasure() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val engine = PassbookLedgerEngine()
        app.passbookLedgerEngine = Lazy { engine }

        engine.setCustomSmsRules(
            listOf(
                CustomSmsParserRule(
                    ruleId = "app-erase-rule-1",
                    senderPattern = "COOPBK",
                    senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                    debitKeywords = listOf("withdrawn"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                    createdAtEpochMillis = 1_770_000_000_000L,
                    updatedAtEpochMillis = 1_770_000_000_000L,
                ),
            ),
        )
        val sms =
            PassbookSmsRecord(
                smsId = "sms:app-1",
                senderAddress = "AX-COOPBK-S",
                body = "Your Co-op A/c XX4321 had INR 1,100.00 withdrawn at Pharmacy.",
                timestampEpochMillis = 1_770_000_000_000L,
            )
        engine.processCorpus(
            messages = listOf(sms),
            referenceTimeEpochMillis = sms.timestampEpochMillis,
        )
        assertTrue(engine.hasActiveCustomSmsRules())
        assertTrue(extractionCacheSize(engine) > 0)

        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        assertFalse(engine.hasActiveCustomSmsRules())
        assertEquals(0, extractionCacheSize(engine))
    }

    private fun extractionCacheSize(engine: PassbookLedgerEngine): Int {
        val field = PassbookLedgerEngine::class.java.getDeclaredField("extractionCache")
        field.isAccessible = true
        val cache = field.get(engine) as Map<*, *>
        return cache.size
    }
}
