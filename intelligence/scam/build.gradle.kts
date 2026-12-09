plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.intelligence.scam"
    sourceSets {
        getByName("main") {
            resources.srcDir("src/main/assets")
        }
    }
}

dependencies {
    implementation(project(":domain"))
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:logging"))
    implementation(project(":intelligence:rules"))
    implementation(libs.kotlinx.serialization.json)
}
