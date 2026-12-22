plugins {
    alias(libs.plugins.privatesms.android.feature)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.reminders"
}

dependencies {
    implementation(project(":core:database"))
    implementation(project(":core:telephony"))
    implementation(project(":core:security"))
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    testImplementation(project(":core:notifications"))
    testImplementation(testFixtures(project(":core:designsystem")))

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
