package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import java.lang.ref.WeakReference

/**
 * Strictly PII-free persisted state for an in-flight multipart outbound SMS send tracker.
 *
 * Security invariant: NEVER store phone numbers, message bodies, or sender names in this model.
 */
data class PersistedSendTrackerState(
    val totalParts: Int,
    val succeededParts: Set<Int> = emptySet(),
    val failedParts: Set<Int> = emptySet(),
    val hasFailed: Boolean = false,
    val notifiedFailure: Boolean = false,
    val lastErrorCode: Int = 0,
    val carrierErrorCode: Int = 0,
    val failureReason: SmsSendFailureReason = SmsSendFailureReason.NONE,
)

/**
 * Strictly PII-free persisted state for an in-flight multipart outbound SMS delivery tracker.
 */
data class PersistedDeliveryTrackerState(
    val totalParts: Int,
    val deliveredParts: Set<Int> = emptySet(),
    val failedParts: Set<Int> = emptySet(),
    val hasFailed: Boolean = false,
)

/**
 * Durable store for in-flight multipart outbound SMS send and delivery callback trackers so
 * remaining carrier callbacks complete cleanly after background process death.
 */
@Suppress("TooManyFunctions")
interface OutboundSmsTrackerStore {
    fun loadAllSendTrackers(): Map<String, PersistedSendTrackerState>

    fun saveSendTracker(
        trackerKey: String,
        state: PersistedSendTrackerState,
    )

    fun removeSendTracker(trackerKey: String)

    fun loadAllDeliveryTrackers(): Map<String, PersistedDeliveryTrackerState>

    fun saveDeliveryTracker(
        trackerKey: String,
        state: PersistedDeliveryTrackerState,
    )

    fun removeDeliveryTracker(trackerKey: String)

    fun clearTracker(trackerKey: String) {
        removeSendTracker(trackerKey)
        removeDeliveryTracker(trackerKey)
    }

    fun saveSendFailure(
        trackerKey: String,
        details: SmsSendFailureDetails,
    ) = Unit

    fun loadSendFailure(trackerKey: String): SmsSendFailureDetails? = null

    fun removeSendFailure(trackerKey: String) = Unit

    fun saveMmsSendFailure(
        trackerKey: String,
        error: MmsUiErrorState,
    ) = Unit

    fun loadMmsSendFailure(trackerKey: String): MmsUiErrorState? = null

    fun removeMmsSendFailure(trackerKey: String) = Unit

    fun clearAll() = Unit
}

/**
 * `SharedPreferences`-backed [OutboundSmsTrackerStore] storing strictly PII-free part indices and
 * flags keyed by local `content://sms/...` URI. Uses asynchronous `apply()` (`edit(commit = false)`)
 * so in-memory `SharedPreferences` state updates immediately without stalling `Dispatchers.IO` on
 * per-part synchronous XML rewrites or `fsync`, while disk persistence flushes asynchronously via
 * Android `QueuedWork` (including across component lifecycle boundaries).
 */
