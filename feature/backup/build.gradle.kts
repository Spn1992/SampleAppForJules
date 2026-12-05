plugins {
    alias(libs.plugins.privatesms.android.feature)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.backup"
}

dependencies {
    implementation(project(":core:security"))
    implementation(project(":core:logging"))
    // Network client restricted strictly to :feature:backup on standard flavor ONLY (SPEC Section 5.2)
    add("standardImplementation", libs.okhttp)
}
