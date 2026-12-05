package com.mysmsapp.privatesms.core.model

/**
 * Single source of truth for default branding values when Gradle resources are not injected
 * (e.g., pure JVM tests). Production builds inject values from gradle.properties.
 */
data class AppBrandConfig(
    val appName: String = DEFAULT_APP_NAME,
    val applicationId: String = DEFAULT_APPLICATION_ID,
) {
    companion object {
        const val DEFAULT_APP_NAME: String = "MySMSApp"
        const val DEFAULT_APPLICATION_ID: String = "com.mysmsapp.privatesms"
    }
}
