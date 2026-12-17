package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import org.json.JSONArray

data class OpenSourceLicenseEntry(
    val name: String,
    val coordinate: String,
    val license: String,
)

object SettingsLegalContent {
    private val CANDIDATE_LICENSEE_ASSET_PATHS =
        listOf(
            "app/cash/licensee/artifacts.json",
            "licensee/artifacts.json",
            "artifacts.json",
        )

    fun privacyPolicySections(): List<Pair<String, String>> =
        listOf(
            "100% Offline-First Operation" to
                "MySMSApp works 100% offline in both the offline and standard distribution flavors. " +
                "All message classification, smart sorting, spam filtering, OTP extraction, reminders, " +
                "and financial passbook summaries run strictly on-device with zero analytics, zero ads, " +
                "and zero telemetry servers.",
            "Android System SMS Provider Notice" to
                "MySMSApp does NOT encrypt the Android system SMS/MMS provider (TelephonyProvider). " +
                "Standard SMS and MMS messages stored in Android's system provider remain managed by Android " +
                "so carrier delivery and switching default SMS apps continue to work. App-managed data " +
                "(classifications, rules, Private Vault entries, Recycle Bin copies, and Passbook records) " +
                "is encrypted locally in SQLCipher.",
            "Optional Cloud Backup (Standard Flavor Only)" to
                "The offline flavor has no INTERNET permission and cannot make any network requests. " +
                "In the standard flavor, network access is used solely if you explicitly sign in to " +
                "Google Drive to upload or restore end-to-end encrypted (.psmsbak) backup archives.",
            "Diagnostics & Redacted Logs" to
                "When you copy or export diagnostics, all message bodies, OTPs, phone numbers, sender " +
                "headers, currency amounts, and recovery keys are automatically scrubbed before export.",
        )

    fun loadOpenSourceLicenses(context: Context): List<OpenSourceLicenseEntry> {
        for (assetPath in CANDIDATE_LICENSEE_ASSET_PATHS) {
            val parsed =
                runCatching {
                    context.assets.open(assetPath).bufferedReader().use { reader ->
                        parseLicenseeArtifactsJson(reader.readText())
                    }
                }.getOrNull()
            if (!parsed.isNullOrEmpty()) {
                return parsed
            }
        }
        return fallbackOpenSourceLicenses()
    }

    internal fun parseLicenseeArtifactsJson(rawJson: String): List<OpenSourceLicenseEntry> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val array = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
        val entries = ArrayList<OpenSourceLicenseEntry>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val groupId = item.optString("groupId").trim()
            val artifactId = item.optString("artifactId").trim()
            val version = item.optString("version").trim()
            val name = item.optString("name").trim().ifEmpty { artifactId.ifEmpty { groupId } }
            val coordinate = listOf(groupId, artifactId, version).filter { it.isNotEmpty() }.joinToString(":")
            val spdxLicenses = item.optJSONArray("spdxLicenses")
            val unknownLicenses = item.optJSONArray("unknownLicenses")
            val licenseName =
                extractFirstLicenseName(spdxLicenses)
                    ?: extractFirstLicenseName(unknownLicenses)
                    ?: "Open-Source License"
            if (name.isNotEmpty()) {
                entries +=
                    OpenSourceLicenseEntry(
                        name = name,
                        coordinate = coordinate,
                        license = licenseName,
                    )
            }
        }
        return entries.sortedBy { it.name.lowercase() }
    }

    private fun extractFirstLicenseName(array: JSONArray?): String? {
        if (array == null || array.length() == 0) return null
        val first = array.optJSONObject(0) ?: return null
        return first.optString("name").trim().ifEmpty {
            first.optString("identifier").trim().ifEmpty { null }
        }
    }

    fun fallbackOpenSourceLicenses(): List<OpenSourceLicenseEntry> =
        listOf(
            OpenSourceLicenseEntry(
                name = "AndroidX Jetpack & Compose",
                coordinate = "androidx.*",
                license = "Apache License 2.0",
            ),
            OpenSourceLicenseEntry(
                name = "Kotlin & Kotlinx Coroutines / Serialization",
                coordinate = "org.jetbrains.kotlin / org.jetbrains.kotlinx",
                license = "Apache License 2.0",
            ),
            OpenSourceLicenseEntry(
                name = "SQLCipher for Android",
                coordinate = "net.zetetic:sqlcipher-android",
                license = "BSD-3-Clause",
            ),
            OpenSourceLicenseEntry(
                name = "Dagger Hilt",
                coordinate = "com.google.dagger:hilt-android",
                license = "Apache License 2.0",
            ),
            OpenSourceLicenseEntry(
                name = "OkHttp (Standard Flavor Only)",
                coordinate = "com.squareup.okhttp3:okhttp",
                license = "Apache License 2.0",
            ),
        )
}
