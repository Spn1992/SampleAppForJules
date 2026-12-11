package com.mysmsapp.privatesms.convention

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.resolveBrandingProperty(name: String): String {
    val fromGradleProps =
        providers
            .gradleProperty(name)
            .orNull
            ?.trim()
            ?.removeSurrounding("\"")
            ?.takeIf { it.isNotEmpty() }
    val fromCatalog = libs.findVersion(name).orElse(null)?.requiredVersion
    return fromGradleProps ?: fromCatalog
        ?: error("Missing required centralized coordinate '$name' in gradle.properties / libs.versions.toml")
}

fun CommonExtension<*, *, *, *, *, *>.configureDistributionFlavors() {
    flavorDimensions += "distribution"
    productFlavors {
        create("standard") {
            dimension = "distribution"
        }
        create("offline") {
            dimension = "distribution"
        }
    }
}

fun Project.configureDistributionFlavors(
    commonExtension: CommonExtension<*, *, *, *, *, *> = extensions.getByType(CommonExtension::class.java),
) {
    commonExtension.configureDistributionFlavors()
}

internal fun Project.configureKotlinAndroid(commonExtension: CommonExtension<*, *, *, *, *, *>) {
    val compileSdkVal =
        libs
            .findVersion("compileSdk")
            .get()
            .requiredVersion
            .toInt()
    val minSdkVal =
        libs
            .findVersion("minSdk")
            .get()
            .requiredVersion
            .toInt()

    commonExtension.apply {
        compileSdk = compileSdkVal

        defaultConfig {
            minSdk = minSdkVal
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }

        packaging {
            resources {
                excludes += "/META-INF/{AL2.0,LGPL2.1}"
                excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            }
        }

        lint {
            abortOnError = true
            checkReleaseBuilds = true
            warningsAsErrors = false
            // Security lint checks promoted to errors per SPEC.md Section 3
            error +=
                setOf(
                    "HardcodedDebugMode",
                    "TrustAllX509TrustManager",
                    "BadHostnameVerifier",
                    "ExportedReceiver",
                    "ExportedService",
                    "ExportedContentProvider",
                    "SetJavaScriptEnabled",
                    "AllowBackup",
                )
        }

        testOptions {
            unitTests {
                isIncludeAndroidResources = true
                all { testTask ->
                    testTask.useJUnitPlatform()
                    testTask.systemProperty("robolectric.graphicsMode", "NATIVE")
                    testTask.systemProperty(
                        "robolectric.dependency.repo.url",
                        System.getProperty(
                            "robolectric.dependency.repo.url",
                            "https://maven-central.storage-download.googleapis.com/maven2",
                        ),
                    )
                    testTask.jvmArgs(
                        "--add-opens=java.base/java.io=ALL-UNNAMED",
                        "--add-opens=java.base/java.lang=ALL-UNNAMED",
                        "--add-opens=java.base/java.util=ALL-UNNAMED",
                    )
                }
            }
        }
    }

    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    dependencies {
        add("implementation", libs.findLibrary("androidx-core-ktx").get())
        add("implementation", libs.findLibrary("kotlinx-coroutines-android").get())
        add("testImplementation", libs.findLibrary("junit4").get())
        add("testImplementation", libs.findLibrary("junit-jupiter-api").get())
        add("testImplementation", libs.findLibrary("junit-jupiter-params").get())
        add("testRuntimeOnly", libs.findLibrary("junit-jupiter-engine").get())
        add("testRuntimeOnly", libs.findLibrary("junit-vintage-engine").get())
        add("testRuntimeOnly", libs.findLibrary("junit-platform-launcher").get())
        add("testImplementation", libs.findLibrary("kotlinx-coroutines-test").get())
        add("testImplementation", libs.findLibrary("mockk").get())
        add("testImplementation", libs.findLibrary("turbine").get())
    }
}
