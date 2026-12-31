package com.mysmsapp.privatesms.core.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/**
 * Scheduler hook for delayed clipboard clearing, allowing deterministic unit testing.
 */
fun interface ClipboardClearScheduler {
    fun schedule(
        delayMillis: Long,
        action: () -> Unit,
    )
}

internal interface ClipboardPlatform {
    val sdkInt: Int

    fun newPlainText(
        label: String,
        text: String,
    ): ClipData

    fun applySensitiveExtra(clip: ClipData)

    fun clearPrimaryClip(clipboardManager: ClipboardManager)
}

private object AndroidClipboardPlatform : ClipboardPlatform {
    override val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    override fun newPlainText(
        label: String,
        text: String,
    ): ClipData = ClipData.newPlainText(label, text)

    override fun applySensitiveExtra(clip: ClipData) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
    }

    override fun clearPrimaryClip(clipboardManager: ClipboardManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboardManager.clearPrimaryClip()
        } else {
            clipboardManager.setPrimaryClip(newPlainText("", ""))
        }
    }
}

/**
 * Typed outcome of writing text to the Android system clipboard.
 */
sealed interface ClipboardCopyResult {
    val isSuccess: Boolean
        get() = this is Copied

    data object Copied : ClipboardCopyResult

    data object ClipboardUnavailable : ClipboardCopyResult

    data object SecurityDenied : ClipboardCopyResult

    data object Failed : ClipboardCopyResult
}

private class TrackedSensitiveEntry(
    val token: Long,
    val text: String,
    var cancelScheduledClear: (() -> Unit)? = null,
)

private class TrackedSensitiveClipboardStore {
    private val stateLock = Any()
    private var nextTrackingToken: Long = 0L
    private var trackedEntry: TrackedSensitiveEntry? = null

    fun register(text: String): TrackedSensitiveEntry {
        val (previousCancel, newEntry) =
            synchronized(stateLock) {
                val previous = trackedEntry
                val entry = TrackedSensitiveEntry(token = ++nextTrackingToken, text = text)
                trackedEntry = entry
                previous?.cancelScheduledClear to entry
            }
        runCatching { previousCancel?.invoke() }
        return newEntry
    }

    fun attachCancelHook(
        entryToken: Long,
        cancelHook: () -> Unit,
    ): Boolean =
        synchronized(stateLock) {
            val current = trackedEntry
            if (current != null && current.token == entryToken) {
                current.cancelScheduledClear = cancelHook
                true
            } else {
                false
            }
        }

    fun consumeIfMatching(entryToken: Long): String? =
        synchronized(stateLock) {
            val current = trackedEntry
            if (current != null && current.token == entryToken) {
                trackedEntry = null
                current.text
            } else {
                null
            }
        }

    fun consumeCurrent(): TrackedSensitiveEntry? =
        synchronized(stateLock) {
            val current = trackedEntry
            trackedEntry = null
            current
        }

    fun clearAll() {
        val previousCancel =
            synchronized(stateLock) {
                val previous = trackedEntry
                trackedEntry = null
                previous?.cancelScheduledClear
            }
        runCatching { previousCancel?.invoke() }
    }

    fun hasActiveEntry(): Boolean =
        synchronized(stateLock) {
            trackedEntry != null
        }
}

/**
 * Centralized clipboard writer that marks sensitive content (such as OTP codes, OTP messages, and
 * recovery keys) with [ClipDescription.EXTRA_IS_SENSITIVE] on Android 13+ (API 33+) so clipboard
 * previews hide sensitive characters (`SPEC.md` Section 4.4), and supports opt-in delayed
 * auto-clear for copied OTPs and sensitive text.
 *
 * Never logs clipboard text or OTP digits.
 */
object SensitiveClipboardCopier {
    const val OTP_CLIP_LABEL: String = "Verification code"
    private const val MILLIS_PER_SECOND: Long = 1_000L

    private val trackedStore = TrackedSensitiveClipboardStore()

    private val defaultScheduler =
        ClipboardClearScheduler { delayMillis, action ->
            Handler(Looper.getMainLooper()).postDelayed(action, delayMillis)
        }

    /**
     * Immediately clears the system clipboard if its current text still matches the active tracked
     * sensitive entry, cancels any pending delayed clear callback, and drops the in-memory
     * reference to the tracked sensitive text.
     *
     * Intended to be called synchronously from foreground manual Lock Now callbacks. Never logs
     * or persists clipboard plaintext and catches [SecurityException] / [RuntimeException] safely.
     */
    fun clearTrackedSensitiveClipboard(context: Context): Boolean =
        clearTrackedSensitiveClipboardInternal(
            context = context,
            platform = AndroidClipboardPlatform,
        )

    @Suppress("TooGenericExceptionCaught")
    internal fun clearTrackedSensitiveClipboardInternal(
        context: Context,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): Boolean {
        val entry = trackedStore.consumeCurrent() ?: return false
        runCatching { entry.cancelScheduledClear?.invoke() }

        val clipboardManager =
            try {
                context.getSystemService(ClipboardManager::class.java)
            } catch (_: SecurityException) {
                return false
            } catch (_: RuntimeException) {
                return false
            } ?: return false

        return clearIfMatchingText(
            clipboardManager = clipboardManager,
            expectedText = entry.text,
            platform = platform,
        )
    }

    internal fun hasTrackedSensitiveEntryForTest(): Boolean = trackedStore.hasActiveEntry()

    internal fun resetTrackedSensitiveEntryForTest() {
        trackedStore.clearAll()
    }

