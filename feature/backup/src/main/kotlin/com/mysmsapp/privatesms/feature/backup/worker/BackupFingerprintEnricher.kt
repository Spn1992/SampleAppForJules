@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.ParsedCanonicalMessageId
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSmartReminderBackupRecord
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeParseException

private const val THREAD_KEY_PREFIX = "thread:"

internal fun isCanonicalFingerprint(value: String?): Boolean {
    val trimmed = value?.trim().orEmpty()
    return trimmed.isNotEmpty() && CanonicalMessageIdCodec.parse(trimmed) == null
}

internal fun isParsedMessageExported(
    parsed: ParsedCanonicalMessageId?,
    exportedSmsProviderIds: Set<Long>,
    exportedMmsProviderIds: Set<Long>,
): Boolean {
    if (parsed == null) return false
    if (parsed.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS) {
        return parsed.providerId in exportedMmsProviderIds
    }
    if (parsed.providerId in exportedSmsProviderIds) {
        return true
    }
    val isProtocolAmbiguous = parsed.prefix.isEmpty() || parsed.prefix.equals("txn_", ignoreCase = true)
    return isProtocolAmbiguous && parsed.providerId in exportedMmsProviderIds
}

internal val BackupScopeFilter.hasDateBounds: Boolean
    get() = startEpochMs != null || endEpochMs != null

internal val BackupScopeFilter.hasThreadFilter: Boolean
    get() = includedThreadIds.isNotEmpty()

internal fun BackupScopeFilter.matchesTimestamp(timestampEpochMs: Long): Boolean {
    val afterStart = startEpochMs == null || timestampEpochMs >= startEpochMs
    val beforeEnd = endEpochMs == null || timestampEpochMs <= endEpochMs
    return afterStart && beforeEnd
}

