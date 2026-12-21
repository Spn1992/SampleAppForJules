import com.mysmsapp.privatesms.convention.configureRoborazziTestScoping

plugins {
    alias(libs.plugins.privatesms.android.feature)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.finance"

    sourceSets {
        named("testRelease") {
            kotlin.srcDir("../../intelligence/extractors/src/debug/kotlin")
        }
    }
}

configureRoborazziTestScoping(
    "com.mysmsapp.privatesms.feature.finance.PassbookComposeUiAndScreenshotTest",
)

dependencies {
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(project(":intelligence:extractors"))

    testImplementation(testFixtures(project(":core:designsystem")))
    testImplementation(project(":feature:reminders"))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}
