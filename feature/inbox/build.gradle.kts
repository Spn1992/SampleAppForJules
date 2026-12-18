plugins {
    alias(libs.plugins.privatesms.android.feature)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.inbox"
    testOptions {
        unitTests.all { test ->
            test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
        }
    }
}

dependencies {
    implementation(project(":feature:compose"))
    implementation(project(":core:database"))
    implementation(project(":core:telephony"))
    implementation(project(":intelligence:rules"))
    implementation(project(":intelligence:extractors"))
    implementation(project(":intelligence:scam"))

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(project(":core:logging"))
    testImplementation(project(":core:notifications"))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
