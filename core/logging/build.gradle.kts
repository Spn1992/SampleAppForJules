plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.logging"

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    lintChecks(project(":lint-checks"))
    implementation(project(":core:model"))
    implementation(libs.androidx.annotation)
    testImplementation(libs.robolectric)
}
