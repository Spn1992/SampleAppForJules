plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.intelligence.extractors"

    sourceSets {
        named("testRelease") {
            kotlin.srcDir("src/debug/kotlin")
        }
    }
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    compileOnly(project(":core:logging"))
    implementation(project(":intelligence:rules"))

    testImplementation(project(":core:logging"))
    testImplementation(libs.org.json)
}
