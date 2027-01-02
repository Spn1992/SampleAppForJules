package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.DetectedNumericCandidate
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaveN1439SmsParserTesterControllerTest {
    @Test
    fun `state transitions update fields and reset stale selections`() =
        runTest(StandardTestDispatcher()) {
            var state = SmsParserTesterUiState(isOpen = true)
            val controller =
                SmsParserTesterController(
                    scope = this,
                    readState = { state },
                    updateState = { transform -> state = transform(state) },
                    isFinanceLocked = { false },
                    diagnoseSms = { _, _ -> sampleDiagnostic(candidateCount = 2) },
                    saveCustomRule = { _, _ -> },
                )

            controller.updateSender("VM-HDFCBK-S")
            controller.updateBody("Rs 1200 debited, bal Rs 9800")
            controller.runDiagnosis()
            advanceUntilIdle()

            assertEquals("VM-HDFCBK-S", state.sender)
            assertEquals("Rs 1200 debited, bal Rs 9800", state.body)
            assertFalse(state.isDiagnosing)
            assertEquals(2, state.diagnostic?.numericCandidates?.size)

            controller.toggleAmountIndex(1)
            assertEquals(1, state.selectedAmountIndex)
            controller.toggleAmountIndex(1)
            assertNull(state.selectedAmountIndex)
            controller.toggleAmountIndex(0)
            controller.openInlineRuleForm()
            controller.updateKeywords(debitKeywords = "paid, spent")
            controller.updateKeywords(creditKeywords = "received")

            assertTrue(state.showInlineRuleForm)
            assertEquals("paid, spent", state.debitKeywords)
            assertEquals("received", state.creditKeywords)

            controller.updateBody("New body")
            assertNull(state.selectedAmountIndex)
            assertFalse(state.showInlineRuleForm)

            controller.reset(preserveOpenState = false)
            assertEquals(SmsParserTesterUiState(), state)
        }

    @Test
    fun `latest-wins diagnosis cancels prior request and finally clears diagnosing on lock`() =
        runTest(StandardTestDispatcher()) {
            var state = SmsParserTesterUiState(isOpen = true)
            var locked = false
            val firstGate = CompletableDeferred<SmsExtractionDiagnostic>()
            val secondGate = CompletableDeferred<SmsExtractionDiagnostic>()
            var firstCancelled = false

            val controller =
                SmsParserTesterController(
                    scope = this,
                    readState = { state },
                    updateState = { transform -> state = transform(state) },
                    isFinanceLocked = { locked },
                    diagnoseSms = { sender, _ ->
                        try {
                            if (sender == "SENDER_1") firstGate.await() else secondGate.await()
                        } catch (ce: CancellationException) {
                            if (sender == "SENDER_1") firstCancelled = true
                            throw ce
                        }
                    },
                    saveCustomRule = { _, _ -> },
                )

            controller.selectRecentSms(PassbookSmsRecord("1", "SENDER_1", "Body 1", 1_000L))
            runCurrent()
            assertTrue(state.isDiagnosing)

            controller.selectRecentSms(PassbookSmsRecord("2", "SENDER_2", "Body 2", 2_000L))
            runCurrent()
            assertTrue(firstCancelled)
            assertTrue(state.isDiagnosing)

            val secondResult = sampleDiagnostic(candidateCount = 1)
            secondGate.complete(secondResult)
            advanceUntilIdle()
            assertEquals(secondResult, state.diagnostic)
            assertFalse(state.isDiagnosing)

            // Locking during an in-flight diagnosis cancels it and preserves open flag.
            val thirdGate = CompletableDeferred<SmsExtractionDiagnostic>()
            val lockController =
                SmsParserTesterController(
                    scope = this,
                    readState = { state },
                    updateState = { transform -> state = transform(state) },
                    isFinanceLocked = { locked },
                    diagnoseSms = { _, _ -> thirdGate.await() },
                    saveCustomRule = { _, _ -> },
                )
            lockController.runDiagnosis()
            runCurrent()
            assertTrue(state.isDiagnosing)

            locked = true
            lockController.reset(preserveOpenState = true)
            advanceUntilIdle()
            assertTrue(state.isOpen)
            assertEquals("", state.sender)
            assertEquals("", state.body)
            assertNull(state.diagnostic)
            assertFalse(state.isDiagnosing)
        }

    @Test
    fun `saveCustomRule builds sanitized rule handles invalid error and ignores stale callback after dismiss`() =
        runTest(StandardTestDispatcher()) {
            var state =
                SmsParserTesterUiState(
                    isOpen = true,
                    sender = "  VM-ICICIB-S  ",
                    body = "Debited Rs 450.00",
                    diagnostic = sampleDiagnostic(candidateCount = 1),
                    selectedAmountIndex = 99,
                    showInlineRuleForm = true,
                    debitKeywords = " debited , , paid ",
                    creditKeywords = " credited , ",
                )
            val savedRules = mutableListOf<CustomSmsParserRule>()
            var pendingCallback: ((CustomSmsParserRuleSaveResult) -> Unit)? = null
            var diagnosisCalls = 0

            val controller =
                SmsParserTesterController(
                    scope = this,
                    readState = { state },
                    updateState = { transform -> state = transform(state) },
                    isFinanceLocked = { false },
                    diagnoseSms = { _, _ ->
                        diagnosisCalls += 1
                        sampleDiagnostic(candidateCount = 1)
                    },
                    saveCustomRule = { rule, onResult ->
                        savedRules += rule
                        pendingCallback = onResult
                    },
                )

            controller.saveCustomRule()
            assertEquals(1, savedRules.size)
            val rule = savedRules.single()
            assertEquals("VM-ICICIB-S", rule.senderPattern)
            assertEquals(CustomSmsSenderMatchMode.EXACT, rule.senderMatchMode)
            assertEquals(listOf("debited", "paid"), rule.debitKeywords)
            assertEquals(listOf("credited"), rule.creditKeywords)
            assertNull(rule.amountTokenIndex)

            pendingCallback?.invoke(
                CustomSmsParserRuleSaveResult.Invalid(CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS),
            )
            assertEquals(CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS, state.ruleError)
            assertTrue(state.showInlineRuleForm)

            // Save succeeds -> clears form, marks saved, triggers re-diagnosis.
            controller.saveCustomRule()
            pendingCallback?.invoke(CustomSmsParserRuleSaveResult.Saved(savedRules.last()))
            advanceUntilIdle()
            assertNull(state.ruleError)
            assertFalse(state.showInlineRuleForm)
            assertTrue(state.ruleSaved)
            assertEquals(1, diagnosisCalls)

            // Stale save callback arriving after dismiss must be ignored.
            controller.saveCustomRule()
            val staleCallback = pendingCallback
            controller.reset(preserveOpenState = false)
            staleCallback?.invoke(CustomSmsParserRuleSaveResult.Saved(savedRules.last()))
            advanceUntilIdle()
            assertFalse(state.isOpen)
            assertFalse(state.ruleSaved)
            assertEquals(1, diagnosisCalls)
        }

    private fun sampleDiagnostic(candidateCount: Int): SmsExtractionDiagnostic =
        SmsExtractionDiagnostic(
            transaction = null,
            rejectionReason = null,
            matchSource = ExtractionMatchSource.BUILT_IN,
            numericCandidates =
                List(candidateCount) { idx ->
                    DetectedNumericCandidate(
                        index = idx,
                        rawText = "${(idx + 1) * 100}.00",
                        startIndex = idx * 10,
                        endExclusive = idx * 10 + 6,
                        parsedMinorUnits = (idx + 1) * 10_000L,
                    )
                },
        )
}
