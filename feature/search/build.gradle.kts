plugins {
    alias(libs.plugins.privatesms.android.feature)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.search"
}

dependencies {
    implementation(project(":core:database"))
}
