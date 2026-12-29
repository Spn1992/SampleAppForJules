package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.computeMetadataPrefixUpperBound
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.getLongOrDefault
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest

internal data class TelephonyWatermarkSummary(
    val count: Int,
    val maxId: Long,
    val maxDate: Long,
)

internal object StreamingDeviceBackupLightweightSupport {
    private val MMS_ID_PROJECTION = arrayOf(Telephony.Mms._ID)
    private val MMS_DATE_PROJECTION = arrayOf(Telephony.Mms._ID, Telephony.Mms.DATE)

    fun countTelephonyMmsMessages(
        contentResolver: ContentResolver,
        dateRangeFilter: ExportDateRangeFilter?,
    ): Int {
        if (dateRangeFilter == null || dateRangeFilter.isUnfiltered) {
            return queryMmsCursor(contentResolver, MMS_ID_PROJECTION)?.use { it.count } ?: 0
        }
        val cursor = queryMmsCursor(contentResolver, MMS_DATE_PROJECTION) ?: return 0
        return cursor.use { c ->
            val idCol = c.getColumnIndex(Telephony.Mms._ID)
            val dateCol = c.getColumnIndex(Telephony.Mms.DATE)
            var count = 0
            while (c.moveToNext()) {
                val pduId = if (idCol >= 0) c.getLongOrDefault(idCol, 0L) else 1L
                if (pduId <= 0L) continue
                val normalizedDate = EpochMillis.fromMmsProvider(c.getLongOrDefault(dateCol, 0L)).value
                if (dateRangeFilter.matches(normalizedDate)) {
                    count++
                }
            }
            count
        }
    }

    @Suppress("LongParameterList")
    suspend fun computeLightweightWatermark(
        contentResolver: ContentResolver,
        database: PrivateSmsDatabase,
        hasMmsGateway: Boolean,
        contentSelection: BackupContentSelection,
        loadSettings: suspend () -> Map<String, String>,
        capturedSmsSummary: TelephonyWatermarkSummary?,
        capturedMmsSummary: TelephonyWatermarkSummary?,
    ): String? {
        currentCoroutineContext().ensureActive()
        val smsSummary =
            capturedSmsSummary ?: queryBoundedTelephonyWatermark(
                contentResolver = contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                idCol = Telephony.Sms._ID,
                dateCol = Telephony.Sms.DATE,
                dateSentCol = Telephony.Sms.DATE_SENT,
                normalizeMmsDate = false,
            ) ?: return null
        val mmsSummary =
            if (!hasMmsGateway) {
                TelephonyWatermarkSummary(count = 0, maxId = 0L, maxDate = 0L)
            } else {
                capturedMmsSummary ?: queryBoundedTelephonyWatermark(
                    contentResolver = contentResolver,
                    uri = Telephony.Mms.CONTENT_URI,
                    idCol = Telephony.Mms._ID,
                    dateCol = Telephony.Mms.DATE,
                    dateSentCol = null,
                    normalizeMmsDate = true,
                ) ?: return null
            }

        val digest = MessageDigest.getInstance("SHA-256")
        digest.updateLightweightField("lightweight-watermark-v1")
        appendSelection(digest, contentSelection)
        appendFilteredSettings(digest, contentSelection, loadSettings)
        appendTelephonySummary(digest, "sms", smsSummary)
        appendTelephonySummary(digest, "mms", mmsSummary)
        appendRoomAggregates(digest, database, contentSelection)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("LongParameterList")
    internal fun queryBoundedTelephonyWatermark(
        contentResolver: ContentResolver,
        uri: Uri,
        idCol: String,
        dateCol: String,
        dateSentCol: String?,
        normalizeMmsDate: Boolean,
    ): TelephonyWatermarkSummary? =
        try {
            val count = queryProjectionOrFallback(contentResolver, uri, arrayOf(idCol))?.use { it.count } ?: 0
            if (count == 0) {
                TelephonyWatermarkSummary(count = 0, maxId = 0L, maxDate = 0L)
            } else {
                resolveBoundedOrScannedWatermark(
                    contentResolver = contentResolver,
                    uri = uri,
                    count = count,
                    idCol = idCol,
                    dateCol = dateCol,
                    dateSentCol = dateSentCol,
                    normalizeMmsDate = normalizeMmsDate,
                )
            }
        } catch (_: SecurityException) {
            null
        }

    @Suppress("LongParameterList")
    private fun resolveBoundedOrScannedWatermark(
        contentResolver: ContentResolver,
        uri: Uri,
        count: Int,
        idCol: String,
        dateCol: String,
        dateSentCol: String?,
        normalizeMmsDate: Boolean,
    ): TelephonyWatermarkSummary {
        val maxId = queryBoundedMaxLong(contentResolver, uri, idCol)
        val rawMaxDate = queryBoundedMaxLong(contentResolver, uri, dateCol)
        if (maxId == null || rawMaxDate == null) {
            return scanLightweightTelephonyWatermark(
                contentResolver = contentResolver,
                uri = uri,
                idCol = idCol,
                dateCol = dateCol,
                dateSentCol = dateSentCol,
                normalizeMmsDate = normalizeMmsDate,
            )
        }
        val normalizedMaxDate =
            when {
                normalizeMmsDate -> EpochMillis.fromMmsProvider(rawMaxDate).value
                rawMaxDate <= 0L && dateSentCol != null -> queryBoundedMaxLong(contentResolver, uri, dateSentCol) ?: 0L
                else -> rawMaxDate
            }
        return TelephonyWatermarkSummary(count = count, maxId = maxId, maxDate = normalizedMaxDate)
    }

    private fun queryBoundedMaxLong(
        contentResolver: ContentResolver,
        uri: Uri,
        column: String,
    ): Long? {
        val bundle =
            Bundle().apply {
                putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(column))
                putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
            }
        val boundedCursor =
            try {
                contentResolver.query(uri, arrayOf(column), bundle, null)
            } catch (_: IllegalArgumentException) {
                querySortLimitFallback(contentResolver, uri, column)
            } catch (_: UnsupportedOperationException) {
                querySortLimitFallback(contentResolver, uri, column)
            } ?: return null
        return boundedCursor.use { c ->
            if (c.count > 1) {
                null
            } else if (!c.moveToFirst()) {
                0L
            } else {
                val colIdx = c.getColumnIndex(column)
                if (colIdx < 0) null else c.getLongOrDefault(colIdx, 0L)
            }
        }
    }

