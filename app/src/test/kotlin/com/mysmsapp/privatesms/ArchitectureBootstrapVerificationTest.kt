package com.mysmsapp.privatesms

import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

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
    fun `settings gradle registers all 28 planned modules including lint-checks`() {
        val settingsContent = File(repoRoot, "settings.gradle.kts").readText()
        val expectedModules = listOf(
            ":app",
            ":lint-checks",
            ":core:model", ":core:common", ":core:database", ":core:telephony",
            ":core:security", ":core:notifications", ":core:designsystem", ":core:logging",
            ":domain",
            ":intelligence:rules", ":intelligence:classifier", ":intelligence:extractors", ":intelligence:scam",
            ":feature:onboarding", ":feature:inbox", ":feature:conversation", ":feature:compose",
            ":feature:reminders", ":feature:finance", ":feature:offers", ":feature:search",
            ":feature:scheduler", ":feature:blocking", ":feature:backup", ":feature:settings", ":feature:applock",
        )
        assertEquals(28, expectedModules.size)
        expectedModules.forEach { modulePath ->
            assertTrue(settingsContent.contains("\"$modulePath\""), "Missing module $modulePath in settings.gradle.kts")
            val moduleDir = File(repoRoot, modulePath.removePrefix(":").replace(":", "/"))
            assertTrue(File(moduleDir, "build.gradle.kts").exists(), "Missing build.gradle.kts for $modulePath")
        }
    }

    @Test
    fun `non-backup-standard modules never use HTTP or platform network APIs or unauthorized manifest permissions`() {
        val forbiddenSourcePatterns = listOf(
            Regex("""\bokhttp3\."""),
            Regex("""\bretrofit2\."""),
            Regex("""\bio\.ktor\.client\."""),
            Regex("""\bcom\.android\.volley\."""),
            Regex("""\borg\.chromium\.net\."""),
            Regex("""\bjava\.net\.URL\b"""),
            Regex("""\bjava\.net\.URLConnection\b"""),
            Regex("""\bjava\.net\.HttpURLConnection\b"""),
            Regex("""\bjavax\.net\.ssl\.HttpsURLConnection\b"""),
            Regex("""\bjava\.net\.Socket\b"""),
            Regex("""\bjava\.nio\.channels\.SocketChannel\b"""),
            Regex("""\bandroid\.app\.DownloadManager\b"""),
            Regex("""\bandroid\.webkit\.WebView\b"""),
            Regex("""\bandroid\.net\.DnsResolver\b"""),
        )
        val testSourceSetRegex = Regex("""/src/(test|androidTest)[A-Za-z0-9_]*/""")
        val dbf = createSafeDocumentBuilderFactory()

        val moduleDirs = listOf("app", "domain", "core", "intelligence", "feature")
            .map { File(repoRoot, it) }

        moduleDirs.forEach { topDir ->
            topDir.walkTopDown()
                .onEnter { it.name != "build" }
                .filter { it.isFile }
                .forEach { file ->
                    val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
                    val isTest = testSourceSetRegex.containsMatchIn("/$rel")
                    val isBackupStandard = rel.startsWith("feature/backup/src/standard/")

                    if (!isTest && (file.extension == "kt" || file.extension == "java") && !isBackupStandard) {
                        val source = file.readText()
                        forbiddenSourcePatterns.forEach { pattern ->
                            assertFalse(
                                pattern.containsMatchIn(source),
                                "Forbidden network API matching '${pattern.pattern}' found in $rel (only feature/backup/src/standard/ may use network APIs)",
                            )
                        }
                    }

                    if (!isTest && file.name == "AndroidManifest.xml") {
                        val doc = dbf.newDocumentBuilder().parse(file)
                        val manifestPkg = doc.documentElement.getAttribute("package").trim().ifEmpty { null }
                        extractActiveManifestPermissions(doc.documentElement).forEach { perm ->
                            assertFalse(
                                perm in STRICTLY_FORBIDDEN_PERMISSIONS,
                                "Manifest $rel declares strictly forbidden permission '$perm' (docs/PERMISSIONS.md Section 3)",
                            )
                            if (perm in STANDARD_ONLY_NETWORK_PERMISSIONS) {
                                assertTrue(
                                    isBackupStandard,
                                    "Manifest $rel must not grant '$perm' outside feature/backup/src/standard/AndroidManifest.xml",
                                )
                            } else {
                                assertTrue(
                                    perm in COMMON_ALLOWED_PERMISSIONS || isDynamicReceiverPermission(perm, manifestPkg),
                                    "Manifest $rel declares unapproved permission '$perm' outside docs/PERMISSIONS.md Section 2",
                                )
                            }
                        }
                    }
                }
        }
    }

    @Test
    fun `merged manifests enforce flavor permission allowlists when assembled`() {
        val mergedRoot = File(repoRoot, "app/build/intermediates/merged_manifests")
        if (mergedRoot.exists()) {
            val dbf = createSafeDocumentBuilderFactory()
            val mergedManifests = mergedRoot.walkTopDown()
                .filter { it.isFile && it.name == "AndroidManifest.xml" }
                .toList()
            mergedManifests.forEach { manifest ->
                val relPath = manifest.relativeTo(repoRoot).invariantSeparatorsPath
                val isOffline = relPath.contains("/offline")
                val isStandard = relPath.contains("/standard")
                if (!isOffline && !isStandard) return@forEach

                val doc = dbf.newDocumentBuilder().parse(manifest)
                val manifestPkg = doc.documentElement.getAttribute("package").trim().ifEmpty { null }
                val activePerms = extractActiveManifestPermissions(doc.documentElement)

                activePerms.forEach { perm ->
                    assertFalse(
                        perm in STRICTLY_FORBIDDEN_PERMISSIONS,
                        "Merged manifest $relPath contains strictly forbidden permission '$perm'",
                    )
                    if (isOffline) {
                        assertFalse(
                            perm in STANDARD_ONLY_NETWORK_PERMISSIONS,
                            "Offline merged manifest $relPath must not contain network permission '$perm'",
                        )
                    }
                    val allowed = perm in COMMON_ALLOWED_PERMISSIONS ||
                        perm == "android.permission.WAKE_LOCK" ||
                        isDynamicReceiverPermission(perm, manifestPkg) ||
                        (isStandard && perm in STANDARD_ONLY_NETWORK_PERMISSIONS)
                    assertTrue(
                        allowed,
                        "Merged manifest $relPath contains unauthorized permission '$perm'",
                    )
                }

                if (isStandard) {
                    assertTrue(
                        "android.permission.INTERNET" in activePerms &&
                            "android.permission.ACCESS_NETWORK_STATE" in activePerms,
                        "Standard merged manifest $relPath must include INTERNET and ACCESS_NETWORK_STATE from :feature:backup",
                    )
                }
            }
        }
    }

    private fun createSafeDocumentBuilderFactory(): DocumentBuilderFactory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }

    private fun extractActiveManifestPermissions(root: Element): Set<String> {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val toolsNs = "http://schemas.android.com/tools"
        val active = linkedSetOf<String>()
        for (tag in listOf("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m")) {
            val nodes = root.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                val toolsNode = el.getAttributeNS(toolsNs, "node")
                    .ifEmpty { el.getAttribute("tools:node") }
                    .trim()
                if (toolsNode == "remove" || toolsNode == "removeAll") continue
                val name = el.getAttributeNS(androidNs, "name")
                    .ifEmpty { el.getAttribute("android:name") }
                    .trim()
                if (name.isNotEmpty()) {
                    active += name
                }
            }
        }
        return active
    }

    private fun isDynamicReceiverPermission(permission: String, manifestPkg: String?): Boolean {
        if (permission == "\${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") return true
        if (!manifestPkg.isNullOrEmpty() &&
            permission == "$manifestPkg.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        ) {
            return true
        }
        return Regex("""^com\.mysmsapp\.privatesms(\.[a-z][a-z0-9_]*)*\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$""")
            .matches(permission)
    }

    companion object {
        private val COMMON_ALLOWED_PERMISSIONS = setOf(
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

        private val STANDARD_ONLY_NETWORK_PERMISSIONS = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )

        private val STRICTLY_FORBIDDEN_PERMISSIONS = setOf(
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
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.MANAGE_ENHANCED_CONFIRMATION_STATES",
        )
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
