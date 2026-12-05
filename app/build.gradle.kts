import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val appPackageId = property("app.packageId").toString()
val appDisplayName = property("app.name").toString()

android {
    namespace = appPackageId
    compileSdk = property("app.compileSdk").toString().toInt()

    defaultConfig {
        applicationId = appPackageId
        minSdk = property("app.minSdk").toString().toInt()
        targetSdk = property("app.targetSdk").toString().toInt()
        versionCode = property("app.versionCode").toString().toInt()
        versionName = property("app.versionName").toString()

        resValue("string", "app_name", appDisplayName)
        buildConfigField("String", "COMPANY_NAME", "\"${property("app.companyName")}\"")
    }

    flavorDimensions += "connectivity"
    productFlavors {
        create("standard") {
            dimension = "connectivity"
            buildConfigField("Boolean", "IS_OFFLINE_FLAVOR", "false")
        }
        create("offline") {
            dimension = "connectivity"
            applicationIdSuffix = ".offline"
            versionNameSuffix = "-offline"
            resValue("string", "app_name", "$appDisplayName Offline")
            buildConfigField("Boolean", "IS_OFFLINE_FLAVOR", "true")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
        checkDependencies = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    lintChecks(project(":lint-checks"))

    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:logging"))
    implementation(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:telephony"))
    implementation(project(":feature:backup"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
}

// ============================================================================
// Architectural Guardrail 3: Merged Manifest Permission Verification
// Confirms offline APK omits INTERNET & ACCESS_NETWORK_STATE, and neither
// flavor adds CHANGE_NETWORK_STATE or FOREGROUND_SERVICE.
// ============================================================================
tasks.register("verifyMergedManifestPermissions") {
    group = "verification"
    description = "Verifies merged AndroidManifest.xml permissions for offline and standard flavors."
    dependsOn("processOfflineDebugMainManifest", "processStandardDebugMainManifest")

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
            "android.permission.FOREGROUND_SERVICE"
        )
        forbiddenInOffline.forEach { perm ->
            if (perm in offlinePerms) {
                throw GradleException("offline APK merged manifest MUST NOT contain $perm (found: $offlinePerms)")
            }
        }

        val forbiddenEverywhere = listOf(
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.FOREGROUND_SERVICE"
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
            "android.permission.RECEIVE_WAP_PUSH"
        )
        requiredSmsMmsPerms.forEach { perm ->
            if (perm !in offlinePerms || perm !in standardPerms) {
                throw GradleException("Required default SMS/MMS permission $perm missing from merged manifests.")
            }
        }

        println("verifyMergedManifestPermissions PASSED: offline permissions=$offlinePerms")
    }
}
