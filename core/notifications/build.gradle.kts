plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.notifications"
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}
