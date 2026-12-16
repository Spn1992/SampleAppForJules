package com.mysmsapp.privatesms.core.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Centralized clipboard writer that marks sensitive content (such as OTP codes and OTP messages)
 * with [ClipDescription.EXTRA_IS_SENSITIVE] on Android 13+ (API 33+) so clipboard previews hide
 * sensitive digits (`SPEC.md` Section 4.4).
 *
 * Never logs clipboard text or OTP digits.
 */
object SensitiveClipboardCopier {
    const val OTP_CLIP_LABEL: String = "Verification code"

    fun copyOtp(
        context: Context,
        otpCode: String,
    ): Boolean =
        copyText(
            context = context,
            label = OTP_CLIP_LABEL,
            text = otpCode,
            isSensitive = true,
        )

    fun copyText(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean,
    ): Boolean {
        val clipboardManager = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(label, text)
        if (isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        clipboardManager.setPrimaryClip(clip)
        return true
    }
}
