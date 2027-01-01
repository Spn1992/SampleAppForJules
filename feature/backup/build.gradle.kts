import com.mysmsapp.privatesms.convention.configureDistributionFlavors

plugins {
    alias(libs.plugins.privatesms.android.feature)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.backup"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        buildConfig = true
    }

    configureDistributionFlavors()

    productFlavors {
        named("standard") {
            buildConfigField("boolean", "ALLOW_CLOUD_BACKUP", "true")
            buildConfigField("Boolean", "ENABLE_DRIVE_SYNC", "true")
            val driveClientId =
                providers
                    .gradleProperty("DRIVE_OAUTH_CLIENT_ID")
                    .orNull
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: ""
            buildConfigField("String", "DRIVE_OAUTH_CLIENT_ID", "\"$driveClientId\"")
        }
        named("offline") {
            buildConfigField("boolean", "ALLOW_CLOUD_BACKUP", "false")
            buildConfigField("Boolean", "ENABLE_DRIVE_SYNC", "false")
            buildConfigField("String", "DRIVE_OAUTH_CLIENT_ID", "\"\"")
        }
    }

    val backupUnitTestForkEvery =
        providers
            .gradleProperty("privatesms.backup.unitTest.forkEvery")
            .orNull
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it in 1L..5L }
            ?: 5L

    testOptions {
        unitTests.all { test ->
            test.maxHeapSize = "256m"
            test.forkEvery = backupUnitTestForkEvery
            test.maxParallelForks = 2
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

val standardImplementation = configurations.getByName("standardImplementation")

dependencies {
    api(project(":core:telephony"))
    api(project(":core:model"))
    api(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:logging"))
    implementation(project(":core:notifications"))
    implementation(libs.sqlcipher.android)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.documentfile)
    api(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    // Strictly keep HTTP client inside :feature:backup for the standard flavor only (zero proprietary Play Services SDKs).
    standardImplementation(libs.okhttp)

    testImplementation(testFixtures(project(":core:security")))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.sqlite.framework)
    testImplementation(libs.okhttp.mockwebserver)
}
