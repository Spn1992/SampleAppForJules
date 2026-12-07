plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.core.security"

    testOptions {
        unitTests.all { test ->
            test.maxHeapSize = "256m"
        }
    }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:logging"))
    api(libs.google.tink.android)
    implementation(libs.argon2kt)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.kotlinx.serialization.json)
}
