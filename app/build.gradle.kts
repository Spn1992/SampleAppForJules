import com.android.build.api.variant.ResValue

plugins {
    alias(libs.plugins.privatesms.android.application)
    alias(libs.plugins.privatesms.android.compose)
    alias(libs.plugins.privatesms.android.hilt)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.licensee)
}

licensee {
    allow("Apache-2.0")
    // Permissive BSD/MIT license URLs declared directly in upstream POM metadata
    allowUrl("https://www.zetetic.net/sqlcipher/license/")
    allowUrl("https://www.bouncycastle.org/licence.html")
    allowUrl("https://github.com/lambdapioneer/argon2kt/blob/master/LICENSE")
    bundleAndroidAsset.set(true)
}

android {
    namespace = "com.mysmsapp.privatesms"

    packaging {
        resources {
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.resValues.put(
            variant.makeResValueKey("string", "shortcut_target_package"),
            variant.applicationId.map { appId -> ResValue(appId) },
        )
    }
}

dependencies {
    implementation(project(":domain"))

    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:telephony"))
    implementation(project(":core:security"))
    implementation(project(":core:notifications"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:logging"))

    implementation(project(":intelligence:rules"))
    implementation(project(":intelligence:extractors"))

    implementation(project(":feature:onboarding"))
    implementation(project(":feature:inbox"))
    implementation(project(":feature:compose"))
    implementation(project(":feature:reminders"))
    implementation(project(":feature:finance"))
    implementation(project(":feature:offers"))
    implementation(project(":feature:search"))
    implementation(project(":feature:scheduler"))
    implementation(project(":feature:blocking"))
    implementation(project(":feature:backup"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:applock"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(testFixtures(project(":core:designsystem")))
    testImplementation(testFixtures(project(":core:security")))
    testImplementation(project(":intelligence:scam"))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
