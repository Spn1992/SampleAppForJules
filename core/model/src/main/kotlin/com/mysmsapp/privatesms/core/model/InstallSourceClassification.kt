package com.mysmsapp.privatesms.core.model

/**
 * Mirrors public [android.content.pm.PackageInstaller] `PACKAGE_SOURCE_*` constants introduced in
 * Android 13 (API 33) without referencing hidden `@SystemApi` classes.
 */
enum class PackageSourceKind(
    val code: Int,
) {
    LEGACY_PRE_API_33(-1),
    UNSPECIFIED(0),
    OTHER(1),
    STORE(2),
    LOCAL_FILE(3),
    DOWNLOADED_FILE(4),
    UNKNOWN(-2),
    ;

    companion object {
        const val ANDROID_13_API_LEVEL: Int = 33

        fun fromPackageSourceCode(code: Int): PackageSourceKind =
            when (code) {
                0 -> UNSPECIFIED
                1 -> OTHER
                2 -> STORE
                3 -> LOCAL_FILE
                4 -> DOWNLOADED_FILE
                else -> UNKNOWN
            }
    }
}

/**
 * Public-API install source classification used to determine whether Android 13+ Enhanced
 * Confirmation Mode (`Allow restricted settings`) guards `RoleManager.ROLE_SMS` for this install.
 */
data class InstallSourceClassification(
    val sdkInt: Int,
    val sourceKind: PackageSourceKind,
    val rawPackageSource: Int,
    val initiatingPackageName: String? = null,
    val installingPackageName: String? = null,
) {
    val isAndroid13OrNewer: Boolean
        get() = sdkInt >= PackageSourceKind.ANDROID_13_API_LEVEL

    val isSideloadPackageSource: Boolean
        get() =
            sourceKind == PackageSourceKind.LOCAL_FILE ||
                sourceKind == PackageSourceKind.DOWNLOADED_FILE

    /**
     * True when the OS is Android 13+ (API 33+) and the package was installed from a local or
     * downloaded APK (`PACKAGE_SOURCE_LOCAL_FILE` = 3 or `PACKAGE_SOURCE_DOWNLOADED_FILE` = 4,
     * including `adb install --package-source 4`).
     */
    val isRestrictedSettingsGuarded: Boolean
        get() = isAndroid13OrNewer && isSideloadPackageSource

    /**
     * Plain-language Android version label for user-facing onboarding copy without raw API levels.
     */
    val androidVersionLabel: String
        get() =
            when (sdkInt) {
                ANDROID_13_API_LEVEL -> "Android 13"
                ANDROID_14_API_LEVEL -> "Android 14"
                ANDROID_15_API_LEVEL -> "Android 15"
                ANDROID_16_API_LEVEL -> "Android 16"
                else -> if (sdkInt > ANDROID_16_API_LEVEL) "Android 13+" else "Android"
            }

    companion object {
        private const val ANDROID_13_API_LEVEL: Int = PackageSourceKind.ANDROID_13_API_LEVEL
        private const val ANDROID_14_API_LEVEL: Int = 34
        private const val ANDROID_15_API_LEVEL: Int = 35
        private const val ANDROID_16_API_LEVEL: Int = 36

        fun preAndroid13(
            sdkInt: Int,
            installingPackageName: String? = null,
        ): InstallSourceClassification =
            InstallSourceClassification(
                sdkInt = sdkInt,
                sourceKind = PackageSourceKind.LEGACY_PRE_API_33,
                rawPackageSource = PackageSourceKind.LEGACY_PRE_API_33.code,
                installingPackageName = installingPackageName,
            )

        fun fromApi33InstallSource(
            sdkInt: Int,
            rawPackageSource: Int,
            initiatingPackageName: String? = null,
            installingPackageName: String? = null,
        ): InstallSourceClassification =
            InstallSourceClassification(
                sdkInt = sdkInt,
                sourceKind = PackageSourceKind.fromPackageSourceCode(rawPackageSource),
                rawPackageSource = rawPackageSource,
                initiatingPackageName = initiatingPackageName,
                installingPackageName = installingPackageName,
            )
    }
}
