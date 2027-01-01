package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

private const val DEFAULT_MAX_BATCHED_CHANGE_URIS = 32

private val SINGLE_ROW_CHANGE_BOX_SEGMENTS =
    setOf(
        "inbox",
        "sent",
        "outbox",
        "draft",
        "drafts",
        "failed",
        "queued",
    )

/**
 * Protocol identified from a single-row TelephonyProvider change URI.
 */
enum class TelephonyUriProtocol {
    SMS,
    MMS,
}

/**
 * Classification of a raw TelephonyProvider [ContentObserver] change URI.
 */
sealed interface ParsedTelephonyChangeUri {
    /** Single-row SMS or MMS URI such as `content://sms/42` or `content://mms/inbox/9`. */
    data class SingleMessage(
        val protocol: TelephonyUriProtocol,
        val providerId: Long,
        val rawUri: String,
    ) : ParsedTelephonyChangeUri

    /** Thread-scoped URI such as `content://sms/conversations/15` or `content://mms-sms/conversations/15`. */
    data class ThreadScoped(
        val threadId: Long,
        val rawUri: String,
    ) : ParsedTelephonyChangeUri

    /** Null, collection root (`content://sms`, `content://mms`, `content://mms-sms`), or unrecognized URI. */
    data object Coarse : ParsedTelephonyChangeUri
}

/**
 * Debounced batch of TelephonyProvider SMS/MMS change notifications.
 *
 * - [Coarse] indicates at least one unscoped/unrecognized URI or an oversized burst; consumers
 *   must treat it as potentially affecting any thread.
 * - [Targeted] contains a bounded, deduplicated list of specific single-row or thread-scoped URIs.
 */
sealed interface TelephonyChangeBatch {
    data object Coarse : TelephonyChangeBatch

    data class Targeted(
        val uris: List<String>,
    ) : TelephonyChangeBatch
}

/**
 * Parses a raw TelephonyProvider change URI into a [ParsedTelephonyChangeUri].
 */
fun parseTelephonyChangeUri(rawUri: String?): ParsedTelephonyChangeUri {
    if (rawUri.isNullOrBlank()) return ParsedTelephonyChangeUri.Coarse
    val uri = runCatching { rawUri.toUri() }.getOrNull() ?: return ParsedTelephonyChangeUri.Coarse
    if (uri.scheme != "content") return ParsedTelephonyChangeUri.Coarse
    val segments = uri.pathSegments ?: return ParsedTelephonyChangeUri.Coarse
    return when (uri.authority) {
        "sms" -> parseSmsSegments(segments, rawUri)
        "mms" -> parseMmsSegments(segments, rawUri)
        "mms-sms" -> parseMmsSmsSegments(segments, rawUri)
        else -> ParsedTelephonyChangeUri.Coarse
    }
}

private fun parseSmsSegments(
    segments: List<String>,
    rawUri: String,
): ParsedTelephonyChangeUri =
    when (segments.size) {
        1 -> {
            val id = segments[0].toLongOrNull()?.takeIf { it > 0L }
            if (id != null) {
                ParsedTelephonyChangeUri.SingleMessage(TelephonyUriProtocol.SMS, id, rawUri)
            } else {
                ParsedTelephonyChangeUri.Coarse
            }
        }
        2 -> {
            val secondId = segments[1].toLongOrNull()?.takeIf { it > 0L }
            when {
                secondId == null -> ParsedTelephonyChangeUri.Coarse
                segments[0] in SINGLE_ROW_CHANGE_BOX_SEGMENTS ->
                    ParsedTelephonyChangeUri.SingleMessage(TelephonyUriProtocol.SMS, secondId, rawUri)
                segments[0] == "conversations" ->
                    ParsedTelephonyChangeUri.ThreadScoped(secondId, rawUri)
                else -> ParsedTelephonyChangeUri.Coarse
            }
        }
        else -> ParsedTelephonyChangeUri.Coarse
    }

private fun parseMmsSegments(
    segments: List<String>,
    rawUri: String,
): ParsedTelephonyChangeUri =
    when (segments.size) {
        1 -> {
            val id = segments[0].toLongOrNull()?.takeIf { it > 0L }
            if (id != null) {
                ParsedTelephonyChangeUri.SingleMessage(TelephonyUriProtocol.MMS, id, rawUri)
            } else {
                ParsedTelephonyChangeUri.Coarse
            }
        }
        2 -> {
            val id = segments[1].toLongOrNull()?.takeIf { it > 0L }
            if (id != null && segments[0] in SINGLE_ROW_CHANGE_BOX_SEGMENTS) {
                ParsedTelephonyChangeUri.SingleMessage(TelephonyUriProtocol.MMS, id, rawUri)
            } else {
                ParsedTelephonyChangeUri.Coarse
            }
        }
        else -> ParsedTelephonyChangeUri.Coarse
    }

private fun parseMmsSmsSegments(
    segments: List<String>,
    rawUri: String,
): ParsedTelephonyChangeUri {
    if (segments.size != 2 || segments[0] != "conversations") {
        return ParsedTelephonyChangeUri.Coarse
    }
    val threadId = segments[1].toLongOrNull()?.takeIf { it > 0L } ?: return ParsedTelephonyChangeUri.Coarse
    return ParsedTelephonyChangeUri.ThreadScoped(threadId, rawUri)
}

/**
 * Thread-safe bounded batcher that coalesces bursts of [TelephonyChangeBatch] events or raw URIs
 * into either a bounded [TelephonyChangeBatch.Targeted] list or [TelephonyChangeBatch.Coarse].
 */
