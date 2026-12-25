package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import java.util.Locale

data class Trai1909ReportItem(
    val reportId: String,
    val senderAddress: String,
    val normalizedSender: String,
    val complaintExcerpt: String,
    val dispatchedPayload: String,
    val status: Trai1909ReportStatus,
    val failureReason: String? = null,
    val carrierReferenceId: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val acknowledgedAtEpochMillis: Long? = null,
)

internal fun Trai1909ReportEntity.toDomain(): Trai1909ReportItem =
    Trai1909ReportItem(
        reportId = reportId,
        senderAddress = senderAddress,
        normalizedSender = normalizedSender,
        complaintExcerpt = complaintExcerpt,
        dispatchedPayload = dispatchedPayload,
        status = Trai1909ReportStatus.fromStorageValue(status),
        failureReason = failureReason,
        carrierReferenceId = carrierReferenceId,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        acknowledgedAtEpochMillis = acknowledgedAtEpochMillis,
    )

internal fun filterTrai1909Reports(
    reports: List<Trai1909ReportItem>,
    senderFilterQuery: String,
): List<Trai1909ReportItem> {
    val normalizedQuery = senderFilterQuery.trim().lowercase(Locale.ROOT)
    if (normalizedQuery.isEmpty()) return reports
    return reports.filter { item ->
        item.senderAddress.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            item.normalizedSender.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            item.complaintExcerpt.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            item.carrierReferenceId?.lowercase(Locale.ROOT)?.contains(normalizedQuery) == true
    }
}
