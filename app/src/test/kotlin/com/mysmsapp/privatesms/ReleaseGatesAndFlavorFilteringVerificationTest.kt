package com.mysmsapp.privatesms

import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReleaseGatesAndFlavorFilteringVerificationTest {

    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `AndroidLibraryConventionPlugin filters offline test variants on 21 libraries while preserving runtime variants`() {
        val pluginSource = File(
            repoRoot,
            "build-logic/convention/src/main/kotlin/AndroidLibraryConventionPlugin.kt",
        ).readText()

        assertTrue(pluginSource.contains("LibraryAndroidComponentsExtension"))
        assertTrue(pluginSource.contains("beforeVariants"))
        assertTrue(pluginSource.contains(":feature:backup"))
        assertTrue(pluginSource.contains(":feature:onboarding"))
        assertTrue(pluginSource.contains(":feature:settings"))
        assertFalse(
            pluginSource.contains("variantBuilder.enable = false"),
            "AndroidLibraryConventionPlugin must never disable offline* library runtime AAR variants",
        )
    }

    @Test
    fun `KotlinAndroid centralizes Robolectric and JDK 21 testOptions and enables release Lint`() {
        val kotlinAndroidSource = File(
            repoRoot,
            "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt",
        ).readText()

        assertTrue(kotlinAndroidSource.contains("checkReleaseBuilds = true"))
        assertTrue(kotlinAndroidSource.contains("isIncludeAndroidResources = true"))
        assertTrue(kotlinAndroidSource.contains("robolectric.graphicsMode"))
        assertTrue(kotlinAndroidSource.contains("robolectric.dependency.repo.url"))
        assertTrue(kotlinAndroidSource.contains("--add-opens=java.base/java.io=ALL-UNNAMED"))

        // Verify ui-test-manifest is present on testImplementation in app, onboarding, and settings
        for (moduleBuild in listOf(
            "app/build.gradle.kts",
            "feature/onboarding/build.gradle.kts",
            "feature/settings/build.gradle.kts",
        )) {
            val buildText = File(repoRoot, moduleBuild).readText()
            assertTrue(
                buildText.contains("testImplementation(libs.androidx.compose.ui.test.manifest)"),
                "$moduleBuild must declare testImplementation(libs.androidx.compose.ui.test.manifest) for release Compose tests",
            )
            assertFalse(
                buildText.contains("--add-opens=java.base/java.io=ALL-UNNAMED"),
                "$moduleBuild must not duplicate centralized JDK 21 --add-opens flags",
            )
        }

        // Verify 256m heap ceiling is retained in core/security and feature/backup
        assertTrue(File(repoRoot, "core/security/build.gradle.kts").readText().contains("maxHeapSize = \"256m\""))
        assertTrue(File(repoRoot, "feature/backup/build.gradle.kts").readText().contains("maxHeapSize = \"256m\""))
    }

    @Test
    fun `AndroidApplicationConventionPlugin configures release signing and disables dependenciesInfo and vcsInfo`() {
        val appPluginSource = File(
            repoRoot,
            "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt",
        ).readText()

        assertTrue(appPluginSource.contains("signingConfigs.create(\"release\")"))
        assertTrue(appPluginSource.contains("RELEASE_STORE_FILE"))
        assertTrue(appPluginSource.contains("includeInApk = false"))
        assertTrue(appPluginSource.contains("includeInBundle = false"))
        assertTrue(appPluginSource.contains("vcsInfo"))
        assertTrue(appPluginSource.contains("include = false"))
    }

    @Test
    fun `Tink ProGuard rules omit wildcard retention and R8 seeds omit unused Tink packages when built`() {
        val consumerRules = File(repoRoot, "core/security/consumer-rules.pro").readText()
        val appRules = File(repoRoot, "app/proguard-rules.pro").readText()

        assertFalse(
            consumerRules.contains("com.google.crypto.tink.**"),
            "core/security/consumer-rules.pro must not retain wildcard com.google.crypto.tink.**",
        )
        assertFalse(
            appRules.contains("com.google.crypto.tink.**"),
            "app/proguard-rules.pro must not retain wildcard com.google.crypto.tink.**",
        )
        assertTrue(consumerRules.contains("AesGcmHkdfStreamingKeyManager"))
        assertTrue(consumerRules.contains("AesGcmKeyManager"))
        assertTrue(consumerRules.contains("HmacKeyManager"))
        assertTrue(consumerRules.contains("GeneratedMessageLite"))

        val forbiddenTinkSeedPrefixes = listOf(
            "com.google.crypto.tink.jwt.",
            "com.google.crypto.tink.signature.",
            "com.google.crypto.tink.hybrid.",
            "com.google.crypto.tink.daead.",
            "com.google.crypto.tink.prf.",
        )
        for (variant in listOf("standardRelease", "offlineRelease")) {
            val seedsFile = File(repoRoot, "app/build/outputs/mapping/$variant/seeds.txt")
            if (seedsFile.isFile) {
                val lines = seedsFile.readLines()
                for (prefix in forbiddenTinkSeedPrefixes) {
                    assertFalse(
                        lines.any { it.startsWith(prefix) },
                        "R8 seeds.txt for $variant must not retain unused Tink package $prefix",
                    )
                }
            }
        }
    }

    @Test
    fun `CI workflow splits parallel debug and release jobs and enforces release signing and security gates`() {
        val ciContent = File(repoRoot, ".github/workflows/ci.yml").readText()
        assertTrue(ciContent.contains("debug-build-and-test:"))
        assertTrue(ciContent.contains("release-gates-and-security:"))
        assertTrue(ciContent.contains("apksigner"))
        assertTrue(ciContent.contains("aapt2"))
        assertTrue(ciContent.contains("lintStandardRelease"))
        assertTrue(ciContent.contains("lintOfflineRelease"))
        assertTrue(ciContent.contains("detekt"))
        assertTrue(ciContent.contains("generateLicenseReport"))
        assertTrue(ciContent.contains("gitleaks"))
        assertTrue(ciContent.contains("trivy"))
        assertTrue(ciContent.contains("sha256sum"))
    }
}