class TelephonyChangeUriBatcher(
    private val maxBatchedUris: Int = DEFAULT_MAX_BATCHED_CHANGE_URIS,
) {
    private val lock = Any()
    private val pendingUris = LinkedHashSet<String>()
    private var escalateToCoarse: Boolean = false

    fun recordUri(rawUri: String?) {
        val parsed = parseTelephonyChangeUri(rawUri)
        synchronized(lock) {
            if (escalateToCoarse) return
            when (parsed) {
                ParsedTelephonyChangeUri.Coarse -> {
                    escalateToCoarse = true
                    pendingUris.clear()
                }
                is ParsedTelephonyChangeUri.SingleMessage -> addUriLocked(parsed.rawUri)
                is ParsedTelephonyChangeUri.ThreadScoped -> addUriLocked(parsed.rawUri)
            }
        }
    }

    fun recordBatch(batch: TelephonyChangeBatch) {
        synchronized(lock) {
            if (escalateToCoarse) return
            when (batch) {
                TelephonyChangeBatch.Coarse -> {
                    escalateToCoarse = true
                    pendingUris.clear()
                }
                is TelephonyChangeBatch.Targeted -> {
                    for (uri in batch.uris) {
                        if (escalateToCoarse) break
                        if (parseTelephonyChangeUri(uri) == ParsedTelephonyChangeUri.Coarse) {
                            escalateToCoarse = true
                            pendingUris.clear()
                            break
                        }
                        addUriLocked(uri)
                    }
                }
            }
        }
    }

    fun drain(): TelephonyChangeBatch? =
        synchronized(lock) {
            val result =
                when {
                    escalateToCoarse -> TelephonyChangeBatch.Coarse
                    pendingUris.isNotEmpty() -> TelephonyChangeBatch.Targeted(pendingUris.toList())
                    else -> null
                }
            escalateToCoarse = false
            pendingUris.clear()
            result
        }

    fun clear() {
        synchronized(lock) {
            escalateToCoarse = false
            pendingUris.clear()
        }
    }

    private fun addUriLocked(uri: String) {
        pendingUris += uri
        if (pendingUris.size > maxBatchedUris) {
            escalateToCoarse = true
            pendingUris.clear()
        }
    }
}

/**
 * Conflates upstream [TelephonyChangeBatch] emissions without dropping earlier URIs while a
 * downstream collector is busy: overlapping batches are merged via [TelephonyChangeUriBatcher].
 */
fun Flow<TelephonyChangeBatch>.conflateTelephonyChangeBatches(): Flow<TelephonyChangeBatch> =
    channelFlow {
        val batcher = TelephonyChangeUriBatcher()
        val signal = Channel<Unit>(Channel.CONFLATED)
        val collectorJob =
            launch {
                collect { batch ->
                    batcher.recordBatch(batch)
                    signal.trySend(Unit)
                }
                signal.close()
            }
        try {
            for (ignored in signal) {
                val drained = batcher.drain()
                if (drained != null) {
                    send(drained)
                }
            }
        } finally {
            collectorJob.cancel()
            batcher.clear()
        }
    }.buffer(Channel.RENDEZVOUS)

/**
 * Process-wide singleton that maintains a single [ContentObserver] registration on
 * [Telephony.Sms.CONTENT_URI] and [Telephony.Mms.CONTENT_URI] shared across app-level
 * reconciliation (`MainActivity`) and live conversation observation (`AndroidTelephonyThreadRepository`).
 *
 * The underlying [ContentObserver] is registered lazily when the first listener subscribes and
 * unregistered automatically when the last listener closes.
 */
@Singleton
class SharedTelephonyContentObserver
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val lock = Any()
        private val listeners = LinkedHashSet<(Uri?) -> Unit>()
        private var contentObserver: ContentObserver? = null
        private var isRegistered: Boolean = false

        fun registerListener(listener: (Uri?) -> Unit): AutoCloseable {
            synchronized(lock) {
                listeners.add(listener)
                if (contentObserver == null) {
                    registerUnderlyingObserverLocked()
                }
            }
            val closed = AtomicBoolean(false)
            return AutoCloseable {
                if (closed.compareAndSet(false, true)) {
                    unregisterListener(listener)
                }
            }
        }

        internal fun activeListenerCount(): Int = synchronized(lock) { listeners.size }

        private fun unregisterListener(listener: (Uri?) -> Unit) {
            val observerToUnregister: ContentObserver?
            val shouldUnregister: Boolean
            synchronized(lock) {
                listeners.remove(listener)
                if (listeners.isEmpty()) {
                    observerToUnregister = contentObserver
                    shouldUnregister = isRegistered
                    contentObserver = null
                    isRegistered = false
                } else {
                    observerToUnregister = null
                    shouldUnregister = false
                }
            }
            if (observerToUnregister != null && shouldUnregister) {
                runCatching {
                    context.contentResolver.unregisterContentObserver(observerToUnregister)
                }.getOrNull()
            }
        }

        private fun registerUnderlyingObserverLocked() {
            val observer =
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        onChange(selfChange, null)
                    }

                    override fun onChange(
                        selfChange: Boolean,
                        uri: Uri?,
                    ) {
                        val snapshot = synchronized(lock) { listeners.toList() }
                        for (activeListener in snapshot) {
                            activeListener(uri)
                        }
                    }
                }
            val smsRegistered =
                runCatching {
                    context.contentResolver.registerContentObserver(
                        Telephony.Sms.CONTENT_URI,
                        true,
                        observer,
                    )
                    true
                }.getOrDefault(false)
            val mmsRegistered =
                runCatching {
                    context.contentResolver.registerContentObserver(
                        Telephony.Mms.CONTENT_URI,
                        true,
                        observer,
                    )
                    true
                }.getOrDefault(false)
            contentObserver = observer
            isRegistered = smsRegistered || mmsRegistered
        }
    }
