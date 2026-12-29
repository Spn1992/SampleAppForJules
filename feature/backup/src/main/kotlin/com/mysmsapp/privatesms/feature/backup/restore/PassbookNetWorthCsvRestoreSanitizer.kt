package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookNetWorthSnapshotEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportBatchBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportedTransactionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookNetWorthSnapshotBackupRecord
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.Locale

private const val SIDE_ASSET = "ASSET"
private const val SIDE_LIABILITY = "LIABILITY"

private val VALID_ASSET_CATEGORIES: Set<String> =
    setOf(
        "FIXED_DEPOSIT",
        "MUTUAL_FUNDS",
        "STOCKS",
        "EPF_PPF",
        "GOLD",
        "PROPERTY",
        "OTHER_ASSET",
    )

private val VALID_LIABILITY_CATEGORIES: Set<String> =
    setOf(
        "HOME_LOAN",
        "CAR_LOAN",
        "EDUCATION_LOAN",
        "PERSONAL_LOAN",
        "OTHER_LIABILITY",
    )

internal fun sanitizeManualAccountBackupRecord(
    record: PassbookManualAccountBackupRecord,
    existingById: Map<String, PassbookManualAccountEntity>,
): PassbookManualAccountEntity? {
    val accountId = record.accountId.trim()
    val sanitizedName = AccountMaskValidator.redactAccountRuns(record.name).trim()
    if (accountId.isEmpty() || sanitizedName.isEmpty() || record.currentBalancePaise < 0L) return null
    val side =
        when (record.side.trim().uppercase(Locale.ROOT)) {
            SIDE_ASSET -> SIDE_ASSET
            SIDE_LIABILITY -> SIDE_LIABILITY
            else -> return null
        }
    val category = record.category.trim().uppercase(Locale.ROOT)
    val validCategories = if (side == SIDE_ASSET) VALID_ASSET_CATEGORIES else VALID_LIABILITY_CATEGORIES
    if (category !in validCategories) return null
    val existing = existingById[accountId]
    if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
    val currencyCode = normalizeCurrencyCode(record.currencyCode)
    val sanitizedAprBps =
        if (side == SIDE_LIABILITY) {
            record.aprBps?.takeIf { it in 0..MAX_LIABILITY_APR_BPS }
        } else {
            null
        }
    val sanitizedMinPaymentPaise =
        if (side == SIDE_LIABILITY) {
            record.minimumMonthlyPaymentPaise?.takeIf { it >= 0L }
        } else {
            null
        }
    return PassbookManualAccountEntity(
        accountId = accountId,
        name = sanitizedName,
        side = side,
        category = category,
        currentBalancePaise = record.currentBalancePaise,
        currencyCode = currencyCode,
        note = sanitizeOptionalRedactedText(record.note),
        isHidden = record.isHidden,
        createdAtEpochMillis = record.createdAtEpochMillis,
        updatedAtEpochMillis = record.updatedAtEpochMillis,
        aprBps = sanitizedAprBps,
        minimumMonthlyPaymentPaise = sanitizedMinPaymentPaise,
    )
}

private const val MAX_LIABILITY_APR_BPS = 10_000

internal fun sanitizeNetWorthSnapshotBackupRecord(record: PassbookNetWorthSnapshotBackupRecord): PassbookNetWorthSnapshotEntity? {
    val snapshotId = record.snapshotId.trim()
    val rawMonthKey = record.monthKey.trim()
    if (snapshotId.isEmpty() || rawMonthKey.isEmpty()) return null
    val parsedMonth =
        try {
            YearMonth.parse(rawMonthKey)
        } catch (_: DateTimeParseException) {
            return null
        }
    return PassbookNetWorthSnapshotEntity(
        snapshotId = snapshotId,
        monthKey = parsedMonth.toString(),
        liquidAssetsPaise = record.liquidAssetsPaise,
        manualAssetsPaise = record.manualAssetsPaise,
        cardDuesPaise = record.cardDuesPaise,
        manualLiabilitiesPaise = record.manualLiabilitiesPaise,
        netWorthPaise = record.netWorthPaise,
        capturedAtEpochMillis = record.capturedAtEpochMillis,
    )
}

