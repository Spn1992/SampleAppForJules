package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.ParsedCanonicalMessageId
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSmartReminderBackupRecord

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
    if (finance.pairedSourceMessageFingerprint.isNullOrBlank()) {
        finance.pairedSourceSmsId?.let { pairedId ->
            collectReferencedProviderId(
                CanonicalMessageIdCodec.parse(pairedId),
                referencedSmsProviderIds,
                referencedMmsProviderIds,
            )
        }
    }
    if (finance.supersededByMessageFingerprint.isNullOrBlank()) {
        finance.supersededByTransactionId?.let { supersededId ->
            collectReferencedProviderId(
                CanonicalMessageIdCodec.parseTransactionId(supersededId),
                referencedSmsProviderIds,
                referencedMmsProviderIds,
            )
        }
    }
    if (finance.matchedMandateMessageFingerprint.isNullOrBlank()) {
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
    if (!existingFingerprint.isNullOrBlank()) {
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
    if (!reminder.sourceMessageFingerprint.isNullOrBlank()) return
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
