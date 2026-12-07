package com.mysmsapp.privatesms

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SecurityAndManifestGuardrailsTest {

    @Test
    fun `merged AndroidManifest enforces flavor network isolation and disables allowBackup`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val dynamicReceiverPermission = "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"

        // 1. Explicitly reject all 12+ unapproved / strictly forbidden permissions across standard and offline flavors.
        for (forbidden in STRICTLY_FORBIDDEN_PERMISSIONS) {
            assertFalse(
                "Permission '$forbidden' is strictly forbidden by docs/PERMISSIONS.md",
                forbidden in requestedPermissions,
            )
        }

        // 2. Enforce closed flavor allowlist from docs/PERMISSIONS.md Section 2 + core-ktx dynamic receiver + WorkManager WAKE_LOCK.
        val baseAllowedForMerged = BASE_APPROVED_PERMISSIONS +
            MERGED_TRANSITIVE_PERMISSIONS +
            dynamicReceiverPermission

        val allowedPermissions = if (BuildConfig.OFFLINE_ONLY) {
            assertFalse(
                "INTERNET permission is strictly forbidden in offline flavor",
                Manifest.permission.INTERNET in requestedPermissions,
            )
            assertFalse(
                "ACCESS_NETWORK_STATE permission is strictly forbidden in offline flavor",
                Manifest.permission.ACCESS_NETWORK_STATE in requestedPermissions,
            )
            baseAllowedForMerged
        } else {
            // In standard flavor, network permissions are contributed solely by :feature:backup (Drive E2E sync)
            assertTrue(
                "Standard flavor expects INTERNET permission solely from :feature:backup",
                Manifest.permission.INTERNET in requestedPermissions,
            )
            assertTrue(
                "Standard flavor expects ACCESS_NETWORK_STATE permission from :feature:backup",
                Manifest.permission.ACCESS_NETWORK_STATE in requestedPermissions,
            )
            baseAllowedForMerged + STANDARD_BACKUP_NETWORK_PERMISSIONS
        }

        val unapprovedPermissions = requestedPermissions - allowedPermissions
        assertTrue(
            "Merged AndroidManifest for ${context.packageName} declares unapproved permissions outside docs/PERMISSIONS.md allowlist: $unapprovedPermissions",
            unapprovedPermissions.isEmpty(),
        )

        // 3. Also verify every module source AndroidManifest.xml per XML DOM element so unapproved permissions
        // or masked INTERNET tags added to any module manifest fail SecurityAndManifestGuardrailsTest directly.
        val repoRoot = locateRepoRoot()
        val moduleDirs = listOf("app", "domain", "core", "intelligence", "feature")
            .map { File(repoRoot, it) }
            .filter { it.exists() }
        val manifestViolations = mutableListOf<String>()
        for (top in moduleDirs) {
            top.walkTopDown()
                .onEnter { it.name != "build" }
                .filter { it.isFile && it.name == "AndroidManifest.xml" }
                .forEach { manifestFile ->
                    val rel = manifestFile.relativeTo(repoRoot).invariantSeparatorsPath
                    if (rel.contains("/src/test") || rel.contains("/src/androidTest")) return@forEach
                    val isStandardBackup = rel == "feature/backup/src/standard/AndroidManifest.xml"
                    manifestViolations += validateSourceManifestDom(manifestFile, rel, isStandardBackup)
                }
        }
        assertTrue(
            "Source AndroidManifest.xml XML DOM permission violations:\n${manifestViolations.joinToString("\n")}",
            manifestViolations.isEmpty(),
        )

        val allowBackup = (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        assertFalse("android:allowBackup must be false (SPEC.md Section 5.3)", allowBackup)

        // Verify single-source lowercase branding config
        assertEquals("MySMSApp", BuildConfig.BRAND_APP_NAME)
        assertEquals("com.mysmsapp.privatesms", BuildConfig.BRAND_PACKAGE_ID)
    }

    @Test
    fun `merged AndroidManifest declares all required Default SMS Handler components`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val smsDeliverReceivers = pm.queryBroadcastReceivers(
            Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).setPackage(context.packageName),
            0,
        )
        assertTrue("Missing SMS_DELIVER BroadcastReceiver", smsDeliverReceivers.isNotEmpty())

        val wapPushReceivers = pm.queryBroadcastReceivers(
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION)
                .setType("application/vnd.wap.mms-message")
                .setPackage(context.packageName),
            0,
        )
        assertTrue("Missing WAP_PUSH_DELIVER BroadcastReceiver", wapPushReceivers.isNotEmpty())

        val sendToActivities = pm.queryIntentActivities(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:9999999999"))
                .setPackage(context.packageName),
            0,
        )
        assertTrue("Missing smsto: SENDTO Activity", sendToActivities.isNotEmpty())

        val respondServices = pm.queryIntentServices(
            Intent(android.telephony.TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse("smsto:9999999999"))
                .setPackage(context.packageName),
            0,
        )
        assertTrue("Missing RESPOND_VIA_MESSAGE Service", respondServices.isNotEmpty())
    }

    @Test
    fun `production sources contain zero EnhancedConfirmationManager SystemApi or reflection calls`() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root")

        val moduleMainDirs = listOf("app", "domain", "core", "intelligence", "feature")
            .map { File(repoRoot, it) }
            .filter { it.exists() }
            .flatMap { top ->
                top.walkTopDown()
                    .onEnter { it.name != "build" }
                    .filter { it.isDirectory && it.invariantSeparatorsPath.endsWith("/src/main") }
                    .toList()
            }

        assertTrue("Expected non-empty production source directories", moduleMainDirs.isNotEmpty())

        val forbiddenTokens = listOf(
            "android.app.ecm.EnhancedConfirmationManager",
            "MANAGE_ENHANCED_CONFIRMATION_STATES",
            "Class.forName(",
            ".getDeclaredMethod(",
            ".getDeclaredField(",
        )

        val violations = mutableListOf<String>()
        for (dir in moduleMainDirs) {
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val codeOnly = file.readText()
                        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                        .lines()
                        .filterNot { it.trimStart().startsWith("//") }
                        .joinToString("\n")
                    for (token in forbiddenTokens) {
                        if (token in codeOnly) {
                            violations += "${file.relativeTo(repoRoot)}: forbidden token '$token'"
                        }
                    }
                }
        }

        assertTrue(
            "Found forbidden @SystemApi or reflection usage:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun locateRepoRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root")

    private fun validateSourceManifestDom(
        manifestFile: File,
        displayPath: String,
        isStandardBackup: Boolean,
    ): List<String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val doc = manifestFile.inputStream().use { factory.newDocumentBuilder().parse(it) }
        val violations = mutableListOf<String>()
        val allNodes = doc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val el = allNodes.item(i) as? Element ?: continue
            val tag = el.localName ?: el.tagName
            if (tag != "uses-permission" && tag != "uses-permission-sdk-23") continue

            val perm = el.getAttributeNS(ANDROID_NS, "name")
                .ifBlank { el.getAttribute("android:name") }
                .trim()
            val toolsNode = el.getAttributeNS(TOOLS_NS, "node")
                .ifBlank { el.getAttribute("tools:node") }
                .trim()
            val isRemove = toolsNode.split(',').map { it.trim() }.any {
                it.equals("remove", ignoreCase = true) || it.equals("removeAll", ignoreCase = true)
            }
            if (isRemove) continue

            when {
                perm in STRICTLY_FORBIDDEN_PERMISSIONS -> {
                    violations += "$displayPath: <$tag> declares strictly forbidden permission '$perm'"
                }
                perm in STANDARD_BACKUP_NETWORK_PERMISSIONS -> {
                    if (!isStandardBackup) {
                        violations += "$displayPath: <$tag> grants '$perm' outside feature/backup/src/standard/AndroidManifest.xml"
                    }
                }
                perm !in BASE_APPROVED_PERMISSIONS -> {
                    violations += "$displayPath: <$tag> declares unapproved permission '$perm'"
                }
            }
        }
        return violations
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"

        private val BASE_APPROVED_PERMISSIONS = setOf(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS,
            Manifest.permission.SCHEDULE_EXACT_ALARM,
            Manifest.permission.RECEIVE_BOOT_COMPLETED,
            Manifest.permission.VIBRATE,
            Manifest.permission.USE_BIOMETRIC,
            Manifest.permission.FOREGROUND_SERVICE,
        )

        private val MERGED_TRANSITIVE_PERMISSIONS = setOf(
            Manifest.permission.WAKE_LOCK,
        )

        private val STANDARD_BACKUP_NETWORK_PERMISSIONS = setOf(
            Manifest.permission.INTERNET,
            Manifest.permission.ACCESS_NETWORK_STATE,
        )

        private val STRICTLY_FORBIDDEN_PERMISSIONS = setOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.WRITE_CALL_LOG,
            "android.permission.PROCESS_OUTGOING_CALLS",
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.MANAGE_EXTERNAL_STORAGE,
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.SYSTEM_ALERT_WINDOW,
            Manifest.permission.BIND_ACCESSIBILITY_SERVICE,
            "android.permission.MANAGE_ENHANCED_CONFIRMATION_STATES",
        )
    }
}
