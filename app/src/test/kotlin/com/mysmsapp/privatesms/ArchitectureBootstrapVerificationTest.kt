package com.mysmsapp.privatesms

import java.io.File
import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArchitectureBootstrapVerificationTest {

    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `SPEC exists at root with zero square-bracket placeholders in Section 0`() {
        val specFile = File(repoRoot, "SPEC.md")
        assertTrue(specFile.exists(), "SPEC.md must exist at repository root")
        val content = specFile.readText()
        val section0 = content.substringAfter("## 0. Project settings").substringBefore("## 1.")
        assertTrue(section0.isNotBlank(), "Section 0 must exist in SPEC.md")
        assertFalse(section0.contains("["), "Section 0 must not contain '[' placeholders")
        assertFalse(section0.contains("]"), "Section 0 must not contain ']' placeholders")
    }

    @Test
    fun `gradle properties defines lowercase permanent applicationId and single-source branding`() {
        val props = Properties().apply {
            File(repoRoot, "gradle.properties").inputStream().use(::load)
        }
        val appId = props.getProperty("applicationId")?.trim()?.removeSurrounding("\"")
        val appName = props.getProperty("appName")?.trim()?.removeSurrounding("\"")

        assertEquals("com.mysmsapp.privatesms", appId)
        assertEquals(appId?.lowercase(), appId)
        assertEquals("MySMSApp", appName)
    }

    @Test
    fun `settings gradle registers all 27 planned modules`() {
        val settingsContent = File(repoRoot, "settings.gradle.kts").readText()
        val expectedModules = listOf(
            ":app",
            ":core:model", ":core:common", ":core:database", ":core:telephony",
            ":core:security", ":core:notifications", ":core:designsystem", ":core:logging",
            ":domain",
            ":intelligence:rules", ":intelligence:classifier", ":intelligence:extractors", ":intelligence:scam",
            ":feature:onboarding", ":feature:inbox", ":feature:conversation", ":feature:compose",
            ":feature:reminders", ":feature:finance", ":feature:offers", ":feature:search",
            ":feature:scheduler", ":feature:blocking", ":feature:backup", ":feature:settings", ":feature:applock",
        )
        assertEquals(27, expectedModules.size)
        expectedModules.forEach { modulePath ->
            assertTrue(settingsContent.contains("\"$modulePath\""), "Missing module $modulePath in settings.gradle.kts")
            val moduleDir = File(repoRoot, modulePath.removePrefix(":").replace(":", "/"))
            assertTrue(File(moduleDir, "build.gradle.kts").exists(), "Missing build.gradle.kts for $modulePath")
        }
    }

    @Test
    fun `non-backup modules never import HTTP clients or declare INTERNET permission`() {
        val forbiddenImports = listOf(
            "import okhttp3.",
            "import retrofit2.",
            "import io.ktor.client.",
            "import java.net.HttpURLConnection",
            "import javax.net.ssl.HttpsURLConnection",
            "import com.android.volley.",
        )

        val moduleDirs = listOf("app", "domain", "core", "intelligence", "feature")
            .map { File(repoRoot, it) }

        moduleDirs.forEach { topDir ->
            topDir.walkTopDown()
                .onEnter { it.name != "build" }
                .filter { it.isFile }
                .forEach { file ->
                    val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
                    val isTest = rel.contains("/src/test/") || rel.contains("/src/androidTest/")
                    val isBackupStandard = rel.startsWith("feature/backup/src/standard/")
                    val isBackupMain = rel.startsWith("feature/backup/src/main/")

                    if (!isTest && file.extension == "kt" && !isBackupStandard && !isBackupMain) {
                        val source = file.readText()
                        forbiddenImports.forEach { forbidden ->
                            assertFalse(
                                source.contains(forbidden),
                                "Forbidden HTTP client import '$forbidden' found in $rel",
                            )
                        }
                    }

                    if (!isTest && file.name == "AndroidManifest.xml" && !isBackupStandard) {
                        val xml = file.readText()
                        if (xml.contains("android.permission.INTERNET")) {
                            assertTrue(
                                xml.contains("tools:node=\"remove\""),
                                "Manifest $rel must not grant android.permission.INTERNET outside :feature:backup/src/standard",
                            )
                        }
                    }
                }
        }
    }

    @Test
    fun `merged offline manifests omit INTERNET permission when assembled`() {
        val mergedRoot = File(repoRoot, "app/build/intermediates/merged_manifests")
        if (mergedRoot.exists()) {
            val offlineManifests = mergedRoot.walkTopDown()
                .filter { it.isFile && it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("/offline") }
                .toList()
            offlineManifests.forEach { manifest ->
                assertFalse(
                    manifest.readText().contains("android.permission.INTERNET"),
                    "Offline merged manifest ${manifest.relativeTo(repoRoot)} must not contain android.permission.INTERNET",
                )
            }
        }
    }

    @Test
    fun `all 18 required Phase 1 documents from Section 13 exist`() {
        val requiredDocs = listOf(
            "README.md",
            "SECURITY.md",
            "CHANGELOG.md",
            "docs/ARCHITECTURE.md",
            "docs/DATABASE_SCHEMA.md",
            "docs/PRIVACY.md",
            "docs/PRIVACY_POLICY.md",
            "docs/PERMISSIONS.md",
            "docs/FEATURE_MATRIX.md",
            "docs/DEVELOPMENT_ROADMAP.md",
            "docs/DEVELOPMENT_STATUS.md",
            "docs/TEST_PLAN.md",
            "docs/COMPATIBILITY.md",
            "docs/BACKUP_AND_RESTORE.md",
            "docs/DEPENDENCIES.md",
            "docs/UI_SPEC.md",
            "docs/RELEASE_GUIDE.md",
            "docs/TROUBLESHOOTING.md",
        )
        assertEquals(18, requiredDocs.size)
        requiredDocs.forEach { docPath ->
            val docFile = File(repoRoot, docPath)
            assertTrue(docFile.exists() && docFile.length() > 200L, "Required Phase 1 doc $docPath must exist and be non-trivial")
        }
    }

    @Test
    fun `GitHub Actions workflows use Node 24 actions and valid Android SDK packages`() {
        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml")
        assertTrue(ciWorkflow.exists(), ".github/workflows/ci.yml must exist")
        val ciContent = ciWorkflow.readText()

        assertFalse(
            ciContent.contains("android-actions/setup-android@v3"),
            "ci.yml must not use android-actions/setup-android@v3 (its default 'tools' SDK package was removed upstream)",
        )
        assertTrue(
            ciContent.contains("android-actions/setup-android@v4"),
            "ci.yml must use android-actions/setup-android@v4",
        )
        assertFalse(ciContent.contains("actions/setup-java@v4"), "ci.yml must not use deprecated actions/setup-java@v4")
        assertFalse(ciContent.contains("actions/checkout@v4"), "ci.yml must not use Node 20 actions/checkout@v4")
    }
}
