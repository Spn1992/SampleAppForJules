import com.mysmsapp.privatesms.convention.configureDistributionFlavors
import com.mysmsapp.privatesms.convention.configureRoborazziTestScoping

plugins {
    alias(libs.plugins.privatesms.android.feature)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.settings"

    buildFeatures {
        buildConfig = true
    }

    configureDistributionFlavors()

    productFlavors {
        named("standard") {
            buildConfigField("boolean", "OFFLINE_ONLY", "false")
        }
        named("offline") {
            buildConfigField("boolean", "OFFLINE_ONLY", "true")
        }
    }
}

configureRoborazziTestScoping(
    "com.mysmsapp.privatesms.feature.settings.VaultAndRecycleBinComposeUiAndScreenshotTest",
    "com.mysmsapp.privatesms.feature.settings.VaultPinGateAndRecoveryUiTest",
)

dependencies {
    api(project(":core:telephony"))
    implementation(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:logging"))
    implementation(project(":core:notifications"))

    implementation(libs.androidx.activity.compose)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(testFixtures(project(":core:designsystem")))
    testImplementation(project(":intelligence:extractors"))
    testImplementation(project(":intelligence:rules"))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}
