plugins {
    alias(libs.plugins.privatesms.android.feature)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.backup"

    buildFeatures {
        buildConfig = true
    }

    productFlavors {
        named("standard") {
            buildConfigField("boolean", "ALLOW_CLOUD_BACKUP", "true")
        }
        named("offline") {
            buildConfigField("boolean", "ALLOW_CLOUD_BACKUP", "false")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                test.maxHeapSize = "256m"
                test.forkEvery = 1L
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

dependencies {
    api(project(":core:telephony"))
    api(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:logging"))
    implementation(libs.kotlinx.coroutines.core)
    // Network client restricted strictly to :feature:backup on standard flavor ONLY (SPEC Section 5.2)
    add("standardImplementation", libs.okhttp)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
