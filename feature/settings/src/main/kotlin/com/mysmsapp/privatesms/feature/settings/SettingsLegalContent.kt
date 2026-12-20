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

    fun privacyPolicySections(context: Context): List<Pair<String, String>> =
        listOf(
            context.getString(R.string.settings_privacy_policy_offline_title) to
                context.getString(R.string.settings_privacy_policy_offline_body),
            context.getString(R.string.settings_privacy_policy_provider_title) to
                context.getString(R.string.settings_privacy_policy_provider_body),
            context.getString(R.string.settings_privacy_policy_cloud_title) to
                context.getString(R.string.settings_privacy_policy_cloud_body),
            context.getString(R.string.settings_privacy_policy_diagnostics_title) to
                context.getString(R.string.settings_privacy_policy_diagnostics_body),
        )

    fun loadOpenSourceLicenses(
        context: Context,
        offlineOnly: Boolean = BuildConfig.OFFLINE_ONLY,
    ): List<OpenSourceLicenseEntry> {
        val fallbackLicenseLabel = context.getString(R.string.settings_open_source_license_fallback)
        for (assetPath in CANDIDATE_LICENSEE_ASSET_PATHS) {
            val parsed =
                runCatching {
                    context.assets.open(assetPath).bufferedReader().use { reader ->
                        parseLicenseeArtifactsJson(
                            rawJson = reader.readText(),
                            fallbackLicenseLabel = fallbackLicenseLabel,
                        )
                    }
                }.getOrNull()
            if (!parsed.isNullOrEmpty()) {
                return parsed
            }
        }
        return fallbackOpenSourceLicenses(offlineOnly = offlineOnly)
    }

    internal fun parseLicenseeArtifactsJson(
        rawJson: String,
        fallbackLicenseLabel: String = "Open-Source License",
    ): List<OpenSourceLicenseEntry> {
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
                    ?: fallbackLicenseLabel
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
            first.optString("identifier").trim().ifEmpty {
                first.optString("url").trim().ifEmpty { null }
            }
        }
    }

    private val CORE_FALLBACK_OPEN_SOURCE_LICENSES: List<OpenSourceLicenseEntry> =
        listOf(
            OpenSourceLicenseEntry(
                name = "AndroidX Jetpack & Compose",
                coordinate = "androidx.*",
                license = "Apache License 2.0",
            ),
            OpenSourceLicenseEntry(
                name = "Argon2kt",
                coordinate = "com.lambdapioneer.argon2kt:argon2kt",
                license = "MIT / Apache License 2.0",
            ),
            OpenSourceLicenseEntry(
                name = "Bouncy Castle Provider",
                coordinate = "org.bouncycastle:bcprov-jdk18on",
                license = "Bouncy Castle Licence (MIT-style)",
            ),
            OpenSourceLicenseEntry(
                name = "Dagger Hilt",
                coordinate = "com.google.dagger:hilt-android",
                license = "Apache License 2.0",
            ),
            OpenSourceLicenseEntry(
                name = "Google Tink",
                coordinate = "com.google.crypto.tink:tink-android",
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
        )

    private val OKHTTP_FALLBACK_LICENSE =
        OpenSourceLicenseEntry(
            name = "OkHttp",
            coordinate = "com.squareup.okhttp3:okhttp",
            license = "Apache License 2.0",
        )

    fun fallbackOpenSourceLicenses(offlineOnly: Boolean = BuildConfig.OFFLINE_ONLY): List<OpenSourceLicenseEntry> =
        if (offlineOnly) {
            CORE_FALLBACK_OPEN_SOURCE_LICENSES
        } else {
            CORE_FALLBACK_OPEN_SOURCE_LICENSES + OKHTTP_FALLBACK_LICENSE
        }
}
