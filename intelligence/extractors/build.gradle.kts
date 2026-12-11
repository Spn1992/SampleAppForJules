plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mysmsapp.privatesms.intelligence.extractors"
    sourceSets {
        getByName("main") {
            resources.srcDir("src/main/assets")
        }
        named("testRelease") {
            kotlin.srcDir("src/debug/kotlin")
        }
    }
}

dependencies {
    implementation(project(":domain"))
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(project(":core:logging"))
    implementation(project(":intelligence:rules"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.org.json)
    testImplementation(libs.kotlinx.serialization.json)
}