internal fun BackupScopeFilter.matchesYearMonth(
    yearMonth: String,
    fallbackUpdatedAtEpochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Boolean {
    if (!hasDateBounds) return true
    val parsedYm =
        try {
            YearMonth.parse(yearMonth.trim())
        } catch (_: DateTimeParseException) {
            null
        } ?: return matchesTimestamp(fallbackUpdatedAtEpochMs)
    val monthStart =
        parsedYm
            .atDay(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    val monthEnd =
        parsedYm
            .plusMonths(1)
            .atDay(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli() - 1L
    val overlapsStart = startEpochMs == null || monthEnd >= startEpochMs
    val overlapsEnd = endEpochMs == null || monthStart <= endEpochMs
    return overlapsStart && overlapsEnd
}

internal fun parseThreadIdFromKey(threadKey: String): Long? {
    val trimmed = threadKey.trim()
    val numericPart =
        if (trimmed.startsWith(THREAD_KEY_PREFIX, ignoreCase = true)) {
            trimmed.substring(THREAD_KEY_PREFIX.length)
        } else {
            trimmed
        }
    return numericPart.toLongOrNull()?.takeIf { it > 0L }
}

internal fun matchesScopedThreadMetadata(
    threadId: Long?,
    timestampEpochMs: Long,
    scopeFilter: BackupScopeFilter,
    exportedThreadIds: Set<Long>,
): Boolean {
    if (scopeFilter.isUnfiltered) return true
    if (scopeFilter.hasThreadFilter) {
        if (threadId == null || threadId !in scopeFilter.includedThreadIds) return false
    }
    if (scopeFilter.hasDateBounds) {
        if (timestampEpochMs > 0L) {
            if (!scopeFilter.matchesTimestamp(timestampEpochMs)) return false
            if (!scopeFilter.hasThreadFilter && threadId != null && threadId !in exportedThreadIds) {
                return false
            }
        } else if (threadId == null || threadId !in exportedThreadIds) {
            return false
        }
    }
    return true
}

internal fun matchesScopedStandaloneRecord(
    timestampEpochMs: Long,
    scopeFilter: BackupScopeFilter,
): Boolean {
    if (scopeFilter.isUnfiltered) return true
    if (scopeFilter.hasThreadFilter) return false
    return scopeFilter.matchesTimestamp(timestampEpochMs)
}

internal fun shouldExportFinanceRecord(
    finance: FinanceTransactionRecord,
    enrichedRecord: NdjsonArchiveRecord.Finance,
    scopeFilter: BackupScopeFilter,
    exportedSmsProviderIds: Set<Long>,
    exportedMmsProviderIds: Set<Long>,
): Boolean {
    if (scopeFilter.isUnfiltered) return true
    val parsedSource = CanonicalMessageIdCodec.parse(finance.sourceMessageFingerprint)
    val parsedTxnId = CanonicalMessageIdCodec.parseTransactionId(finance.id)
    val isTelephonyBacked = parsedTxnId != null || parsedSource != null || !finance.protocol.isNullOrBlank()
    if (!isTelephonyBacked) {
        return matchesScopedStandaloneRecord(finance.timestampEpochMs, scopeFilter)
    }
    val parsed = parsedSource ?: parsedTxnId
    return isParsedMessageExported(parsed, exportedSmsProviderIds, exportedMmsProviderIds) &&
        isCanonicalFingerprint(enrichedRecord.sourceMessageFingerprint)
}

@Suppress("LongParameterList")
internal fun shouldExportTransactionScopedPassbookRecord(
    transactionId: String,
    protocol: String?,
    enrichedFingerprint: String?,
    updatedAtEpochMs: Long,
    scopeFilter: BackupScopeFilter,
    exportedSmsProviderIds: Set<Long>,
    exportedMmsProviderIds: Set<Long>,
): Boolean {
    if (scopeFilter.isUnfiltered) return true
    val parsed = CanonicalMessageIdCodec.parseTransactionId(transactionId)
    val isTelephonyBacked = parsed != null || !protocol.isNullOrBlank()
    if (!isTelephonyBacked) {
        return matchesScopedStandaloneRecord(updatedAtEpochMs, scopeFilter)
    }
    return isParsedMessageExported(parsed, exportedSmsProviderIds, exportedMmsProviderIds) &&
        isCanonicalFingerprint(enrichedFingerprint)
}

internal fun shouldExportRefundLink(
    refundLink: PassbookRefundLinkBackupRecord,
    enriched: PassbookRefundLinkBackupRecord,
    scopeFilter: BackupScopeFilter,
    exportedSmsProviderIds: Set<Long>,
    exportedMmsProviderIds: Set<Long>,
): Boolean {
    if (scopeFilter.isUnfiltered) return true
    val parsedRefund = CanonicalMessageIdCodec.parseTransactionId(refundLink.refundTransactionId)
    val parsedDebit = CanonicalMessageIdCodec.parseTransactionId(refundLink.debitTransactionId)
    val refundTelephony = parsedRefund != null || !refundLink.refundProtocol.isNullOrBlank()
    val debitTelephony = parsedDebit != null || !refundLink.debitProtocol.isNullOrBlank()
    if (!refundTelephony && !debitTelephony) {
        return matchesScopedStandaloneRecord(refundLink.updatedAtEpochMillis, scopeFilter)
    }
    val refundInScope =
        !refundTelephony ||
            (
                isParsedMessageExported(parsedRefund, exportedSmsProviderIds, exportedMmsProviderIds) &&
                    isCanonicalFingerprint(enriched.refundSourceMessageFingerprint)
            )
    val debitInScope =
        !debitTelephony ||
            (
                isParsedMessageExported(parsedDebit, exportedSmsProviderIds, exportedMmsProviderIds) &&
                    isCanonicalFingerprint(enriched.debitSourceMessageFingerprint)
            )
    return refundInScope && debitInScope
}

internal fun shouldExportSmartReminder(
    reminder: PassbookSmartReminderBackupRecord,
    enriched: PassbookSmartReminderBackupRecord,
    scopeFilter: BackupScopeFilter,
    exportedSmsProviderIds: Set<Long>,
    exportedMmsProviderIds: Set<Long>,
): Boolean {
    if (scopeFilter.isUnfiltered) return true
    val parsed =
        CanonicalMessageIdCodec.parse(reminder.sourceSmsId)
            ?: CanonicalMessageIdCodec.parseTransactionId(reminder.linkedTransactionId)
    val isTelephonyBacked = parsed != null || !reminder.protocol.isNullOrBlank()
    if (!isTelephonyBacked) {
        val effectiveTimestamp = reminder.dueAtEpochMillis.takeIf { it > 0L } ?: reminder.updatedAt
        return matchesScopedStandaloneRecord(effectiveTimestamp, scopeFilter)
    }
    return isParsedMessageExported(parsed, exportedSmsProviderIds, exportedMmsProviderIds) &&
        isCanonicalFingerprint(enriched.sourceMessageFingerprint)
}

internal fun collectReferencedProviderId(
    parsed: ParsedCanonicalMessageId?,
    referencedSmsProviderIds: MutableSet<Long>,
    referencedMmsProviderIds: MutableSet<Long>,
) {
    if (parsed == null) return
    if (parsed.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS) {
        referencedMmsProviderIds.add(parsed.providerId)
    } else {
        referencedSmsProviderIds.add(parsed.providerId)
        if (parsed.prefix.isEmpty() || parsed.prefix.equals("txn_", ignoreCase = true)) {
            referencedMmsProviderIds.add(parsed.providerId)
        }
    }
}

internal fun resolveFingerprintAndProtocol(
    parsed: ParsedCanonicalMessageId?,
    existingProtocol: String?,
    smsFingerprintsByProviderId: Map<Long, String>,
    mmsFingerprintsByProviderId: Map<Long, String>,
): Pair<String?, String?> {
    if (parsed == null) return null to existingProtocol
    if (parsed.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS) {
        return mmsFingerprintsByProviderId[parsed.providerId] to CanonicalMessageIdCodec.PROTOCOL_MMS
    }
    val smsFingerprint = smsFingerprintsByProviderId[parsed.providerId]
    if (smsFingerprint != null) {
        return smsFingerprint to CanonicalMessageIdCodec.PROTOCOL_SMS
    }
    val isProtocolAmbiguous = parsed.prefix.isEmpty() || parsed.prefix.equals("txn_", ignoreCase = true)
    if (isProtocolAmbiguous) {
        val mmsFingerprint = mmsFingerprintsByProviderId[parsed.providerId]
        if (mmsFingerprint != null) {
            return mmsFingerprint to CanonicalMessageIdCodec.PROTOCOL_MMS
        }
    }
    return null to (existingProtocol ?: parsed.protocol)
}

internal fun collectFinanceReferencedProviderIds(
    finance: FinanceTransactionRecord,
    referencedSmsProviderIds: MutableSet<Long>,
    referencedMmsProviderIds: MutableSet<Long>,
) {
    val parsed =
        CanonicalMessageIdCodec.parse(finance.sourceMessageFingerprint)
            ?: CanonicalMessageIdCodec.parseTransactionId(finance.id)
    collectReferencedProviderId(parsed, referencedSmsProviderIds, referencedMmsProviderIds)
    if (!isCanonicalFingerprint(finance.pairedSourceMessageFingerprint)) {
        finance.pairedSourceSmsId?.let { pairedId ->
            collectReferencedProviderId(
                CanonicalMessageIdCodec.parse(pairedId),
                referencedSmsProviderIds,
                referencedMmsProviderIds,
            )
        }
    }
    if (!isCanonicalFingerprint(finance.supersededByMessageFingerprint)) {
        finance.supersededByTransactionId?.let { supersededId ->
            collectReferencedProviderId(
                CanonicalMessageIdCodec.parseTransactionId(supersededId),
                referencedSmsProviderIds,
                referencedMmsProviderIds,
            )
        }
    }
    if (!isCanonicalFingerprint(finance.matchedMandateMessageFingerprint)) {
        finance.matchedMandateId?.let { mandateId ->
            collectReferencedProviderId(
                CanonicalMessageIdCodec.parseTransactionId(mandateId),
                referencedSmsProviderIds,
                referencedMmsProviderIds,
            )
        }
    }
}

private fun resolvePointerFingerprintAndProtocol(
    existingFingerprint: String?,
    existingProtocol: String?,
    parsed: ParsedCanonicalMessageId?,
    smsFingerprintsByProviderId: Map<Long, String>,
    mmsFingerprintsByProviderId: Map<Long, String>,
): Pair<String?, String?> =
    if (isCanonicalFingerprint(existingFingerprint)) {
        existingFingerprint to existingProtocol
    } else {
        resolveFingerprintAndProtocol(
            parsed = parsed,
            existingProtocol = existingProtocol,
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    }

internal fun enrichFinanceRecord(
    finance: FinanceTransactionRecord,
    smsFingerprintsByProviderId: Map<Long, String>,
    mmsFingerprintsByProviderId: Map<Long, String>,
): NdjsonArchiveRecord.Finance {
    val parsed =
        CanonicalMessageIdCodec.parse(finance.sourceMessageFingerprint)
            ?: CanonicalMessageIdCodec.parseTransactionId(finance.id)
    val (resolvedFp, resolvedProtocol) =
        resolveFingerprintAndProtocol(
            parsed = parsed,
            existingProtocol = finance.protocol,
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    val (pairedFp, pairedProtocol) =
        resolvePointerFingerprintAndProtocol(
            existingFingerprint = finance.pairedSourceMessageFingerprint,
            existingProtocol = finance.pairedSourceProtocol,
            parsed = finance.pairedSourceSmsId?.let(CanonicalMessageIdCodec::parse),
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    val (supersededFp, supersededProtocol) =
        resolvePointerFingerprintAndProtocol(
            existingFingerprint = finance.supersededByMessageFingerprint,
            existingProtocol = finance.supersededByProtocol,
            parsed = finance.supersededByTransactionId?.let(CanonicalMessageIdCodec::parseTransactionId),
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    val (mandateFp, mandateProtocol) =
        resolvePointerFingerprintAndProtocol(
            existingFingerprint = finance.matchedMandateMessageFingerprint,
            existingProtocol = finance.matchedMandateProtocol,
            parsed = finance.matchedMandateId?.let(CanonicalMessageIdCodec::parseTransactionId),
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    val enriched =
        finance.copy(
            sourceMessageFingerprint = resolvedFp ?: finance.sourceMessageFingerprint,
            protocol = resolvedProtocol ?: finance.protocol,
            pairedSourceMessageFingerprint = pairedFp,
            pairedSourceProtocol = pairedProtocol,
            supersededByMessageFingerprint = supersededFp,
            supersededByProtocol = supersededProtocol,
            matchedMandateMessageFingerprint = mandateFp,
            matchedMandateProtocol = mandateProtocol,
        )
    val envelopeFingerprint =
        enriched.sourceMessageFingerprint
            .trim()
            .takeIf { it.isNotEmpty() && CanonicalMessageIdCodec.parse(it) == null }
    return NdjsonArchiveRecord.Finance(
        record = enriched,
        sourceMessageFingerprint = envelopeFingerprint,
        protocol = enriched.protocol,
    )
}

internal fun enrichRefundLinkRecord(
    refundLink: PassbookRefundLinkBackupRecord,
    smsFingerprintsByProviderId: Map<Long, String>,
    mmsFingerprintsByProviderId: Map<Long, String>,
): PassbookRefundLinkBackupRecord {
    val (refundFp, refundProtocol) =
        resolvePointerFingerprintAndProtocol(
            existingFingerprint = refundLink.refundSourceMessageFingerprint,
            existingProtocol = refundLink.refundProtocol,
            parsed = CanonicalMessageIdCodec.parseTransactionId(refundLink.refundTransactionId),
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    val (debitFp, debitProtocol) =
        resolvePointerFingerprintAndProtocol(
            existingFingerprint = refundLink.debitSourceMessageFingerprint,
            existingProtocol = refundLink.debitProtocol,
            parsed = CanonicalMessageIdCodec.parseTransactionId(refundLink.debitTransactionId),
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    return refundLink.copy(
        refundSourceMessageFingerprint = refundFp,
        refundProtocol = refundProtocol,
        debitSourceMessageFingerprint = debitFp,
        debitProtocol = debitProtocol,
    )
}

internal fun collectSmartReminderReferencedProviderIds(
    reminder: PassbookSmartReminderBackupRecord,
    referencedSmsProviderIds: MutableSet<Long>,
    referencedMmsProviderIds: MutableSet<Long>,
) {
    if (isCanonicalFingerprint(reminder.sourceMessageFingerprint)) return
    val parsed =
        CanonicalMessageIdCodec.parse(reminder.sourceSmsId)
            ?: CanonicalMessageIdCodec.parseTransactionId(reminder.linkedTransactionId)
    collectReferencedProviderId(parsed, referencedSmsProviderIds, referencedMmsProviderIds)
}

internal fun enrichSmartReminderRecord(
    reminder: PassbookSmartReminderBackupRecord,
    smsFingerprintsByProviderId: Map<Long, String>,
    mmsFingerprintsByProviderId: Map<Long, String>,
): PassbookSmartReminderBackupRecord {
    val parsed =
        CanonicalMessageIdCodec.parse(reminder.sourceSmsId)
            ?: CanonicalMessageIdCodec.parseTransactionId(reminder.linkedTransactionId)
    val (resolvedFp, resolvedProtocol) =
        resolvePointerFingerprintAndProtocol(
            existingFingerprint = reminder.sourceMessageFingerprint,
            existingProtocol = reminder.protocol,
            parsed = parsed,
            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
        )
    return reminder.copy(
        sourceMessageFingerprint = resolvedFp,
        protocol = resolvedProtocol,
    )
}
