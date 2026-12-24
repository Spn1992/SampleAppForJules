package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import java.util.Locale

/**
 * Validates incoming `content://` attachment URIs received on exported compose entry points
 * ([ComposeSmsEntryActivity] and [MainActivity]) before granting persistable permissions,
 * forwarding them, or reading them.
 *
 * Defends against:
 * - Non-`content://` schemes (`file://`, `android.resource://`, `http://`, etc.)
 * - Internal/private app content providers owned by this application
 * - Sensitive system provider authorities (`settings`, `com.android.providers.settings`,
 *   `sms`, `mms`, `mms-sms`, `contacts`, `com.android.contacts`)
 * - Authority `userInfo` spoofing (`content://attacker@com.example/...`)
 * - Path traversal segments (`..`, `.`, null bytes, backslashes, or percent-encoded equivalents)
 * - Unsolicited URIs delivered without `FLAG_GRANT_READ_URI_PERMISSION`
 */
internal object IncomingComposeUriValidator {
    private const val CONTENT_SCHEME = "content"
    private val BLOCKED_SYSTEM_AUTHORITIES =
        setOf(
            "settings",
            "com.android.providers.settings",
            "sms",
            "mms",
            "mms-sms",
            "contacts",
            "com.android.contacts",
        )
    private val FORBIDDEN_ENCODED_SEQUENCES =
        listOf(
            "%2e%2e",
            "%2f",
            "%5c",
            "%00",
        )

    fun filterValidIncomingAttachmentUris(
        context: Context,
        sourceIntent: Intent?,
        rawUris: List<String>,
        verifyProviderOwnership: Boolean = true,
    ): List<String> {
        if (sourceIntent == null || rawUris.isEmpty()) return emptyList()
        if ((sourceIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return emptyList()
        val ownPackage = context.packageName
        val pm = if (verifyProviderOwnership) runCatching { context.packageManager }.getOrNull() else null
        val providerOwnershipCache = if (pm != null) mutableMapOf<String, Boolean>() else null
        return rawUris
            .asSequence()
            .map { it.trim() }
            .filter {
                isValidContentAttachmentUri(
                    rawUri = it,
                    ownPackageName = ownPackage,
                    packageManager = pm,
                    providerOwnershipCache = providerOwnershipCache,
                )
            }.distinct()
            .toList()
    }

    fun isValidContentAttachmentUri(
        rawUri: String,
        ownPackageName: String = AppBrandConfig.DEFAULT_APPLICATION_ID,
        packageManager: PackageManager? = null,
        providerOwnershipCache: MutableMap<String, Boolean>? = null,
    ): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty() || containsControlOrWhitespace(trimmed)) return false
        val parsed = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        if (!parsed.scheme.equals(CONTENT_SCHEME, ignoreCase = true)) return false
        if (!parsed.userInfo.isNullOrEmpty()) return false
        val authority = parsed.authority?.trim().orEmpty()
        if (!isSafeAuthority(authority, ownPackageName, packageManager, providerOwnershipCache)) return false
        return isSafePath(parsed)
    }

    private fun isSafeAuthority(
        authority: String,
        ownPackageName: String,
        packageManager: PackageManager?,
        providerOwnershipCache: MutableMap<String, Boolean>?,
    ): Boolean {
        if (authority.isEmpty()) return false
        if (authority.contains('/') || authority.contains('\\') || authority.contains("..")) return false
        val normalizedAuthority = authority.lowercase(Locale.ROOT)
        val normalizedPackage = ownPackageName.trim().lowercase(Locale.ROOT)
        if (normalizedPackage.isNotEmpty() && isOwnPackageAuthority(normalizedAuthority, normalizedPackage)) {
            return false
        }
        if (normalizedAuthority in BLOCKED_SYSTEM_AUTHORITIES) return false
        if (packageManager != null) {
            val isOwnedBySelf =
                providerOwnershipCache?.getOrPut(normalizedAuthority) {
                    isProviderOwnedBySelf(packageManager, authority, normalizedPackage)
                } ?: isProviderOwnedBySelf(packageManager, authority, normalizedPackage)
            if (isOwnedBySelf) {
                return false
            }
        }
        return true
    }

    private fun isOwnPackageAuthority(
        normalizedAuthority: String,
        normalizedPackage: String,
    ): Boolean =
        normalizedAuthority == normalizedPackage ||
            normalizedAuthority.startsWith("$normalizedPackage.")

    private fun isProviderOwnedBySelf(
        packageManager: PackageManager,
        authority: String,
        normalizedPackage: String,
    ): Boolean {
        if (normalizedPackage.isEmpty()) return false
        val providerInfo =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.resolveContentProvider(
                        authority,
                        PackageManager.ComponentInfoFlags.of(0L),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.resolveContentProvider(authority, 0)
                }
            }.getOrNull() ?: return false
        return providerInfo.packageName.equals(normalizedPackage, ignoreCase = true)
    }

    private fun isSafePath(uri: Uri): Boolean {
        val encodedPath = uri.encodedPath.orEmpty().lowercase(Locale.ROOT)
        if (FORBIDDEN_ENCODED_SEQUENCES.any { encodedPath.contains(it) }) return false
        val decodedPath = uri.path.orEmpty()
        if (decodedPath.contains('\\') || decodedPath.contains('\u0000')) return false
        val segments = uri.pathSegments.orEmpty()
        if (segments.any { it == ".." || it == "." }) return false
        return true
    }

    private fun containsControlOrWhitespace(value: String): Boolean = value.any { ch -> ch.isISOControl() || ch.isWhitespace() }
}