internal fun sanitizeCsvImportBatchBackupRecord(
    record: PassbookCsvImportBatchBackupRecord,
    existingById: Map<String, ImportedStatementBatchEntity>,
): ImportedStatementBatchEntity? {
    val batchId = record.batchId.trim()
    val fileName = AccountMaskValidator.redactAccountRuns(record.fileName).trim()
    val sourcePreset = record.sourcePreset.trim()
    if (batchId.isEmpty() || fileName.isEmpty() || sourcePreset.isEmpty()) return null
    if (hasNegativeBatchCounts(record)) return null
    val existing = existingById[batchId]
    if (existing != null && existing.importedAtEpochMillis > record.importedAtEpochMillis) return null
    return ImportedStatementBatchEntity(
        batchId = batchId,
        fileName = fileName,
        sourcePreset = sourcePreset,
        totalRows = record.totalRows,
        importedCount = record.importedCount,
        duplicateSkippedCount = record.duplicateSkippedCount,
        errorCount = record.errorCount,
        importedAtEpochMillis = record.importedAtEpochMillis,
    )
}

internal fun sanitizeCsvImportedTransactionBackupRecord(
    record: PassbookCsvImportedTransactionBackupRecord,
    existingBatchIds: Set<String>,
    existingById: Map<String, ImportedFinancialTransactionEntity>,
): ImportedFinancialTransactionEntity? {
    val id = record.id.trim()
    val batchId = record.batchId.trim()
    val accountId = record.accountId.trim()
    val institution = AccountMaskValidator.redactAccountRuns(record.institution).trim()
    val validLast4 = parseStrictMaskedLast4(record.last4) ?: return null
    if (id.isEmpty() || batchId !in existingBatchIds) return null
    if (accountId.isEmpty() || institution.isEmpty()) return null
    val existing = existingById[id]
    if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
    val accountKind = parseEnumOrNull<AccountKind>(record.accountKind) ?: return null
    val state = parseEnumOrNull<FinancialTransactionState>(record.state) ?: return null
    val paymentRail = parseEnumOrNull<PaymentRail>(record.paymentRail) ?: return null
    val direction = parseEnumOrNull<TransactionDirection>(record.direction) ?: return null
    val merchantRaw = AccountMaskValidator.redactAccountRuns(record.merchantRaw).trim()
    val merchantDisplayName =
        AccountMaskValidator.redactAccountRuns(record.merchantDisplayName).trim().ifEmpty { merchantRaw }
    val merchantNormalized =
        AccountMaskValidator.redactAccountRuns(record.merchantNormalized).trim().ifEmpty {
            merchantDisplayName.lowercase(Locale.ROOT)
        }
    if (merchantDisplayName.isEmpty()) return null
    return ImportedFinancialTransactionEntity(
        id = id,
        batchId = batchId,
        rowNumber = record.rowNumber.coerceAtLeast(0),
        accountId = accountId,
        institution = institution,
        accountKind = accountKind,
        last4 = validLast4,
        state = state,
        rrn = record.rrn?.trim()?.takeIf { it.isNotEmpty() },
        merchantRaw = merchantRaw,
        merchantNormalized = merchantNormalized,
        merchantDisplayName = merchantDisplayName,
        amountPaise = record.amountPaise,
        occurredAtEpochMillis = record.occurredAtEpochMillis,
        paymentRail = paymentRail,
        direction = direction,
        currencyCode = normalizeCurrencyCode(record.currencyCode),
        categoryName = sanitizeOptionalRedactedText(record.categoryName),
        tagsSerialized = sanitizeOptionalRedactedText(record.tagsSerialized),
        note = sanitizeOptionalRedactedText(record.note),
        createdAtEpochMillis = record.createdAtEpochMillis,
        updatedAtEpochMillis = record.updatedAtEpochMillis,
    )
}

private fun hasNegativeBatchCounts(record: PassbookCsvImportBatchBackupRecord): Boolean =
    minOf(
        record.totalRows,
        record.importedCount,
        record.duplicateSkippedCount,
        record.errorCount,
    ) < 0

private fun parseStrictMaskedLast4(rawLast4: String): String? =
    try {
        AccountMaskValidator.requireMaskedLast4(rawLast4.trim())
    } catch (_: IllegalArgumentException) {
        null
    }

private inline fun <reified T : Enum<T>> parseEnumOrNull(raw: String): T? {
    val normalized = raw.trim().uppercase(Locale.ROOT)
    return enumValues<T>().firstOrNull { it.name == normalized }
}

private fun normalizeCurrencyCode(rawCurrencyCode: String): String =
    rawCurrencyCode
        .trim()
        .uppercase(Locale.ROOT)
        .takeIf { it.length == 3 && it.all(Char::isLetter) }
        ?: FinancialTransaction.DEFAULT_CURRENCY_CODE

private fun sanitizeOptionalRedactedText(rawText: String?): String? =
    rawText
        ?.let { AccountMaskValidator.redactAccountRuns(it).trim() }
        ?.takeIf { it.isNotEmpty() }
