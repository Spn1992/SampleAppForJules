plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.notifications"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:database"))
}
