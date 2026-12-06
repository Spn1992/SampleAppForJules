plugins {
    alias(libs.plugins.privatesms.android.feature)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.inbox"
}

dependencies {
    implementation(project(":core:database"))
}