@Suppress("TooManyFunctions")
class SharedPreferencesOutboundSmsTrackerStore(
    context: Context,
) : OutboundSmsTrackerStore {
    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences?
        get() = runCatching { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
    private val failurePrefs: SharedPreferences?
        get() = runCatching { appContext.getSharedPreferences(FAILURE_PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()

    init {
        val weakSelf = WeakReference(this)
        DatabaseDataErasureNotifier.registerListener {
            weakSelf.get()?.clearAll()
        }
    }

    override fun loadAllSendTrackers(): Map<String, PersistedSendTrackerState> {
        val entries = runCatching { prefs?.all }.getOrNull() ?: return emptyMap()
        val restored = LinkedHashMap<String, PersistedSendTrackerState>()
        for ((key, value) in entries) {
            if (!key.startsWith(SEND_KEY_PREFIX)) continue
            val raw = value as? String ?: continue
            val decoded = decodeSendState(raw) ?: continue
            restored[key.removePrefix(SEND_KEY_PREFIX)] = decoded
        }
        return restored
    }

    override fun saveSendTracker(
        trackerKey: String,
        state: PersistedSendTrackerState,
    ) {
        if (trackerKey.isBlank()) return
        runCatching {
            prefs?.edit(commit = false) {
                putString("$SEND_KEY_PREFIX$trackerKey", encodeSendState(state))
            }
        }
    }

    override fun removeSendTracker(trackerKey: String) {
        if (trackerKey.isBlank()) return
        runCatching {
            prefs?.edit(commit = false) {
                remove("$SEND_KEY_PREFIX$trackerKey")
            }
        }
    }

    override fun loadAllDeliveryTrackers(): Map<String, PersistedDeliveryTrackerState> {
        val entries = runCatching { prefs?.all }.getOrNull() ?: return emptyMap()
        val restored = LinkedHashMap<String, PersistedDeliveryTrackerState>()
        for ((key, value) in entries) {
            if (!key.startsWith(DELIVERY_KEY_PREFIX)) continue
            val raw = value as? String ?: continue
            val decoded = decodeDeliveryState(raw) ?: continue
            restored[key.removePrefix(DELIVERY_KEY_PREFIX)] = decoded
        }
        return restored
    }

    override fun saveDeliveryTracker(
        trackerKey: String,
        state: PersistedDeliveryTrackerState,
    ) {
        if (trackerKey.isBlank()) return
        runCatching {
            prefs?.edit(commit = false) {
                putString("$DELIVERY_KEY_PREFIX$trackerKey", encodeDeliveryState(state))
            }
        }
    }

    override fun removeDeliveryTracker(trackerKey: String) {
        if (trackerKey.isBlank()) return
        runCatching {
            prefs?.edit(commit = false) {
                remove("$DELIVERY_KEY_PREFIX$trackerKey")
            }
        }
    }

    override fun clearTracker(trackerKey: String) {
        if (trackerKey.isBlank()) return
        runCatching {
            prefs?.edit(commit = false) {
                remove("$SEND_KEY_PREFIX$trackerKey")
                remove("$DELIVERY_KEY_PREFIX$trackerKey")
            }
        }
    }

    override fun saveSendFailure(
        trackerKey: String,
        details: SmsSendFailureDetails,
    ) {
        if (trackerKey.isBlank()) return
        runCatching {
            failurePrefs?.edit(commit = false) {
                putString("$FAILURE_KEY_PREFIX$trackerKey", encodeFailureDetails(details))
            }
        }
    }

    override fun loadSendFailure(trackerKey: String): SmsSendFailureDetails? {
        if (trackerKey.isBlank()) return null
        val raw = runCatching { failurePrefs?.getString("$FAILURE_KEY_PREFIX$trackerKey", null) }.getOrNull() ?: return null
        return decodeFailureDetails(raw)
    }

    override fun removeSendFailure(trackerKey: String) {
        if (trackerKey.isBlank()) return
        runCatching {
            failurePrefs?.edit(commit = false) {
                remove("$FAILURE_KEY_PREFIX$trackerKey")
            }
        }
    }

    override fun saveMmsSendFailure(
        trackerKey: String,
        error: MmsUiErrorState,
    ) {
        if (trackerKey.isBlank()) return
        runCatching {
            failurePrefs?.edit(commit = false) {
                putString("$MMS_FAILURE_KEY_PREFIX$trackerKey", encodeMmsFailure(error))
            }
        }
    }

    override fun loadMmsSendFailure(trackerKey: String): MmsUiErrorState? {
        if (trackerKey.isBlank()) return null
        val raw = runCatching { failurePrefs?.getString("$MMS_FAILURE_KEY_PREFIX$trackerKey", null) }.getOrNull() ?: return null
        return decodeMmsFailure(raw)
    }

    override fun removeMmsSendFailure(trackerKey: String) {
        if (trackerKey.isBlank()) return
        runCatching {
            failurePrefs?.edit(commit = false) {
                remove("$MMS_FAILURE_KEY_PREFIX$trackerKey")
            }
        }
    }

    override fun clearAll() {
        runCatching {
            prefs?.edit(commit = false) { clear() }
        }
        runCatching {
            failurePrefs?.edit(commit = false) { clear() }
        }
    }

    companion object {
        const val PREFS_NAME: String = "privatesms_outbound_sms_trackers"
        const val FAILURE_PREFS_NAME: String = "privatesms_outbound_sms_failures"
        private const val SEND_KEY_PREFIX: String = "send_"
        private const val DELIVERY_KEY_PREFIX: String = "deliv_"
        private const val FAILURE_KEY_PREFIX: String = "fail_"
        private const val MMS_FAILURE_KEY_PREFIX: String = "mms_fail_"
        private const val FIELD_DELIMITER: String = "|"
        private const val ITEM_DELIMITER: String = ","
        private const val SEND_FIELD_COUNT: Int = 5
        private const val DELIVERY_FIELD_COUNT: Int = 4
        private const val FAILURE_FIELD_COUNT: Int = 3
        private const val MMS_FAILURE_FIELD_COUNT: Int = 3

        private fun encodeSendState(state: PersistedSendTrackerState): String =
            listOf(
                state.totalParts.coerceAtLeast(1).toString(),
                encodeIntSet(state.succeededParts),
                encodeIntSet(state.failedParts),
                if (state.hasFailed) "1" else "0",
                if (state.notifiedFailure) "1" else "0",
                state.lastErrorCode.toString(),
                state.carrierErrorCode.toString(),
                state.failureReason.name,
            ).joinToString(FIELD_DELIMITER)

        private fun decodeSendState(raw: String): PersistedSendTrackerState? {
            val parts = raw.split(FIELD_DELIMITER)
            if (parts.size < SEND_FIELD_COUNT) return null
            val totalParts = parts[0].toIntOrNull()?.takeIf { it >= 1 } ?: return null
            return PersistedSendTrackerState(
                totalParts = totalParts,
                succeededParts = decodeIntSet(parts[1]),
                failedParts = decodeIntSet(parts[2]),
                hasFailed = parts[3] == "1",
                notifiedFailure = parts[4] == "1",
                lastErrorCode = parts.getOrNull(5)?.toIntOrNull() ?: 0,
                carrierErrorCode = parts.getOrNull(6)?.toIntOrNull() ?: 0,
                failureReason = SmsSendFailureReason.fromStorageName(parts.getOrNull(7)),
            )
        }

        private fun encodeFailureDetails(details: SmsSendFailureDetails): String =
            listOf(
                details.reason.name,
                details.resultCode.toString(),
                details.carrierErrorCode.coerceAtLeast(0).toString(),
            ).joinToString(FIELD_DELIMITER)

        private fun decodeFailureDetails(raw: String): SmsSendFailureDetails? {
            val parts = raw.split(FIELD_DELIMITER)
            if (parts.size < FAILURE_FIELD_COUNT) return null
            val reason = SmsSendFailureReason.fromStorageName(parts[0])
            if (reason == SmsSendFailureReason.NONE) return null
            val resultCode = parts[1].toIntOrNull() ?: 0
            val carrierErrorCode = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: 0
            return SmsSendFailureDetails(
                reason = reason,
                resultCode = resultCode,
                carrierErrorCode = carrierErrorCode,
                suggestsAlternateSim = reason.suggestsAlternateSim,
                messageResId = reason.messageResId,
            )
        }

        private fun encodeMmsFailure(error: MmsUiErrorState): String =
            listOf(
                error.code.name,
                if (error.canRetry) "1" else "0",
                (error.httpStatusCode?.takeIf { it > 0 } ?: 0).toString(),
            ).joinToString(FIELD_DELIMITER)

        private fun decodeMmsFailure(raw: String): MmsUiErrorState? {
            val parts = raw.split(FIELD_DELIMITER)
            if (parts.size < MMS_FAILURE_FIELD_COUNT) return null
            val code = MmsErrorCode.entries.firstOrNull { it.name == parts[0] } ?: return null
            val canRetry = parts[1] == "1"
            val httpStatusCode = parts[2].toIntOrNull()?.takeIf { it > 0 }
            return MmsErrorMapper.fromPersistedCode(
                code = code,
                canRetry = canRetry,
                httpStatusCode = httpStatusCode,
            )
        }

        private fun encodeDeliveryState(state: PersistedDeliveryTrackerState): String =
            listOf(
                state.totalParts.coerceAtLeast(1).toString(),
                encodeIntSet(state.deliveredParts),
                encodeIntSet(state.failedParts),
                if (state.hasFailed) "1" else "0",
            ).joinToString(FIELD_DELIMITER)

        private fun decodeDeliveryState(raw: String): PersistedDeliveryTrackerState? {
            val parts = raw.split(FIELD_DELIMITER)
            if (parts.size < DELIVERY_FIELD_COUNT) return null
            val totalParts = parts[0].toIntOrNull()?.takeIf { it >= 1 } ?: return null
            return PersistedDeliveryTrackerState(
                totalParts = totalParts,
                deliveredParts = decodeIntSet(parts[1]),
                failedParts = decodeIntSet(parts[2]),
                hasFailed = parts[3] == "1",
            )
        }

        private fun encodeIntSet(values: Set<Int>): String = values.sorted().joinToString(ITEM_DELIMITER)

        private fun decodeIntSet(raw: String): Set<Int> {
            if (raw.isBlank()) return emptySet()
            return raw
                .split(ITEM_DELIMITER)
                .mapNotNull { it.toIntOrNull()?.takeIf { idx -> idx >= 0 } }
                .toSet()
        }
    }
}
