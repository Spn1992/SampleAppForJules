package com.mysmsapp.privatesms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ArchitectureAndManifestGuardrailTest {
    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    @Test
    fun httpClients_areScopedStrictlyToFeatureBackupStandardFlavor() {
        val root = repoRoot()
        val nonBackupBuildFiles =
            listOf(
                File(root, "app/build.gradle.kts"),
                File(root, "core/model/build.gradle.kts"),
                File(root, "core/security/build.gradle.kts"),
                File(root, "core/designsystem/build.gradle.kts"),
                File(root, "core/telephony/build.gradle.kts"),
                File(root, "feature/onboarding/build.gradle.kts"),
                File(root, "feature/settings/build.gradle.kts"),
            )
        for (file in nonBackupBuildFiles) {
            val content = file.readText()
            assertFalse("${file.path} must not depend on okhttp", content.contains("okhttp"))
            assertFalse("${file.path} must not depend on ktor", content.contains("ktor"))
            assertFalse("${file.path} must not depend on retrofit", content.contains("retrofit"))
        }

        val backupBuild = File(root, "feature/backup/build.gradle.kts").readText()
        assertTrue(backupBuild.contains("standardImplementation(libs.okhttp)"))
        assertFalse(backupBuild.contains("\nimplementation(libs.okhttp)"))
        assertFalse(backupBuild.contains("offlineImplementation(libs.okhttp)"))
    }

    @Test
    fun manifests_omitInternetInOfflineFlavor_andNeverRequestForbiddenPermissionsOrScopes() {
        val root = repoRoot()
        val offlineManifest = File(root, "feature/backup/src/offline/AndroidManifest.xml").readText()
        val mainBackupManifest = File(root, "feature/backup/src/main/AndroidManifest.xml").readText()
        val appManifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        val standardManifest = File(root, "feature/backup/src/standard/AndroidManifest.xml").readText()

        assertFalse(offlineManifest.contains("android.permission.INTERNET"))
        assertFalse(mainBackupManifest.contains("android.permission.INTERNET"))
        assertFalse(appManifest.contains("android.permission.INTERNET"))
        assertTrue(standardManifest.contains("android.permission.INTERNET"))

        // If merged manifests have already been built, verify them as well.
        val mergedOffline =
            File(
                root,
                "app/build/intermediates/merged_manifests/offlineDebug/processOfflineDebugManifest/AndroidManifest.xml",
            )
        if (mergedOffline.exists()) {
            val mergedText = mergedOffline.readText()
            assertFalse(
                "Offline merged manifest must not contain INTERNET permission",
                mergedText.contains("android.permission.INTERNET"),
            )
            assertFalse(
                "Offline merged manifest must not contain MANAGE_EXTERNAL_STORAGE",
                mergedText.contains("MANAGE_EXTERNAL_STORAGE"),
            )
        }

        // Scan Kotlin & XML sources to guarantee no MANAGE_EXTERNAL_STORAGE or broad drive scope exists.
        val sourceRoots =
            listOf(
                File(root, "app/src/main"),
                File(root, "core/model/src/main"),
                File(root, "core/security/src/main"),
                File(root, "core/designsystem/src/main"),
                File(root, "core/telephony/src/main"),
                File(root, "feature/onboarding/src/main"),
                File(root, "feature/settings/src/main"),
                File(root, "feature/backup/src/main"),
                File(root, "feature/backup/src/standard"),
                File(root, "feature/backup/src/offline"),
            )
        val broadDriveScopeRegex = Regex("""https://www\.googleapis\.com/auth/drive(?![.\w])""")
        for (srcRoot in sourceRoots) {
            srcRoot
                .walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
                .forEach { file ->
                    val text = file.readText()
                    assertFalse(
                        "${file.path} must never request MANAGE_EXTERNAL_STORAGE",
                        text.contains("MANAGE_EXTERNAL_STORAGE"),
                    )
                    assertFalse(
                        "${file.path} must never request broad Google Drive scope",
                        broadDriveScopeRegex.containsMatchIn(text),
                    )
                }
        }
    }

    @Test
    fun documentationAndSpecUpdates_coverSafPrimaryAndVisibleDriveFile() {
        val root = repoRoot()
        val spec = File(root, "SPEC.md").readText()
        val backupDoc = File(root, "docs/BACKUP_AND_RESTORE.md").readText()

        assertTrue(spec.contains("drive.file"))
        assertTrue(spec.contains("takePersistableUriPermission"))
        assertTrue(spec.contains("invalid_grant"))
        assertTrue(spec.contains("client_user_mismatch"))

        assertTrue(backupDoc.contains("PSMSBAK1"))
        assertTrue(backupDoc.contains("drive.google.com"))
        assertTrue(backupDoc.contains("ACTION_OPEN_DOCUMENT_TREE"))
    }
}
