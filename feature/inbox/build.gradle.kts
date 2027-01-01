import com.mysmsapp.privatesms.convention.configureRoborazziTestScoping

plugins {
    alias(libs.plugins.privatesms.android.feature)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.mysmsapp.privatesms.feature.inbox"
    testOptions {
        unitTests.all { test ->
            test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
        }
    }
}

configureRoborazziTestScoping(
    "com.mysmsapp.privatesms.feature.inbox.ConversationActionsAndCustomFolderTest",
    "com.mysmsapp.privatesms.feature.inbox.ConversationBubblePerSimColorsTest",
    "com.mysmsapp.privatesms.feature.inbox.ConversationMessageActionsAndOtpTest",
    "com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreenTest",
    "com.mysmsapp.privatesms.feature.inbox.MmsConversationViewModelAndUiTest",
    "com.mysmsapp.privatesms.feature.inbox.MmsMediaViewerAndRetryTest",
)

dependencies {
    implementation(project(":feature:compose"))
    implementation(project(":core:database"))
    implementation(project(":core:notifications"))
    implementation(project(":core:telephony"))
    implementation(project(":intelligence:rules"))
    implementation(project(":intelligence:extractors"))
    implementation(project(":intelligence:scam"))
    implementation(libs.androidx.activity.compose)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(testFixtures(project(":core:designsystem")))
    testImplementation(project(":core:logging"))
    testImplementation(project(":core:security"))
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
