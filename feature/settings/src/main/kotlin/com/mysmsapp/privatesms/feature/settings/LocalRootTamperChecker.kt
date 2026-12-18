package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class RootTamperStatus(
    val isRiskDetected: Boolean = false,
    val indicators: List<String> = emptyList(),
)

/**
 * Pure-local, 100% offline, non-blocking root/tamper heuristic checker.
 * Never performs network calls and never blocks app usage.
 */
interface LocalRootTamperChecker {
    fun evaluate(): RootTamperStatus

    suspend fun evaluateAsync(): RootTamperStatus = evaluate()
}

@Singleton
class AndroidLocalRootTamperChecker
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : LocalRootTamperChecker {
        override fun evaluate(): RootTamperStatus =
            evaluateSignals(
                suBinaryExists = { path -> File(path).exists() },
                buildTags = Build.TAGS,
                isDebugBuild = BuildConfig.DEBUG,
                isAppFlagDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            )

        override suspend fun evaluateAsync(): RootTamperStatus = withContext(Dispatchers.IO) { evaluate() }

        companion object {
            val KNOWN_SU_PATHS: List<String> =
                listOf(
                    "/system/bin/su",
                    "/system/xbin/su",
                    "/sbin/su",
                    "/system/app/Superuser.apk",
                    "/data/local/su",
                    "/data/local/bin/su",
                    "/data/local/xbin/su",
                    "/su/bin/su",
                    "/magisk/.core/bin/su",
                )

            fun evaluateSignals(
                suBinaryExists: (String) -> Boolean,
                buildTags: String?,
                isDebugBuild: Boolean,
                isAppFlagDebuggable: Boolean,
            ): RootTamperStatus {
                val indicators = mutableListOf<String>()
                if (KNOWN_SU_PATHS.any { path -> runCatching { suBinaryExists(path) }.getOrDefault(false) }) {
                    indicators += "su_binary_present"
                }
                if (buildTags?.contains("test-keys", ignoreCase = true) == true) {
                    indicators += "test_keys_build"
                }
                if (!isDebugBuild && isAppFlagDebuggable) {
                    indicators += "debuggable_release_flag"
                }
                return RootTamperStatus(
                    isRiskDetected = indicators.isNotEmpty(),
                    indicators = indicators,
                )
            }
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsRootTamperModule {
    @Binds
    @Singleton
    abstract fun bindLocalRootTamperChecker(impl: AndroidLocalRootTamperChecker): LocalRootTamperChecker
}
