plugins {
    alias(libs.plugins.privatesms.android.feature)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.blocking"
}

dependencies {
    implementation(project(":core:database"))
    implementation(project(":core:telephony"))

    implementation(libs.androidx.activity.compose)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(project(":core:security"))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
}
