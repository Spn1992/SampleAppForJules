plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.intelligence.extractors"

    sourceSets {
        getByName("testRelease") {
            kotlin.srcDir(rootProject.file("intelligence/extractors/src/debug/kotlin"))
        }
    }
}

dependencies {
    implementation(project(":domain"))
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(project(":core:logging"))
    implementation(project(":intelligence:rules"))

    testImplementation(libs.org.json)
    testImplementation(libs.kotlinx.serialization.json)
}
