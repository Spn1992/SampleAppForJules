plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.compose)
    alias(libs.plugins.privatesms.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.core.security"

    lint {
        abortOnError = true
    }

    testOptions {
        unitTests.all { test ->
            test.maxHeapSize = "256m"
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

dependencies {
    lintChecks(project(":lint-checks"))
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:logging"))
    api(libs.google.tink.android)
    implementation(libs.argon2kt)
    implementation(libs.bouncycastle.bcprov)
    api(libs.androidx.biometric)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}