    private fun querySortLimitFallback(
        contentResolver: ContentResolver,
        uri: Uri,
        column: String,
    ): Cursor? =
        try {
            contentResolver.query(uri, arrayOf(column), null, null, "$column DESC LIMIT 1")
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }

    @Suppress("LongParameterList")
    private fun scanLightweightTelephonyWatermark(
        contentResolver: ContentResolver,
        uri: Uri,
        idCol: String,
        dateCol: String,
        dateSentCol: String?,
        normalizeMmsDate: Boolean,
    ): TelephonyWatermarkSummary {
        val projection =
            if (dateSentCol != null) {
                arrayOf(idCol, dateCol, dateSentCol)
            } else {
                arrayOf(idCol, dateCol)
            }
        val cursor =
            queryProjectionOrFallback(contentResolver, uri, projection)
                ?: return TelephonyWatermarkSummary(count = 0, maxId = 0L, maxDate = 0L)
        return cursor.use { c ->
            val idIndex = c.getColumnIndex(idCol)
            val dateIndex = c.getColumnIndex(dateCol)
            val dateSentIndex = dateSentCol?.let { c.getColumnIndex(it) } ?: -1
            var count = 0
            var maxId = 0L
            var maxDate = 0L
            while (c.moveToNext()) {
                count++
                val id = c.getLongOrDefault(idIndex, 0L)
                if (id > maxId) maxId = id
                val rawDate = c.getLongOrDefault(dateIndex, 0L)
                val effectiveDate =
                    if (normalizeMmsDate) {
                        EpochMillis.fromMmsProvider(rawDate).value
                    } else if (rawDate > 0L) {
                        rawDate
                    } else {
                        c.getLongOrDefault(dateSentIndex, 0L)
                    }
                if (effectiveDate > maxDate) maxDate = effectiveDate
            }
            TelephonyWatermarkSummary(count = count, maxId = maxId, maxDate = maxDate)
        }
    }
}

private val THREAD_CUSTOMIZATION_PREFIXES =
    listOf(
        BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX,
        BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX,
        BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX,
        BackupSettingsAllowlist.CHAT_REPEAT_INTERVAL_KEY_PREFIX,
        BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX,
        BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX,
    )

private fun queryMmsCursor(
    contentResolver: ContentResolver,
    projection: Array<String>,
): Cursor? = queryProjectionOrFallback(contentResolver, Telephony.Mms.CONTENT_URI, projection)

