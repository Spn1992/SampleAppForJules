plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.compose)
    alias(libs.plugins.privatesms.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.core.security"

    testFixtures {
        enable = true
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
    implementation(project(":core:common"))
    api(project(":core:model"))
    api(libs.google.tink.android)
    implementation(libs.argon2kt)
    implementation(libs.bouncycastle.bcprov)
    api(libs.androidx.biometric)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.serialization.json)

    testFixturesImplementation(platform(libs.androidx.compose.bom))
    testFixturesImplementation(libs.androidx.compose.ui)

    testImplementation(project(":core:logging"))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}