    @JvmOverloads
    fun copyOtp(
        context: Context,
        otpCode: String,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
    ): Boolean =
        copyOtpWithResult(
            context = context,
            otpCode = otpCode,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
        ).isSuccess

    @JvmOverloads
    fun copyOtpWithResult(
        context: Context,
        otpCode: String,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
    ): ClipboardCopyResult =
        copyOtpWithResultInternal(
            context = context,
            otpCode = otpCode,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
            platform = AndroidClipboardPlatform,
        )

    @Suppress("LongParameterList")
    @JvmOverloads
    fun copyText(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
    ): Boolean =
        copyTextWithResult(
            context = context,
            label = label,
            text = text,
            isSensitive = isSensitive,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
        ).isSuccess

    @Suppress("LongParameterList")
    @JvmOverloads
    fun copyTextWithResult(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
    ): ClipboardCopyResult =
        copyTextWithResultInternal(
            context = context,
            label = label,
            text = text,
            isSensitive = isSensitive,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
            platform = AndroidClipboardPlatform,
        )

    internal fun copyOtpWithResultInternal(
        context: Context,
        otpCode: String,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): ClipboardCopyResult =
        copyTextWithResultInternal(
            context = context,
            label = OTP_CLIP_LABEL,
            text = otpCode,
            isSensitive = true,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
            platform = platform,
        )

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    @JvmOverloads
    internal fun copyTextWithResultInternal(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): ClipboardCopyResult {
        val clipboardManager =
            try {
                context.getSystemService(ClipboardManager::class.java)
            } catch (_: SecurityException) {
                return ClipboardCopyResult.SecurityDenied
            } catch (_: RuntimeException) {
                return ClipboardCopyResult.Failed
            } ?: return ClipboardCopyResult.ClipboardUnavailable

        val result =
            copyTextToManager(
                clipboardManager = clipboardManager,
                label = label,
                text = text,
                isSensitive = isSensitive,
                platform = platform,
            )
        if (!result.isSuccess) return result

        if (isSensitive) {
            val trackedEntry = trackedStore.register(text = text)
            if (autoClearDelaySeconds > 0) {
                val delayMillis = autoClearDelaySeconds.toLong() * MILLIS_PER_SECOND
                scheduleSensitiveClear(
                    trackedStore = trackedStore,
                    defaultScheduler = defaultScheduler,
                    entryToken = trackedEntry.token,
                    delayMillis = delayMillis,
                    clipboardManager = clipboardManager,
                    clearScheduler = clearScheduler,
                    platform = platform,
                )
            }
        } else {
            trackedStore.clearAll()
            if (autoClearDelaySeconds > 0) {
                val delayMillis = autoClearDelaySeconds.toLong() * MILLIS_PER_SECOND
                clearScheduler.schedule(delayMillis) {
                    clearIfMatchingText(
                        clipboardManager = clipboardManager,
                        expectedText = text,
                        platform = platform,
                    )
                }
            }
        }
        return ClipboardCopyResult.Copied
    }
}

@Suppress("LongParameterList")
private fun scheduleSensitiveClear(
    trackedStore: TrackedSensitiveClipboardStore,
    defaultScheduler: ClipboardClearScheduler,
    entryToken: Long,
    delayMillis: Long,
    clipboardManager: ClipboardManager,
    clearScheduler: ClipboardClearScheduler,
    platform: ClipboardPlatform,
) {
    val clearAction = {
        trackedStore.consumeIfMatching(entryToken)?.let { expectedText ->
            clearIfMatchingText(
                clipboardManager = clipboardManager,
                expectedText = expectedText,
                platform = platform,
            )
        }
        Unit
    }
    if (clearScheduler === defaultScheduler) {
        val handler = Handler(Looper.getMainLooper())
        val runnable = Runnable { clearAction() }
        if (trackedStore.attachCancelHook(entryToken) { handler.removeCallbacks(runnable) }) {
            handler.postDelayed(runnable, delayMillis)
        }
    } else {
        clearScheduler.schedule(delayMillis, clearAction)
    }
}

@Suppress("TooGenericExceptionCaught")
private fun copyTextToManager(
    clipboardManager: ClipboardManager,
    label: String,
    text: String,
    isSensitive: Boolean,
    platform: ClipboardPlatform,
): ClipboardCopyResult =
    try {
        val clip = platform.newPlainText(label, text)
        if (isSensitive && platform.sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            platform.applySensitiveExtra(clip)
        }
        clipboardManager.setPrimaryClip(clip)
        ClipboardCopyResult.Copied
    } catch (_: SecurityException) {
        ClipboardCopyResult.SecurityDenied
    } catch (_: RuntimeException) {
        ClipboardCopyResult.Failed
    }

@Suppress("TooGenericExceptionCaught")
private fun clearIfMatchingText(
    clipboardManager: ClipboardManager,
    expectedText: String,
    platform: ClipboardPlatform,
): Boolean {
    val currentText =
        try {
            clipboardManager.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        } catch (_: SecurityException) {
            return false
        } catch (_: RuntimeException) {
            return false
        }

    if (currentText != expectedText) return false

    return try {
        if (platform.sdkInt >= Build.VERSION_CODES.P) {
            platform.clearPrimaryClip(clipboardManager)
        } else {
            clipboardManager.setPrimaryClip(platform.newPlainText("", ""))
        }
        true
    } catch (_: SecurityException) {
        // Android 10+ background clipboard restrictions may block delayed clears; fail safely without logging.
        false
    } catch (_: RuntimeException) {
        false
    }
}
