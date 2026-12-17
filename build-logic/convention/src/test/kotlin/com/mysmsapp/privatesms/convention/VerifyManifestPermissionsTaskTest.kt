package com.mysmsapp.privatesms.convention

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class VerifyManifestPermissionsTaskTest {
    @Test
    fun `source manifest validation scopes network permissions strictly to standard backup`(
        @TempDir tempDir: File,
    ) {
        val networkManifest =
            File(tempDir, "AndroidManifest.xml").apply {
                writeText(
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                        <uses-permission android:name="android.permission.INTERNET" />
                        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
                    </manifest>
                    """.trimIndent(),
                )
            }

        assertTrue(
            ManifestPermissionRules
                .validateSourceManifestXml(
                    manifestFile = networkManifest,
                    displayPath = "feature/backup/src/standard/AndroidManifest.xml",
                    isStandardBackupManifest = true,
                ).isEmpty(),
        )

        val nonBackupViolations =
            ManifestPermissionRules.validateSourceManifestXml(
                manifestFile = networkManifest,
                displayPath = "feature/inbox/src/main/AndroidManifest.xml",
                isStandardBackupManifest = false,
            )
        assertTrue(nonBackupViolations.any { it.contains("android.permission.INTERNET") })
        assertTrue(nonBackupViolations.any { it.contains("android.permission.ACCESS_NETWORK_STATE") })
    }

    @Test
    fun `source manifest validation catches masked INTERNET beside tools-node remove and forbidden perms`(
        @TempDir tempDir: File,
    ) {
        val maskedManifest =
            File(tempDir, "MaskedManifest.xml").apply {
                writeText(
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        xmlns:tools="http://schemas.android.com/tools">
                        <uses-permission android:name="android.permission.INTERNET" tools:node="remove" />
                        <uses-permission-sdk-23 android:name="android.permission.INTERNET" />
                        <uses-permission android:name="android.permission.CAMERA" />
                        <uses-permission android:name="android.permission.BLUETOOTH_SCAN" />
                    </manifest>
                    """.trimIndent(),
                )
            }

        val violations =
            ManifestPermissionRules.validateSourceManifestXml(
                manifestFile = maskedManifest,
                displayPath = "app/src/offline/AndroidManifest.xml",
                isStandardBackupManifest = false,
            )

        assertTrue(violations.any { it.contains("uses-permission-sdk-23") && it.contains("INTERNET") })
        assertTrue(violations.any { it.contains("CAMERA") })
        assertTrue(violations.any { it.contains("BLUETOOTH_SCAN") })
    }

    @Test
    fun `merged manifest validation enforces flavor network rules, core SMS perms, and allowBackup false`(
        @TempDir tempDir: File,
    ) {
        val validOffline = writeMergedManifest(File(tempDir, "offline-valid.xml"), isOffline = true)
        assertTrue(
            ManifestPermissionRules
                .validateMergedManifestXml(
                    manifestFile = validOffline,
                    variantName = "offlineRelease",
                    isOfflineFlavor = true,
                    baseApplicationId = BASE_APP_ID,
                ).isEmpty(),
        )

        val validStandard = writeMergedManifest(File(tempDir, "standard-valid.xml"), isOffline = false)
        assertTrue(
            ManifestPermissionRules
                .validateMergedManifestXml(
                    manifestFile = validStandard,
                    variantName = "standardRelease",
                    isOfflineFlavor = false,
                    baseApplicationId = BASE_APP_ID,
                ).isEmpty(),
        )

        val leakyOffline =
            writeMergedManifest(
                file = File(tempDir, "offline-leaky.xml"),
                isOffline = true,
                extraPermissions = listOf("android.permission.INTERNET"),
                allowBackup = "true",
            )
        val leakyViolations =
            ManifestPermissionRules.validateMergedManifestXml(
                manifestFile = leakyOffline,
                variantName = "offlineRelease",
                isOfflineFlavor = true,
                baseApplicationId = BASE_APP_ID,
            )
        assertTrue(leakyViolations.any { it.contains("MUST NOT contain network permission 'android.permission.INTERNET'") })
        assertTrue(leakyViolations.any { it.contains("allowBackup=\"false\"") })
    }

    @Test
    fun `task action succeeds and writes report for compliant source, merged manifests, and catalog`(
        @TempDir tempDir: File,
    ) {
        val fixtures = createCompliantTaskFixtures(tempDir)
        val report = File(tempDir, "reports/manifest-pass.txt")
        val task = registerManifestTask(tempDir, "verifyManifestPass", fixtures, report)

        task.verify()

        assertTrue(report.isFile)
        val reportText = report.readText()
        assertTrue(reportText.contains("MERGED offlineRelease"))
        assertTrue(reportText.contains("MERGED standardRelease"))
        assertTrue(!reportText.contains("VIOLATION:"))
    }

    @Test
    fun `task action fails and writes report when catalog contains forbidden telemetry token`(
        @TempDir tempDir: File,
    ) {
        val fixtures = createCompliantTaskFixtures(tempDir)
        fixtures.catalogFile.appendText("\nfirebase-analytics = \"com.google.firebase:firebase-analytics:22.0.0\"\n")

        val report = File(tempDir, "reports/manifest-fail.txt")
        val task = registerManifestTask(tempDir, "verifyManifestFail", fixtures, report)

        val error = assertThrows(GradleException::class.java) { task.verify() }

        assertTrue(error.message.orEmpty().contains("firebase-analytics"))
        assertTrue(report.isFile)
        assertTrue(report.readText().contains("VIOLATION:"))
    }

    private data class ManifestTaskFixtures(
        val catalogFile: File,
        val standardBackupSource: File,
        val offlineSource: File,
        val offlineDebugMerged: File,
        val offlineReleaseMerged: File,
        val standardDebugMerged: File,
        val standardReleaseMerged: File,
    )

    private fun createCompliantTaskFixtures(tempDir: File): ManifestTaskFixtures {
        val catalog =
            File(tempDir, "gradle/libs.versions.toml").apply {
                parentFile.mkdirs()
                writeText("[libraries]\njunit-jupiter-api = { group = \"org.junit.jupiter\", name = \"junit-jupiter-api\" }\n")
            }
        val standardBackupSource =
            File(tempDir, "feature/backup/src/standard/AndroidManifest.xml").apply {
                parentFile.mkdirs()
                writeText(
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                        <uses-permission android:name="android.permission.INTERNET" />
                        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
                    </manifest>
                    """.trimIndent(),
                )
            }
        val offlineSource =
            File(tempDir, "app/src/offline/AndroidManifest.xml").apply {
                parentFile.mkdirs()
                writeText(
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        xmlns:tools="http://schemas.android.com/tools">
                        <uses-permission android:name="android.permission.INTERNET" tools:node="remove" />
                        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" tools:node="remove" />
                    </manifest>
                    """.trimIndent(),
                )
            }
        return ManifestTaskFixtures(
            catalogFile = catalog,
            standardBackupSource = standardBackupSource,
            offlineSource = offlineSource,
            offlineDebugMerged = writeMergedManifest(File(tempDir, "merged/offlineDebug.xml"), isOffline = true),
            offlineReleaseMerged = writeMergedManifest(File(tempDir, "merged/offlineRelease.xml"), isOffline = true),
            standardDebugMerged = writeMergedManifest(File(tempDir, "merged/standardDebug.xml"), isOffline = false),
            standardReleaseMerged = writeMergedManifest(File(tempDir, "merged/standardRelease.xml"), isOffline = false),
        )
    }

    private fun registerManifestTask(
        tempDir: File,
        taskName: String,
        fixtures: ManifestTaskFixtures,
        report: File,
    ): VerifyManifestPermissionsTask {
        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        return project.tasks
            .register(taskName, VerifyManifestPermissionsTask::class.java) {
                baseApplicationId.set(BASE_APP_ID)
                versionCatalogFile.set(fixtures.catalogFile)
                standardBackupSourceManifest.set(fixtures.standardBackupSource)
                sourceManifests.from(fixtures.standardBackupSource, fixtures.offlineSource)
                offlineDebugMergedManifest.set(fixtures.offlineDebugMerged)
                offlineReleaseMergedManifest.set(fixtures.offlineReleaseMerged)
                standardDebugMergedManifest.set(fixtures.standardDebugMerged)
                standardReleaseMergedManifest.set(fixtures.standardReleaseMerged)
                reportFile.set(report)
            }.get()
    }

    private fun writeMergedManifest(
        file: File,
        isOffline: Boolean,
        extraPermissions: List<String> = emptyList(),
        allowBackup: String = "false",
    ): File {
        file.parentFile.mkdirs()
        val pkg = if (isOffline) "$BASE_APP_ID.offline" else BASE_APP_ID
        val xml =
            buildString {
                appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
                appendLine("""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$pkg">""")
                appendLine("""    <uses-permission android:name="android.permission.READ_SMS" />""")
                appendLine("""    <uses-permission android:name="android.permission.SEND_SMS" />""")
                appendLine("""    <uses-permission android:name="android.permission.RECEIVE_SMS" />""")
                appendLine("""    <uses-permission android:name="android.permission.RECEIVE_MMS" />""")
                appendLine("""    <uses-permission android:name="android.permission.RECEIVE_WAP_PUSH" />""")
                appendLine("""    <uses-permission android:name="android.permission.WAKE_LOCK" />""")
                appendLine("""    <uses-permission android:name="$pkg.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />""")
                if (!isOffline) {
                    appendLine("""    <uses-permission android:name="android.permission.INTERNET" />""")
                    appendLine("""    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />""")
                }
                extraPermissions.forEach { perm ->
                    appendLine("""    <uses-permission android:name="$perm" />""")
                }
                appendLine("""    <application android:allowBackup="$allowBackup" />""")
                appendLine("</manifest>")
            }
        file.writeText(xml)
        return file
    }

    companion object {
        private const val BASE_APP_ID = "com.mysmsapp.privatesms"
    }
}
