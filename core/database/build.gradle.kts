plugins {
    alias(libs.plugins.privatesms.android.library)
    alias(libs.plugins.privatesms.android.room)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms.core.database"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    api(libs.androidx.room.runtime)
    api(libs.androidx.sqlite)
    implementation(project(":core:security"))
    implementation(project(":core:logging"))
    implementation(project(":intelligence:rules"))
    implementation(project(":intelligence:extractors"))
    api(project(":intelligence:scam"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.androidx.sqlite.framework)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}
