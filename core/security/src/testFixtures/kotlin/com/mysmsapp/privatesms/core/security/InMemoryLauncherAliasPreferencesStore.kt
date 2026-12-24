package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.model.LauncherIconPreset

class InMemoryLauncherAliasPreferencesStore(
    initialPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    override val policy: LauncherAliasKeyPolicy = LauncherAliasKeyPolicy(),
) : LauncherAliasPreferencesStore {
    private val lock = Any()
    private var current: LauncherIconPreset = initialPreset

    override fun readSelectedPreset(): LauncherIconPreset = synchronized(lock) { current }

    override fun writeSelectedPreset(preset: LauncherIconPreset) {
        synchronized(lock) {
            current = preset
        }
    }

    override fun clear() {
        synchronized(lock) {
            current = LauncherIconPreset.DEFAULT
        }
    }
}
