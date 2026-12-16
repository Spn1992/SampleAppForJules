package com.mysmsapp.privatesms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.util.Properties
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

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
        val props =
            Properties().apply {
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
        val expectedModules =
            listOf(
                ":app",
                ":core:model",
                ":core:common",
                ":core:database",
                ":core:telephony",
                ":core:security",
                ":core:notifications",
                ":core:designsystem",
                ":core:logging",
                ":domain",
                ":intelligence:rules",
                ":intelligence:classifier",
                ":intelligence:extractors",
                ":intelligence:scam",
                ":feature:onboarding",
                ":feature:inbox",
                ":feature:conversation",
                ":feature:compose",
                ":feature:reminders",
                ":feature:finance",
                ":feature:offers",
                ":feature:search",
                ":feature:scheduler",
                ":feature:blocking",
                ":feature:backup",
                ":feature:settings",
                ":feature:applock",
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
        val forbiddenImports =
            listOf(
                "import okhttp3.",
                "import retrofit2.",
                "import io.ktor.client.",
                "import io.ktor.network.",
                "import java.net.*",
                "import java.net.http.",
                "import javax.net.*",
                "import java.net.URLConnection",
                "import java.net.HttpURLConnection",
                "import javax.net.ssl.HttpsURLConnection",
                "import java.net.Socket",
                "import java.nio.channels.SocketChannel",
                "import com.android.volley.",
                "import org.chromium.net.",
                "import coil3.network.",
                "import coil.network.",
                "import org.apache.hc.client5.",
                "import android.app.DownloadManager",
                "import android.webkit.WebView",
                "import android.net.DnsResolver",
            )
        val exactJavaNetUrlImport = Regex("""^\s*import\s+java\.net\.URL\s*;?\s*$""", RegexOption.MULTILINE)

        val moduleDirs =
            listOf("app", "domain", "core", "intelligence", "feature")
                .map { File(repoRoot, it) }

        moduleDirs.forEach { topDir ->
            topDir
                .walkTopDown()
                .onEnter { it.name != "build" }
                .filter { it.isFile }
                .forEach { file ->
                    val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
                    val isTest = rel.contains("/src/test") || rel.contains("/src/androidTest")
                    val isBackupStandard = rel.startsWith("feature/backup/src/standard/")

                    if (!isTest && (file.extension == "kt" || file.extension == "java") && !isBackupStandard) {
                        val source = stripComments(file.readText())
                        forbiddenImports.forEach { forbidden ->
                            assertFalse(
                                source.contains(forbidden),
                                "Forbidden network/HTTP import '$forbidden' found in $rel",
                            )
                        }
                        assertFalse(
                            exactJavaNetUrlImport.containsMatchIn(source),
                            "Forbidden java.net.URL import found in $rel",
                        )
                    }

                    if (!isTest && file.name == "AndroidManifest.xml") {
                        val isStandardBackupManifest = rel == "feature/backup/src/standard/AndroidManifest.xml"
                        val violations =
                            validateSourceManifestDom(
                                doc = parseManifestXml(file.readText()),
                                displayPath = rel,
                                isStandardBackupManifest = isStandardBackupManifest,
                            )
                        assertTrue(
                            violations.isEmpty(),
                            "XML DOM manifest policy violations in $rel:\n${violations.joinToString("\n")}",
                        )
                    }
                }
        }
    }

    @Test
    fun `merged offline manifests omit INTERNET permission when assembled`() {
        val mergedRoot = File(repoRoot, "app/build/intermediates/merged_manifests")
        if (mergedRoot.exists()) {
            val allMerged =
                mergedRoot
                    .walkTopDown()
                    .filter { it.isFile && it.name == "AndroidManifest.xml" }
                    .toList()

            allMerged.forEach { manifest ->
                val rel = manifest.relativeTo(repoRoot).invariantSeparatorsPath
                val isOffline = rel.contains("/offline")
                val isStandard = rel.contains("/standard")
                if (!isOffline && !isStandard) return@forEach

                val violations =
                    validateMergedManifestDom(
                        doc = parseManifestXml(manifest.readText()),
                        displayPath = rel,
                        isOfflineFlavor = isOffline,
                    )
                assertTrue(
                    violations.isEmpty(),
                    "Merged manifest XML DOM policy violations in $rel:\n${violations.joinToString("\n")}",
                )
            }
        }
    }

    @Test
    fun `XML DOM manifest checker rejects masked INTERNET beside tools node remove and all 12 unapproved permissions`() {
        val maskedOfflineXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:tools="http://schemas.android.com/tools">
                <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" tools:node="remove" />
                <uses-permission android:name="android.permission.INTERNET" />
            </manifest>
            """.trimIndent()
        val maskedViolations =
            validateSourceManifestDom(
                doc = parseManifestXml(maskedOfflineXml),
                displayPath = "app/src/offline/AndroidManifest.xml",
                isStandardBackupManifest = false,
            )
        assertTrue(
            maskedViolations.any { it.contains("android.permission.INTERNET") },
            "Expected XML DOM check to catch <uses-permission android:name='android.permission.INTERNET' /> beside a sibling tools:node='remove'",
        )

        val sdk23MaskedXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:tools="http://schemas.android.com/tools">
                <uses-permission android:name="android.permission.INTERNET" tools:node="remove" />
                <uses-permission-sdk-23 android:name="android.permission.INTERNET" />
            </manifest>
            """.trimIndent()
        val sdk23Violations =
            validateSourceManifestDom(
                doc = parseManifestXml(sdk23MaskedXml),
                displayPath = "feature/inbox/src/main/AndroidManifest.xml",
                isStandardBackupManifest = false,
            )
        assertTrue(
            sdk23Violations.any { it.contains("uses-permission-sdk-23") && it.contains("android.permission.INTERNET") },
            "Expected XML DOM check to catch <uses-permission-sdk-23> INTERNET grant beside <uses-permission tools:node='remove' />",
        )

        val twelveUnapprovedPermissions =
            listOf(
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_BACKGROUND_LOCATION",
                "android.permission.CAMERA",
                "android.permission.RECORD_AUDIO",
                "android.permission.READ_CALL_LOG",
                "android.permission.WRITE_CALL_LOG",
                "android.permission.PROCESS_OUTGOING_CALLS",
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE",
                "android.permission.MANAGE_EXTERNAL_STORAGE",
                "android.permission.NEARBY_WIFI_DEVICES",
            )
        assertEquals(12, twelveUnapprovedPermissions.size)

        for (unapproved in twelveUnapprovedPermissions) {
            val sourceWithUnapproved =
                """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <uses-permission android:name="$unapproved" />
                </manifest>
                """.trimIndent()
            assertTrue(
                validateSourceManifestDom(
                    doc = parseManifestXml(sourceWithUnapproved),
                    displayPath = "feature/backup/src/standard/AndroidManifest.xml",
                    isStandardBackupManifest = true,
                ).any { it.contains(unapproved) },
                "Expected source manifest check to reject $unapproved even in :feature:backup/src/standard",
            )

            for (isOffline in listOf(true, false)) {
                val mergedXml =
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        package="com.mysmsapp.privatesms${if (isOffline) ".offline" else ""}">
                        <uses-permission android:name="android.permission.READ_SMS" />
                        <uses-permission android:name="android.permission.SEND_SMS" />
                        <uses-permission android:name="android.permission.RECEIVE_SMS" />
                        <uses-permission android:name="android.permission.RECEIVE_MMS" />
                        <uses-permission android:name="android.permission.RECEIVE_WAP_PUSH" />
                        ${if (!isOffline) {
                        """
                        <uses-permission android:name="android.permission.INTERNET" />
                        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
                        """
                    } else {
                        ""
                    }}
                        <uses-permission android:name="com.mysmsapp.privatesms${if (isOffline) ".offline" else ""}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
                        <uses-permission android:name="$unapproved" />
                    </manifest>
                    """.trimIndent()
                assertTrue(
                    validateMergedManifestDom(
                        doc = parseManifestXml(mergedXml),
                        displayPath = if (isOffline) "offlineRelease" else "standardRelease",
                        isOfflineFlavor = isOffline,
                    ).any { it.contains(unapproved) },
                    "Expected merged manifest check (offline=$isOffline) to reject $unapproved",
                )
            }
        }
    }

    @Test
    fun `all 18 required Phase 1 documents from Section 13 exist`() {
        val requiredDocs =
            listOf(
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

        val setupAction = File(repoRoot, ".github/actions/setup-android-gradle/action.yml")
        val combinedCiContent =
            if (setupAction.exists()) {
                ciContent + "\n" + setupAction.readText()
            } else {
                ciContent
            }

        assertFalse(
            combinedCiContent.contains("android-actions/setup-android@v3"),
            "ci.yml and its composite actions must not use android-actions/setup-android@v3 (its default 'tools' SDK package was removed upstream)",
        )
        val pinnedSetupAndroidRegex =
            Regex("""uses:\s*android-actions/setup-android@[0-9a-f]{40}\s+#\s*v4(?:\.[0-9]+)*\b""")
        assertTrue(
            pinnedSetupAndroidRegex.containsMatchIn(combinedCiContent),
            "ci.yml (or setup-android-gradle) must pin android-actions/setup-android to a 40-char SHA with a # v4 comment",
        )
        assertFalse(
            combinedCiContent.contains("actions/setup-java@v4"),
            "ci.yml and its composite actions must not use deprecated actions/setup-java@v4",
        )
        assertFalse(
            combinedCiContent.contains("actions/checkout@v4"),
            "ci.yml and its composite actions must not use Node 20 actions/checkout@v4",
        )

        val usesLineRegex = Regex("""^\s*(?:-\s+)?uses:\s*(.+)$""")
        val pinnedExternalActionRegex =
            Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_./-]+)?@[0-9a-f]{40}(?:\s+#.*)?$""")
        val yamlFiles =
            listOf(File(repoRoot, ".github/workflows"), File(repoRoot, ".github/actions"))
                .filter(File::exists)
                .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "yml" || it.extension == "yaml") }.toList() }
        assertTrue(yamlFiles.isNotEmpty(), "Expected GitHub Actions workflow/action YAML files under .github/")

        val unpinnedUses =
            yamlFiles.flatMap { file ->
                val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
                file.readLines().mapIndexedNotNull { idx, rawLine ->
                    val trimmedLine = rawLine.trim()
                    if (trimmedLine.startsWith("#")) return@mapIndexedNotNull null
                    val value =
                        usesLineRegex
                            .matchEntire(rawLine)
                            ?.groupValues
                            ?.get(1)
                            ?.trim() ?: return@mapIndexedNotNull null
                    if (value.startsWith("./")) return@mapIndexedNotNull null
                    if (pinnedExternalActionRegex.matches(value)) null else "$relPath:${idx + 1}: $value"
                }
            }
        assertTrue(
            unpinnedUses.isEmpty(),
            "All external GitHub Actions uses: references must be pinned to 40-char commit SHAs:\n${unpinnedUses.joinToString("\n")}",
        )
    }

    private fun stripComments(content: String): String =
        content
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")

    private fun parseManifestXml(xmlContent: String): Document {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(xmlContent)))
    }

    private fun validateSourceManifestDom(
        doc: Document,
        displayPath: String,
        isStandardBackupManifest: Boolean,
    ): List<String> {
        val violations = mutableListOf<String>()
        val allNodes = doc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val el = allNodes.item(i) as? Element ?: continue
            val tag = el.localName ?: el.tagName
            if (tag != "uses-permission" && tag != "uses-permission-sdk-23") continue

            val perm =
                el
                    .getAttributeNS(ANDROID_NS, "name")
                    .ifBlank { el.getAttribute("android:name") }
                    .trim()
            val toolsNode =
                el
                    .getAttributeNS(TOOLS_NS, "node")
                    .ifBlank { el.getAttribute("tools:node") }
                    .trim()
            val isRemove =
                toolsNode.split(',').map { it.trim() }.any {
                    it.equals("remove", ignoreCase = true) || it.equals("removeAll", ignoreCase = true)
                }

            if (perm.isEmpty() && !toolsNode.equals("removeAll", ignoreCase = true)) {
                violations += "$displayPath: <$tag> missing android:name"
                continue
            }
            if (isRemove) continue

            when {
                perm in STANDARD_BACKUP_NETWORK_PERMISSIONS -> {
                    if (!isStandardBackupManifest) {
                        violations += "$displayPath: <$tag> grants '$perm' outside feature/backup/src/standard/AndroidManifest.xml"
                    }
                }
                perm !in BASE_APPROVED_PERMISSIONS -> {
                    violations += "$displayPath: <$tag> grants unapproved permission '$perm'"
                }
            }
        }
        return violations
    }

    private fun validateMergedManifestDom(
        doc: Document,
        displayPath: String,
        isOfflineFlavor: Boolean,
    ): List<String> {
        val violations = mutableListOf<String>()
        val manifestPkg =
            doc.documentElement
                ?.getAttribute("package")
                ?.trim()
                .orEmpty()
        val dynamicPermRegex =
            Regex(
                "^com\\.mysmsapp\\.privatesms(\\.[a-z][a-z0-9_]*)*\\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$",
            )

        val granted = mutableSetOf<String>()
        val allNodes = doc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val el = allNodes.item(i) as? Element ?: continue
            val tag = el.localName ?: el.tagName
            if (tag != "uses-permission" && tag != "uses-permission-sdk-23") continue

            val perm =
                el
                    .getAttributeNS(ANDROID_NS, "name")
                    .ifBlank { el.getAttribute("android:name") }
                    .trim()
            val toolsNode =
                el
                    .getAttributeNS(TOOLS_NS, "node")
                    .ifBlank { el.getAttribute("tools:node") }
                    .trim()
            if (toolsNode.split(',').any { it.trim().equals("remove", ignoreCase = true) }) {
                violations += "$displayPath: merged manifest contains unmerged tools:node='$toolsNode' on '$perm'"
                continue
            }
            granted += perm

            val isDynamicPerm =
                if (manifestPkg.isNotEmpty()) {
                    perm == "$manifestPkg.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" && dynamicPermRegex.matches(perm)
                } else {
                    dynamicPermRegex.matches(perm)
                }
            if (isDynamicPerm) continue

            if (perm in STANDARD_BACKUP_NETWORK_PERMISSIONS) {
                if (isOfflineFlavor) {
                    violations += "$displayPath: offline merged manifest must not contain '$perm'"
                }
                continue
            }

            if (perm !in (BASE_APPROVED_PERMISSIONS + MERGED_TRANSITIVE_PERMISSIONS)) {
                violations += "$displayPath: merged manifest contains unapproved permission '$perm' in <$tag>"
            }
        }

        if (!isOfflineFlavor) {
            for (netPerm in STANDARD_BACKUP_NETWORK_PERMISSIONS) {
                if (netPerm !in granted) {
                    violations += "$displayPath: standard merged manifest missing expected '$netPerm'"
                }
            }
        }
        return violations
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"

        private val BASE_APPROVED_PERMISSIONS =
            setOf(
                "android.permission.READ_SMS",
                "android.permission.SEND_SMS",
                "android.permission.RECEIVE_SMS",
                "android.permission.RECEIVE_MMS",
                "android.permission.RECEIVE_WAP_PUSH",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.READ_CONTACTS",
                "android.permission.READ_PHONE_STATE",
                "android.permission.READ_PHONE_NUMBERS",
                "android.permission.SCHEDULE_EXACT_ALARM",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.VIBRATE",
                "android.permission.USE_BIOMETRIC",
                "android.permission.FOREGROUND_SERVICE",
            )

        private val MERGED_TRANSITIVE_PERMISSIONS =
            setOf(
                "android.permission.WAKE_LOCK",
            )

        private val STANDARD_BACKUP_NETWORK_PERMISSIONS =
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
            )
    }
}
