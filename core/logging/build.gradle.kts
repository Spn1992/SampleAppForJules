plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.logging"

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    lintChecks(project(":lint-checks"))
    implementation(libs.androidx.annotation)
    testImplementation(libs.robolectric)
}
