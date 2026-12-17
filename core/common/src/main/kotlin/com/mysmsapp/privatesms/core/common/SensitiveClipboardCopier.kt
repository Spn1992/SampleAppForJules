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
 * Centralized clipboard writer that marks sensitive content (such as OTP codes and OTP messages)
 * with [ClipDescription.EXTRA_IS_SENSITIVE] on Android 13+ (API 33+) so clipboard previews hide
 * sensitive digits (`SPEC.md` Section 4.4), and supports opt-in delayed auto-clear for copied OTPs.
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
        copyOtpInternal(
            context = context,
            otpCode = otpCode,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
            platform = AndroidClipboardPlatform,
        )

    fun copyText(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
    ): Boolean =
        copyTextInternal(
            context = context,
            label = label,
            text = text,
            isSensitive = isSensitive,
            platform = AndroidClipboardPlatform,
        )

    internal fun copyOtpInternal(
        context: Context,
        otpCode: String,
        autoClearDelaySeconds: Int = 0,
        clearScheduler: ClipboardClearScheduler = defaultScheduler,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): Boolean {
        val clipboardManager = context.getSystemService(ClipboardManager::class.java) ?: return false
        val copied =
            copyTextToManager(
                clipboardManager = clipboardManager,
                label = OTP_CLIP_LABEL,
                text = otpCode,
                isSensitive = true,
                platform = platform,
            )
        if (!copied) return false

        if (autoClearDelaySeconds > 0) {
            val delayMillis = autoClearDelaySeconds.toLong() * MILLIS_PER_SECOND
            clearScheduler.schedule(delayMillis) {
                clearIfMatchingOtp(
                    clipboardManager = clipboardManager,
                    expectedOtp = otpCode,
                    platform = platform,
                )
            }
        }
        return true
    }

    internal fun copyTextInternal(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
        platform: ClipboardPlatform = AndroidClipboardPlatform,
    ): Boolean {
        val clipboardManager = context.getSystemService(ClipboardManager::class.java) ?: return false
        return copyTextToManager(
            clipboardManager = clipboardManager,
            label = label,
            text = text,
            isSensitive = isSensitive,
            platform = platform,
        )
    }

    private fun copyTextToManager(
        clipboardManager: ClipboardManager,
        label: String,
        text: String,
        isSensitive: Boolean,
        platform: ClipboardPlatform,
    ): Boolean {
        val clip = platform.newPlainText(label, text)
        if (isSensitive && platform.sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            platform.applySensitiveExtra(clip)
        }
        clipboardManager.setPrimaryClip(clip)
        return true
    }

    private fun clearIfMatchingOtp(
        clipboardManager: ClipboardManager,
        expectedOtp: String,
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

        if (currentText != expectedOtp) return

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
