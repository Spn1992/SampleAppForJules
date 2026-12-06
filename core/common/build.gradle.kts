plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.common"
}

dependencies {
    lintChecks(project(":lint-checks"))
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.core)
}
