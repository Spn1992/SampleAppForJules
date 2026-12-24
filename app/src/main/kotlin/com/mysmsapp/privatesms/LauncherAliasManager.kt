package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.security.LauncherAliasPreferencesStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over [PackageManager] component enable/disable calls so [LauncherAliasManager]
 * ordering and startup reconciliation can be deterministically verified in unit tests.
 */
internal interface LauncherComponentController {
    fun getComponentEnabledSetting(componentName: ComponentName): Int

    fun setComponentEnabledSetting(
        componentName: ComponentName,
        newState: Int,
        flags: Int,
    )
}

internal class PackageManagerLauncherComponentController(
    private val packageManager: PackageManager,
) : LauncherComponentController {
    override fun getComponentEnabledSetting(componentName: ComponentName): Int = packageManager.getComponentEnabledSetting(componentName)

    override fun setComponentEnabledSetting(
        componentName: ComponentName,
        newState: Int,
        flags: Int,
    ) {
        packageManager.setComponentEnabledSetting(componentName, newState, flags)
    }
}

/**
 * Coordinates switching and startup reconciliation of manifest `<activity-alias>` launcher
 * entries targeting `.MainActivity`.
 *
 * Invariants:
 * 1. Always enables the target alias BEFORE disabling all other aliases so Android never observes
 *    zero enabled launcher entries.
 * 2. Always passes [PackageManager.DONT_KILL_APP] so switching never interrupts active SMS/MMS
 *    handling or drops `RoleManager.ROLE_SMS`.
 * 3. Persists the selected alias key in encrypted preferences ([LauncherAliasPreferencesStore])
 *    and reconciles component state on startup if an OEM restore or package update left multiple
 *    aliases enabled or none enabled.
 */
@Singleton
class LauncherAliasManager internal constructor(
    private val packageName: String,
    private val preferencesStore: LauncherAliasPreferencesStore,
    private val componentController: LauncherComponentController,
    private val aliasNamespace: String = DEFAULT_ALIAS_NAMESPACE,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferencesStore: LauncherAliasPreferencesStore,
    ) : this(
        packageName = context.packageName,
        preferencesStore = preferencesStore,
        componentController = PackageManagerLauncherComponentController(context.packageManager),
    )

    private val switchLock = Any()
    private val _selectedPreset = MutableStateFlow(LauncherIconPreset.DEFAULT)
    val selectedPreset: StateFlow<LauncherIconPreset> = _selectedPreset.asStateFlow()

    fun selectPreset(target: LauncherIconPreset): LauncherIconPreset =
        synchronized(switchLock) {
            preferencesStore.writeSelectedPreset(target)
            applySingleActiveAliasLocked(target)
            _selectedPreset.value = target
            target
        }

    fun reconcileOnStartup(): LauncherIconPreset =
        synchronized(switchLock) {
            val desired = preferencesStore.readSelectedPreset()
            val enabledAliases =
                LauncherIconPreset.entries.filter { preset ->
                    isAliasEffectivelyEnabled(preset)
                }
            if (enabledAliases != listOf(desired)) {
                applySingleActiveAliasLocked(desired)
            }
            _selectedPreset.value = desired
            desired
        }

    fun resetToDefaultForErasure(): LauncherIconPreset =
        synchronized(switchLock) {
            preferencesStore.clear()
            applySingleActiveAliasLocked(LauncherIconPreset.DEFAULT)
            _selectedPreset.value = LauncherIconPreset.DEFAULT
            LauncherIconPreset.DEFAULT
        }

    internal fun componentNameFor(preset: LauncherIconPreset): ComponentName =
        ComponentName(packageName, "$aliasNamespace${preset.aliasClassSuffix}")

    private fun isAliasEffectivelyEnabled(preset: LauncherIconPreset): Boolean {
        val state = componentController.getComponentEnabledSetting(componentNameFor(preset))
        return when (state) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> preset == LauncherIconPreset.DEFAULT
            else -> false
        }
    }

    private fun applySingleActiveAliasLocked(target: LauncherIconPreset) {
        // 1. Enable the target alias FIRST so Android never sees zero launcher entries.
        componentController.setComponentEnabledSetting(
            componentName = componentNameFor(target),
            newState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            flags = PackageManager.DONT_KILL_APP,
        )
        // 2. Disable every other alias AFTER the target alias is enabled.
        for (preset in LauncherIconPreset.entries) {
            if (preset == target) continue
            componentController.setComponentEnabledSetting(
                componentName = componentNameFor(preset),
                newState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                flags = PackageManager.DONT_KILL_APP,
            )
        }
    }

    companion object {
        internal const val DEFAULT_ALIAS_NAMESPACE = "com.mysmsapp.privatesms"
    }
}