private fun queryProjectionOrFallback(
    contentResolver: ContentResolver,
    uri: Uri,
    projection: Array<String>,
): Cursor? =
    try {
        contentResolver.query(uri, projection, null, null, null)
    } catch (_: IllegalArgumentException) {
        contentResolver.query(uri, null, null, null, null)
    }

private suspend fun appendRoomAggregates(
    digest: MessageDigest,
    database: PrivateSmsDatabase,
    contentSelection: BackupContentSelection,
) {
    if (contentSelection.includeRules) {
        currentCoroutineContext().ensureActive()
        val rulesDao = database.scopedMoveRuleDao()
        appendAggregate(digest, "scoped_move_rules", rulesDao.countAll(), rulesDao.getMaxUpdatedAt())
    }
    if (contentSelection.includeReminders) {
        currentCoroutineContext().ensureActive()
        val remindersDao = database.reminderScheduleDao()
        appendAggregate(digest, "reminders", remindersDao.countAll(), remindersDao.getMaxUpdatedAt())
    }
    if (contentSelection.includeFinance) {
        currentCoroutineContext().ensureActive()
        val passbookDao = database.passbookDao()
        appendAggregate(
            digest,
            "financial_transactions",
            passbookDao.countTransactions(),
            passbookDao.getMaxTransactionTimestampMillis(),
        )
    }
    currentCoroutineContext().ensureActive()
    val triageDao = database.threadTriageStateDao()
    appendAggregate(digest, "thread_triage_state", triageDao.countAll(), triageDao.getMaxUpdatedAt())
    currentCoroutineContext().ensureActive()
    appendCustomizationAggregate(digest, database.appMetadataDao())
}

private suspend fun appendCustomizationAggregate(
    digest: MessageDigest,
    dao: AppMetadataDao,
) {
    var totalCount = 0
    var maxUpdatedAt = 0L
    for (prefix in THREAD_CUSTOMIZATION_PREFIXES) {
        val agg =
            dao.getAggregateByKeyPrefixRange(
                prefixStart = prefix,
                prefixEnd = computeMetadataPrefixUpperBound(prefix),
            )
        totalCount += agg.rowCount
        if (agg.maxUpdatedAt > maxUpdatedAt) {
            maxUpdatedAt = agg.maxUpdatedAt
        }
    }
    appendAggregate(digest, "thread_customizations", totalCount, maxUpdatedAt)
}

private fun appendSelection(
    digest: MessageDigest,
    selection: BackupContentSelection,
) {
    digest.updateLightweightField("selection")
    digest.updateLightweightField(selection.includeMmsAttachments.toString())
    digest.updateLightweightField(selection.includeRules.toString())
    digest.updateLightweightField(selection.includeReminders.toString())
    digest.updateLightweightField(selection.includeFinance.toString())
    digest.updateLightweightField(selection.includeSettings.toString())
    digest.updateLightweightField(selection.dateRangePreset.name)
    digest.updateLightweightField(selection.customDateRangeStartEpochMs?.toString().orEmpty())
    digest.updateLightweightField(selection.customDateRangeEndEpochMs?.toString().orEmpty())
    digest.updateLightweightField(selection.includedThreadIds.sorted().joinToString(","))
}

private suspend fun appendFilteredSettings(
    digest: MessageDigest,
    contentSelection: BackupContentSelection,
    loadSettings: suspend () -> Map<String, String>,
) {
    digest.updateLightweightField("settings")
    if (!contentSelection.includeSettings && !contentSelection.includeFinance) return
    val filtered =
        BackupSettingsAllowlist
            .filterAllowed(loadSettings())
            .filterKeys { key ->
                if (key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS) {
                    contentSelection.includeFinance
                } else {
                    contentSelection.includeSettings
                }
            }
    for ((key, value) in filtered.toSortedMap()) {
        digest.updateLightweightField(key)
        digest.updateLightweightField(value)
    }
}

private fun appendTelephonySummary(
    digest: MessageDigest,
    tag: String,
    summary: TelephonyWatermarkSummary,
) {
    digest.updateLightweightField(tag)
    digest.updateLightweightField(summary.count.toString())
    digest.updateLightweightField(summary.maxId.toString())
    digest.updateLightweightField(summary.maxDate.toString())
}

private fun appendAggregate(
    digest: MessageDigest,
    tag: String,
    count: Int,
    maxTimestamp: Long,
) {
    digest.updateLightweightField(tag)
    digest.updateLightweightField(count.toString())
    digest.updateLightweightField(maxTimestamp.toString())
}

private fun MessageDigest.updateLightweightField(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    update("${bytes.size}:".toByteArray(Charsets.UTF_8))
    update(bytes)
}
