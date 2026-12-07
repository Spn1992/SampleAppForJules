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

    productFlavors {
        named("standard") {
            buildConfigField("boolean", "ALLOW_CLOUD_BACKUP", "true")
            buildConfigField("Boolean", "ENABLE_DRIVE_SYNC", "true")
        }
        named("offline") {
            buildConfigField("boolean", "ALLOW_CLOUD_BACKUP", "false")
            buildConfigField("Boolean", "ENABLE_DRIVE_SYNC", "false")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                test.maxHeapSize = "256m"
                test.forkEvery = 1L
                test.systemProperty("robolectric.graphicsMode", "NATIVE")
                test.systemProperty(
                    "robolectric.dependency.repo.url",
                    System.getProperty(
                        "robolectric.dependency.repo.url",
                        "https://maven-central.storage-download.googleapis.com/maven2",
                    ),
                )
                test.jvmArgs(
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                )
            }
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

val standardImplementation by configurations

dependencies {
    api(project(":core:telephony"))
    api(project(":core:model"))
    api(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:logging"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.documentfile)
    api(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    // Strictly keep HTTP client dependencies inside :feature:backup for the standard flavor only.
    standardImplementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.okhttp.mockwebserver)
}
