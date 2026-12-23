package com.mysmsapp.privatesms.core.model

/**
 * Curated neutral launcher icon disguise presets backed by manifest `<activity-alias>` entries
 * targeting `.MainActivity`.
 */
enum class LauncherIconPreset(
    val storageKey: String,
    val aliasClassSuffix: String,
) {
    DEFAULT(
        storageKey = "default",
        aliasClassSuffix = ".LauncherDefaultAlias",
    ),
    CALCULATOR(
        storageKey = "calculator",
        aliasClassSuffix = ".LauncherCalculatorAlias",
    ),
    NOTES(
        storageKey = "notes",
        aliasClassSuffix = ".LauncherNotesAlias",
    ),
    WEATHER(
        storageKey = "weather",
        aliasClassSuffix = ".LauncherWeatherAlias",
    ),
    ;

    companion object {
        fun fromStorageKey(key: String?): LauncherIconPreset = entries.firstOrNull { it.storageKey == key } ?: DEFAULT
    }
}
