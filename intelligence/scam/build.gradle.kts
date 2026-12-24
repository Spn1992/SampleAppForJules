plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.intelligence.scam"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":intelligence:rules"))
}
