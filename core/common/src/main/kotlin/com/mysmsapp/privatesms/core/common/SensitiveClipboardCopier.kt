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

    private val defaultScheduler =
        ClipboardClearScheduler { delayMillis, action ->
            Handler(Looper.getMainLooper()).postDelayed(action, delayMillis)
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

    internal fun copyOtpInternal(
        context: Context,
        otpCode: String,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): Boolean =
        copyOtpWithResultInternal(
            context = context,
            otpCode = otpCode,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
            platform = platform,
        ).isSuccess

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

    @Suppress("LongParameterList")
    @JvmOverloads
    internal fun copyTextInternal(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): Boolean =
        copyTextWithResultInternal(
            context = context,
            label = label,
            text = text,
            isSensitive = isSensitive,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
            platform = platform,
        ).isSuccess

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
        return ClipboardCopyResult.Copied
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

    private fun clearIfMatchingText(
        clipboardManager: ClipboardManager,
        expectedText: String,
        platform: ClipboardPlatform,
    ) {
        val currentText =
            try {
                clipboardManager.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
            } catch (_: SecurityException) {
                return
            }

        if (currentText != expectedText) return

        try {
            if (platform.sdkInt >= Build.VERSION_CODES.P) {
                platform.clearPrimaryClip(clipboardManager)
            } else {
                clipboardManager.setPrimaryClip(platform.newPlainText("", ""))
            }
        } catch (_: SecurityException) {
            // Android 10+ background clipboard restrictions may block delayed clears; fail safely without logging.
        }
    }
}
