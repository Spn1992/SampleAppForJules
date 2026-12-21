package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.feature.backup.BackupExternalPreferencesContributor
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hilt multibound contributor bridging [ThemePreferenceStore] (`mysms_theme_prefs` DataStore)
 * into encrypted `PSMSBK01` backup export and restore without opening SQLCipher or coupling
 * `:feature:backup` to `:core:designsystem`.
 */
@Singleton
class ThemePreferenceBackupContributor
    @Inject
    constructor(
        private val themePreferenceStore: ThemePreferenceStore,
    ) : BackupExternalPreferencesContributor {
        override val managedKeys: Set<String> =
            setOf(
                KEY_THEME_PREFERENCE,
                KEY_DYNAMIC_COLOR,
            )

        override suspend fun exportPreferences(): Map<String, String> {
            val current = themePreferenceStore.currentThemeStateSync()
            return mapOf(
                KEY_THEME_PREFERENCE to current.themePreference.name,
                KEY_DYNAMIC_COLOR to current.dynamicColor.toString(),
            )
        }

        override suspend fun restorePreferences(preferences: Map<String, String>): Int {
            var restoredCount = 0

            val parsedTheme = preferences[KEY_THEME_PREFERENCE]?.let(::parseThemePreference)
            if (parsedTheme != null) {
                themePreferenceStore.setThemePreference(parsedTheme)
                restoredCount++
            }

            val parsedDynamicColor = preferences[KEY_DYNAMIC_COLOR]?.let(::parseBooleanStrict)
            if (parsedDynamicColor != null) {
                themePreferenceStore.setDynamicColor(parsedDynamicColor)
                restoredCount++
            }

            return restoredCount
        }

        companion object {
            const val KEY_THEME_PREFERENCE: String = "theme_preference"
            const val KEY_DYNAMIC_COLOR: String = "dynamic_color"

            fun parseThemePreference(raw: String): ThemePreference? {
                val normalized = raw.trim()
                if (normalized.isEmpty()) return null
                return ThemePreference.entries.firstOrNull { entry ->
                    entry.name.equals(normalized, ignoreCase = true)
                }
            }

            fun parseBooleanStrict(raw: String): Boolean? =
                raw
                    .trim()
                    .lowercase(Locale.US)
                    .toBooleanStrictOrNull()
        }
    }

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface BackupExternalPreferencesEntryPoint {
    fun externalPreferencesContributors(): Set<@JvmSuppressWildcards BackupExternalPreferencesContributor>

    fun themePreferenceStore(): ThemePreferenceStore
}
