package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal class SmsParserTesterController(
    private val scope: CoroutineScope,
    private val readState: () -> SmsParserTesterUiState,
    private val updateState: ((SmsParserTesterUiState) -> SmsParserTesterUiState) -> Unit,
    private val isFinanceLocked: () -> Boolean,
    private val diagnoseSms: suspend (sender: String, body: String) -> SmsExtractionDiagnostic,
    private val saveCustomRule: (
        rule: CustomSmsParserRule,
        onResult: (CustomSmsParserRuleSaveResult) -> Unit,
    ) -> Unit,
) {
    private var diagnosisJob: Job? = null
    private val diagnosisRequestId = AtomicLong(0L)

    fun reset(
        preserveOpenState: Boolean,
        updateUiState: Boolean = true,
    ) {
        diagnosisJob?.cancel()
        diagnosisJob = null
        diagnosisRequestId.incrementAndGet()
        if (updateUiState) {
            updateState { current ->
                SmsParserTesterUiState(isOpen = if (preserveOpenState) current.isOpen else false)
            }
        }
    }

    fun selectRecentSms(sms: PassbookSmsRecord) {
        if (isFinanceLocked()) return
        updateState { current ->
            current.copy(
                sender = sms.senderAddress,
                body = sms.body,
                selectedAmountIndex = null,
                showInlineRuleForm = false,
                ruleSaved = false,
                ruleError = null,
            )
        }
        launchDiagnosis(targetSender = sms.senderAddress, targetBody = sms.body)
    }

    fun updateSender(sender: String) {
        if (isFinanceLocked()) return
        updateState { current ->
            current.copy(
                sender = sender,
                ruleSaved = false,
                ruleError = null,
            )
        }
    }

    fun updateBody(body: String) {
        if (isFinanceLocked()) return
        updateState { current ->
            current.copy(
                body = body,
                selectedAmountIndex = null,
                showInlineRuleForm = false,
                ruleSaved = false,
                ruleError = null,
            )
        }
    }

    fun runDiagnosis() {
        if (isFinanceLocked()) return
        val state = readState()
        if (state.body.isBlank() || state.isDiagnosing) return
        updateState { current ->
            current.copy(
                selectedAmountIndex = null,
                showInlineRuleForm = false,
                ruleSaved = false,
                ruleError = null,
            )
        }
        launchDiagnosis(targetSender = state.sender, targetBody = state.body)
    }

    fun toggleAmountIndex(index: Int) {
        if (isFinanceLocked()) return
        updateState { current ->
            current.copy(
                selectedAmountIndex = if (current.selectedAmountIndex == index) null else index,
                ruleError = null,
            )
        }
    }

    fun openInlineRuleForm() {
        if (isFinanceLocked()) return
        updateState { current ->
            current.copy(
                showInlineRuleForm = true,
                ruleError = null,
            )
        }
    }

    fun updateKeywords(
        debitKeywords: String? = null,
        creditKeywords: String? = null,
    ) {
        if (isFinanceLocked()) return
        updateState { current ->
            current.copy(
                debitKeywords = debitKeywords ?: current.debitKeywords,
                creditKeywords = creditKeywords ?: current.creditKeywords,
                ruleError = null,
            )
        }
    }

    fun saveCustomRule() {
        if (isFinanceLocked()) return
        val state = readState()
        val saveRequestId = diagnosisRequestId.get()
        val now = System.currentTimeMillis()
        val rule =
            CustomSmsParserRule(
                ruleId = "custom_sms_rule_${UUID.randomUUID()}",
                senderPattern = state.sender.trim(),
                senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords =
                    state.debitKeywords
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() },
                creditKeywords =
                    state.creditKeywords
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() },
                amountTokenIndex =
                    resolveValidAmountTokenIndex(
                        selectedAmountIndex = state.selectedAmountIndex,
                        diagnostic = state.diagnostic,
                    ),
                enabled = true,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        saveCustomRule(rule) { saveResult ->
            if (isFinanceLocked() || diagnosisRequestId.get() != saveRequestId) {
                return@saveCustomRule
            }
            when (saveResult) {
                is CustomSmsParserRuleSaveResult.Saved -> {
                    val latest = readState()
                    updateState { current ->
                        current.copy(
                            ruleError = null,
                            showInlineRuleForm = false,
                            ruleSaved = true,
                        )
                    }
                    launchDiagnosis(targetSender = latest.sender, targetBody = latest.body)
                }
                is CustomSmsParserRuleSaveResult.Invalid -> {
                    updateState { current ->
                        current.copy(ruleError = saveResult.error)
                    }
                }
            }
        }
    }

    private fun launchDiagnosis(
        targetSender: String,
        targetBody: String,
    ) {
        diagnosisJob?.cancel()
        val requestId = diagnosisRequestId.incrementAndGet()
        updateState { current -> current.copy(isDiagnosing = true) }
        diagnosisJob =
            scope.launch {
                try {
                    val result = diagnoseSms(targetSender, targetBody)
                    if (diagnosisRequestId.get() == requestId && !isFinanceLocked()) {
                        updateState { current ->
                            current.copy(
                                diagnostic = result,
                                isDiagnosing = false,
                                selectedAmountIndex =
                                    resolveValidAmountTokenIndex(
                                        selectedAmountIndex = current.selectedAmountIndex,
                                        diagnostic = result,
                                    ),
                            )
                        }
                    }
                } finally {
                    if (diagnosisRequestId.get() == requestId) {
                        updateState { current ->
                            if (current.isDiagnosing) {
                                current.copy(isDiagnosing = false)
                            } else {
                                current
                            }
                        }
                    }
                }
            }
    }
}
