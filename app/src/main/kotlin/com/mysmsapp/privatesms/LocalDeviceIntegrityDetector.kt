package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-only device integrity risk indicators checked completely offline with zero network calls,
 * zero `INTERNET` permission, and zero logging of filesystem paths or device identifiers.
 */
enum class DeviceIntegrityIndicator {
    SU_BINARY_PRESENT,
    TEST_KEYS_BUILD_TAGS,
    ROOT_MANAGEMENT_INDICATOR,
    UNEXPECTED_DEBUGGABLE_FLAG,
}

data class DeviceIntegrityAssessment(
    val indicators: Set<DeviceIntegrityIndicator> = emptySet(),
) {
    val isRootOrTamperDetected: Boolean
        get() = indicators.isNotEmpty()
}

interface LocalDeviceIntegrityDetector {
    fun assess(): DeviceIntegrityAssessment
}

/**
 * 100% offline local root and tamper indicator detector.
 *
 * Never performs network calls, never requests `INTERNET`, never executes shell binaries,
 * and never logs raw filesystem paths or PII.
 */
@Singleton
class AndroidLocalDeviceIntegrityDetector(
    private val fileExists: (String) -> Boolean,
    private val isPackageInstalled: (String) -> Boolean,
    private val buildTagsProvider: () -> String?,
    private val isDebugBuildProvider: () -> Boolean,
    private val isApplicationDebuggableProvider: () -> Boolean,
) : LocalDeviceIntegrityDetector {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        fileExists = { path -> safeFileExists(path) },
        isPackageInstalled = { packageName -> safeIsPackageInstalled(context, packageName) },
        buildTagsProvider = { Build.TAGS },
        isDebugBuildProvider = { BuildConfig.DEBUG },
        isApplicationDebuggableProvider = {
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        },
    )

    @Volatile
    private var cachedAssessment: DeviceIntegrityAssessment? = null
    private val cacheLock = Any()

    override fun assess(): DeviceIntegrityAssessment {
        cachedAssessment?.let { return it }
        return synchronized(cacheLock) {
            cachedAssessment ?: computeAssessment().also { cachedAssessment = it }
        }
    }

    private fun computeAssessment(): DeviceIntegrityAssessment {
        val detected = LinkedHashSet<DeviceIntegrityIndicator>()

        if (SU_BINARY_PATHS.any { path -> runCatching { fileExists(path) }.getOrDefault(false) }) {
            detected += DeviceIntegrityIndicator.SU_BINARY_PRESENT
        }

        val buildTags = runCatching { buildTagsProvider() }.getOrNull()
        if (buildTags?.contains(TEST_KEYS_TAG, ignoreCase = true) == true) {
            detected += DeviceIntegrityIndicator.TEST_KEYS_BUILD_TAGS
        }

        val hasRootManagerPath =
            ROOT_MANAGEMENT_PATHS.any { path -> runCatching { fileExists(path) }.getOrDefault(false) }
        val hasRootManagerPackage =
            !hasRootManagerPath &&
                ROOT_MANAGEMENT_PACKAGES.any { pkg ->
                    runCatching { isPackageInstalled(pkg) }.getOrDefault(false)
                }
        if (hasRootManagerPath || hasRootManagerPackage) {
            detected += DeviceIntegrityIndicator.ROOT_MANAGEMENT_INDICATOR
        }

        val isDebugBuild = runCatching { isDebugBuildProvider() }.getOrDefault(true)
        val isAppDebuggable = runCatching { isApplicationDebuggableProvider() }.getOrDefault(false)
        if (!isDebugBuild && isAppDebuggable) {
            detected += DeviceIntegrityIndicator.UNEXPECTED_DEBUGGABLE_FLAG
        }

        return DeviceIntegrityAssessment(indicators = detected)
    }

    companion object {
        private const val TEST_KEYS_TAG = "test-keys"

        private fun safeFileExists(path: String): Boolean = kotlin.runCatching { File(path).exists() }.getOrDefault(false)

        private fun safeIsPackageInstalled(
            context: Context,
            packageName: String,
        ): Boolean =
            kotlin
                .runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.packageManager.getPackageInfo(
                            packageName,
                            PackageManager.PackageInfoFlags.of(0L),
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        context.packageManager.getPackageInfo(packageName, 0)
                    }
                    true
                }.getOrDefault(false)

        internal val SU_BINARY_PATHS =
            listOf(
                "/system/bin/su",
                "/system/xbin/su",
                "/sbin/su",
                "/system/sd/xbin/su",
                "/system/bin/failsafe/su",
                "/data/local/su",
                "/data/local/bin/su",
                "/data/local/xbin/su",
                "/su/bin/su",
                "/vendor/bin/su",
                "/apex/com.android.runtime/bin/su",
            )

        internal val ROOT_MANAGEMENT_PATHS =
            listOf(
                "/sbin/.magisk",
                "/data/adb/magisk",
                "/data/adb/ksu",
                "/system/app/Superuser.apk",
                "/system/app/SuperSU.apk",
            )

        internal val ROOT_MANAGEMENT_PACKAGES =
            listOf(
                "com.topjohnwu.magisk",
                "eu.chainfire.supersu",
                "com.koushikdutta.superuser",
                "com.noshufou.android.su",
                "me.weishu.kernelsu",
                "me.bmax.apatch",
            )
    }
}

/**
 * Non-blocking, dismissible app-shell warning banner surfaced when local root/tamper indicators
 * are detected. Clearly communicates residual risk on rooted devices while never blocking launch,
 * SMS send/receive, or any feature.
 */
@Composable
internal fun DeviceIntegrityWarningBanner(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissCd = stringResource(R.string.device_integrity_warning_dismiss_cd)
    AccessibleStatusBanner(
        title = stringResource(R.string.device_integrity_warning_title),
        message = stringResource(R.string.device_integrity_warning_message),
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Filled.Warning,
        leadingIconContentDescription = stringResource(R.string.device_integrity_warning_icon_cd),
        modifier =
            modifier
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag(InboxTestTags.DEVICE_INTEGRITY_WARNING_BANNER),
        actionsContent = {
            TextButton(
                onClick = onDismiss,
                colors =
                    ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = dismissCd }
                        .testTag(InboxTestTags.DEVICE_INTEGRITY_DISMISS_BUTTON),
            ) {
                Text(text = stringResource(R.string.action_dismiss))
            }
        },
    )
}
