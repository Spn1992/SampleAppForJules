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
    api(libs.androidx.room.runtime)
    implementation(project(":core:common"))
    implementation(project(":core:security"))
    implementation(project(":core:logging"))
    implementation(project(":intelligence:rules"))
    implementation(project(":intelligence:extractors"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit.ktx)
    testImplementation(libs.robolectric)
}
