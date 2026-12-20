package com.mysmsapp.privatesms.convention

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

internal const val DEFAULT_UNIT_TEST_FORK_EVERY: Long = 15L
internal const val UNIT_TEST_FORK_EVERY_PROPERTY: String = "privatesms.unitTest.forkEvery"
internal const val ROBORAZZI_ONLY_ENV_VAR: String = "ROBORAZZI_ONLY"
internal const val ROBORAZZI_ONLY_PROPERTY: String = "roborazziOnly"
internal const val SKIP_ROBORAZZI_ENV_VAR: String = "SKIP_ROBORAZZI"
internal const val SKIP_ROBORAZZI_PROPERTY: String = "skipRoborazzi"

internal val ROBORAZZI_VERIFIED_DEBUG_TEST_TASKS: Set<String> =
    setOf(
        ":feature:inbox:testDebugUnitTest",
        ":feature:finance:testDebugUnitTest",
        ":feature:settings:testStandardDebugUnitTest",
    )

internal fun shouldExcludeRoborazziTestsFromTask(
    taskPath: String,
    isRoborazziOnly: Boolean,
    isSkipRoborazzi: Boolean,
): Boolean = !isRoborazziOnly && isSkipRoborazzi && taskPath in ROBORAZZI_VERIFIED_DEBUG_TEST_TASKS

internal fun resolveUnitTestForkEvery(rawProperty: String?): Long =
    rawProperty
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: DEFAULT_UNIT_TEST_FORK_EVERY

fun Project.configureRoborazziTestScoping(vararg screenshotTestClasses: String) {
    val isRoborazziOnlyEnv =
        providers
            .environmentVariable(ROBORAZZI_ONLY_ENV_VAR)
            .map { it.trim().equals("true", ignoreCase = true) }
            .getOrElse(false)
    val isRoborazziOnlyProp =
        providers
            .gradleProperty(ROBORAZZI_ONLY_PROPERTY)
            .map { it.trim().equals("true", ignoreCase = true) }
            .getOrElse(false)
    val isRoborazziOnly = isRoborazziOnlyEnv || isRoborazziOnlyProp

    val isSkipRoborazziEnv =
        providers
            .environmentVariable(SKIP_ROBORAZZI_ENV_VAR)
            .map { it.trim().equals("true", ignoreCase = true) }
            .getOrElse(false)
    val isSkipRoborazziProp =
        providers
            .gradleProperty(SKIP_ROBORAZZI_PROPERTY)
            .map { it.trim().equals("true", ignoreCase = true) }
            .getOrElse(false)
    val isSkipRoborazzi = isSkipRoborazziEnv || isSkipRoborazziProp

    val patterns = screenshotTestClasses.toList()
    if (isRoborazziOnly) {
        tasks.withType<Test>().configureEach {
            filter {
                isFailOnNoMatchingTests = false
                patterns.forEach { includeTestsMatching(it) }
            }
        }
    } else if (isSkipRoborazzi) {
        tasks.withType<Test>().configureEach {
            if (shouldExcludeRoborazziTestsFromTask(path, isRoborazziOnly = false, isSkipRoborazzi = true)) {
                filter {
                    patterns.forEach { excludeTestsMatching(it) }
                }
            }
        }
    }
}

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
    val unitTestForkEvery =
        resolveUnitTestForkEvery(
            providers.gradleProperty(UNIT_TEST_FORK_EVERY_PROPERTY).orNull,
        )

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
                    testTask.forkEvery = unitTestForkEvery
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
