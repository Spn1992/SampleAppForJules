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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SecurityAndManifestGuardrailsTest {

    @Test
    fun `merged AndroidManifest enforces flavor network permissions and disables allowBackup`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()

        if (BuildConfig.FLAVOR == "offline") {
            assertFalse(
                "INTERNET permission is strictly forbidden in offline flavor (SPEC.md Section 5.2)",
                Manifest.permission.INTERNET in requestedPermissions,
            )
            assertFalse(
                "ACCESS_NETWORK_STATE permission is strictly forbidden in offline flavor (SPEC.md Section 5.2)",
                Manifest.permission.ACCESS_NETWORK_STATE in requestedPermissions,
            )
        } else {
            assertEquals("standard", BuildConfig.FLAVOR)
            assertTrue(
                "Standard flavor declares INTERNET solely for E2EE Drive backup (SPEC.md Section 7)",
                Manifest.permission.INTERNET in requestedPermissions,
            )
            assertTrue(
                "Standard flavor declares ACCESS_NETWORK_STATE solely for E2EE Drive backup (SPEC.md Section 7)",
                Manifest.permission.ACCESS_NETWORK_STATE in requestedPermissions,
            )
        }

        val allowBackup = (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        assertFalse("android:allowBackup must be false (SPEC.md Section 5.3)", allowBackup)

        // Verify single-source branding config
        assertEquals("MySMSApp", BuildConfig.BRAND_APP_NAME)
        assertEquals("com.MySMSApp.privatesms", BuildConfig.BRAND_PACKAGE_ID)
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

        val moduleMainDirs = listOf(
            "app/src/main",
            "core/model/src/main",
            "core/designsystem/src/main",
            "core/security/src/main",
            "core/database/src/main",
            "core/telephony/src/main",
            "core/notifications/src/main",
            "feature/onboarding/src/main",
            "feature/inbox/src/main",
            "feature/search/src/main",
            "feature/settings/src/main",
            "feature/backup/src/main",
        ).map { File(repoRoot, it) }.filter { it.exists() }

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
                    // Strip block and line comments before scanning code tokens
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
}
