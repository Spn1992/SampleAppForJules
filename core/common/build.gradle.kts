plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.common"
}

dependencies {
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.core)
}
