plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.intelligence.extractors"
}

dependencies {
    implementation(project(":domain"))
    api(project(":core:model"))
    api(project(":core:common"))

    testImplementation(libs.org.json)
}
