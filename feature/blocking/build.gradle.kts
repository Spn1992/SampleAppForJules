plugins {
    alias(libs.plugins.privatesms.android.feature)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.blocking"
}

dependencies {
    implementation(project(":core:database"))
    implementation(project(":core:telephony"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.serialization.json)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(project(":core:security"))
    testImplementation(testFixtures(project(":core:designsystem")))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
}
