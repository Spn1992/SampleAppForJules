import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.privatesms.android.application)
    alias(libs.plugins.privatesms.android.compose)
    alias(libs.plugins.privatesms.android.hilt)
}

android {
    namespace = "com.mysmsapp.privatesms"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                test.systemProperty("robolectric.graphicsMode", "NATIVE")
                test.systemProperty(
                    "robolectric.dependency.repo.url",
                    System.getProperty(
                        "robolectric.dependency.repo.url",
                        "https://maven-central.storage-download.googleapis.com/maven2",
                    ),
                )
                test.jvmArgs(
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                )
            }
        }
    }

    lint {
        abortOnError = true
        checkDependencies = true
        checkReleaseBuilds = false
    }

    packaging {
        resources {
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

dependencies {
    lintChecks(project(":lint-checks"))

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
    implementation(project(":intelligence:classifier"))
    implementation(project(":intelligence:extractors"))
    implementation(project(":intelligence:scam"))

    implementation(project(":feature:onboarding"))
    implementation(project(":feature:inbox"))
    implementation(project(":feature:conversation"))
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
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

// ============================================================================
// Architectural Guardrail 3: Merged Manifest Permission Verification
// Confirms offline APK omits INTERNET & ACCESS_NETWORK_STATE, and neither
// flavor adds CHANGE_NETWORK_STATE or FOREGROUND_SERVICE.
// ============================================================================
tasks.register("verifyMergedManifestPermissions") {
    group = "verification"
    description = "Verifies merged AndroidManifest.xml permissions for offline and standard flavors."
    dependsOn("processOfflineDebugManifest", "processStandardDebugManifest")

    doLast {
        fun extractPermissions(manifestFile: File): Set<String> {
            if (!manifestFile.exists()) {
                throw GradleException("Merged manifest not found: $manifestFile")
            }
            val doc = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }.newDocumentBuilder().parse(manifestFile)
            val androidNs = "http://schemas.android.com/apk/res/android"
            val result = mutableSetOf<String>()
            listOf("uses-permission", "uses-permission-sdk-23").forEach { tag ->
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val elem = nodes.item(i)
                    val name = elem.attributes?.getNamedItemNS(androidNs, "name")?.nodeValue
                    if (!name.isNullOrBlank()) {
                        result += name
                    }
                }
            }
            return result
        }

        val offlineManifest = layout.buildDirectory
            .file("intermediates/merged_manifests/offlineDebug/processOfflineDebugManifest/AndroidManifest.xml")
            .get().asFile
            .let { candidate ->
                if (candidate.exists()) candidate else layout.buildDirectory.asFile.get()
                    .walkTopDown()
                    .firstOrNull { it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("merged_manifests/offlineDebug") }
                    ?: candidate
            }

        val standardManifest = layout.buildDirectory
            .file("intermediates/merged_manifests/standardDebug/processStandardDebugManifest/AndroidManifest.xml")
            .get().asFile
            .let { candidate ->
                if (candidate.exists()) candidate else layout.buildDirectory.asFile.get()
                    .walkTopDown()
                    .firstOrNull { it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("merged_manifests/standardDebug") }
                    ?: candidate
            }

        val offlinePerms = extractPermissions(offlineManifest)
        val standardPerms = extractPermissions(standardManifest)

        val forbiddenInOffline = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.FOREGROUND_SERVICE",
        )
        forbiddenInOffline.forEach { perm ->
            if (perm in offlinePerms) {
                throw GradleException("offline APK merged manifest MUST NOT contain $perm (found: $offlinePerms)")
            }
        }

        val forbiddenEverywhere = listOf(
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.FOREGROUND_SERVICE",
        )
        forbiddenEverywhere.forEach { perm ->
            if (perm in standardPerms) {
                throw GradleException("standard APK merged manifest MUST NOT contain $perm (found: $standardPerms)")
            }
        }

        val requiredSmsMmsPerms = listOf(
            "android.permission.READ_SMS",
            "android.permission.SEND_SMS",
            "android.permission.RECEIVE_SMS",
            "android.permission.RECEIVE_MMS",
            "android.permission.RECEIVE_WAP_PUSH",
        )
        requiredSmsMmsPerms.forEach { perm ->
            if (perm !in offlinePerms || perm !in standardPerms) {
                throw GradleException("Required default SMS/MMS permission $perm missing from merged manifests.")
            }
        }

        println("verifyMergedManifestPermissions PASSED: offline permissions=$offlinePerms")
    }
}
