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

dependencies {
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(project(":intelligence:extractors"))
    implementation(project(":feature:reminders"))
    implementation(project(":feature:inbox"))

    implementation(libs.androidx.lifecycle.runtime.ktx)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
