plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.telephony"

    lint {
        warningsAsErrors = false
        abortOnError = true
        checkDependencies = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = false
            all {
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    System.getProperty(
                        "robolectric.dependency.repo.url",
                        "https://maven-central.storage-download.googleapis.com/maven2",
                    ),
                )
                it.jvmArgs(
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                )
            }
        }
    }
}

dependencies {
    lintChecks(project(":lint-checks"))

    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(project(":core:notifications"))
    implementation(project(":core:logging"))
    implementation(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":intelligence:rules"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.collection)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.room.ktx)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.work.testing)
}
