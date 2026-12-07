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
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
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
    fun `merged AndroidManifest enforces flavor network isolation and disables allowBackup`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()

        if (BuildConfig.OFFLINE_ONLY) {
            assertFalse(
                "INTERNET permission is strictly forbidden in offline flavor",
                Manifest.permission.INTERNET in requestedPermissions,
            )
            assertFalse(
                "ACCESS_NETWORK_STATE permission is strictly forbidden in offline flavor",
                Manifest.permission.ACCESS_NETWORK_STATE in requestedPermissions,
            )
        } else {
            // In standard flavor, network permissions are contributed solely by :feature:backup (Drive E2E sync)
            assertTrue(
                "Standard flavor expects INTERNET permission solely from :feature:backup",
                Manifest.permission.INTERNET in requestedPermissions,
            )
        }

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

        assertFalse(
            "SmsPersistenceCapability must remain disabled during fail-closed containment",
            SmsPersistenceCapability.IS_ENABLED,
        )

        // Default flags (0) MUST return zero enabled ROLE_SMS components so Android RoleManager
        // never treats MySMSApp as an eligible Default SMS Handler during containment.
        val enabledSmsDeliverReceivers = pm.queryBroadcastReceivers(
            Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).setPackage(context.packageName),
            0,
        )
        assertTrue(
            "SMS_DELIVER BroadcastReceiver must be disabled when SmsPersistenceCapability is false",
            enabledSmsDeliverReceivers.isEmpty(),
        )

        val enabledWapPushReceivers = pm.queryBroadcastReceivers(
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION)
                .setType("application/vnd.wap.mms-message")
                .setPackage(context.packageName),
            0,
        )
        assertTrue(
            "WAP_PUSH_DELIVER BroadcastReceiver must be disabled when SmsPersistenceCapability is false",
            enabledWapPushReceivers.isEmpty(),
        )

        val enabledSendToActivities = pm.queryIntentActivities(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:9999999999"))
                .setPackage(context.packageName),
            0,
        )
        assertTrue(
            "smsto: SENDTO Activity must be disabled when SmsPersistenceCapability is false",
            enabledSendToActivities.isEmpty(),
        )

        val enabledRespondServices = pm.queryIntentServices(
            Intent(android.telephony.TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse("smsto:9999999999"))
                .setPackage(context.packageName),
            0,
        )
        assertTrue(
            "RESPOND_VIA_MESSAGE Service must be disabled when SmsPersistenceCapability is false",
            enabledRespondServices.isEmpty(),
        )

        // Querying with MATCH_DISABLED_COMPONENTS confirms all 4 components remain declared for
        // Phase 3 re-enablement with android:enabled="false" and required platform permissions.
        val disabledFlag = PackageManager.MATCH_DISABLED_COMPONENTS
        val declaredSmsDeliver = pm.queryBroadcastReceivers(
            Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).setPackage(context.packageName),
            disabledFlag,
        )
        assertTrue("Declared SMS_DELIVER BroadcastReceiver missing", declaredSmsDeliver.isNotEmpty())
        assertTrue(declaredSmsDeliver.all { !it.activityInfo.enabled })
        assertTrue(declaredSmsDeliver.all { it.activityInfo.permission == Manifest.permission.BROADCAST_SMS })

        val declaredWapPush = pm.queryBroadcastReceivers(
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION)
                .setType("application/vnd.wap.mms-message")
                .setPackage(context.packageName),
            disabledFlag,
        )
        assertTrue("Declared WAP_PUSH_DELIVER BroadcastReceiver missing", declaredWapPush.isNotEmpty())
        assertTrue(declaredWapPush.all { !it.activityInfo.enabled })
        assertTrue(declaredWapPush.all { it.activityInfo.permission == Manifest.permission.BROADCAST_WAP_PUSH })

        val declaredSendTo = pm.queryIntentActivities(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:9999999999"))
                .setPackage(context.packageName),
            disabledFlag,
        )
        assertTrue("Declared smsto: SENDTO Activity missing", declaredSendTo.isNotEmpty())
        assertTrue(declaredSendTo.all { !it.activityInfo.enabled })

        val declaredRespond = pm.queryIntentServices(
            Intent(android.telephony.TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse("smsto:9999999999"))
                .setPackage(context.packageName),
            disabledFlag,
        )
        assertTrue("Declared RESPOND_VIA_MESSAGE Service missing", declaredRespond.isNotEmpty())
        assertTrue(declaredRespond.all { !it.serviceInfo.enabled })
        assertTrue(declaredRespond.all { it.serviceInfo.permission == Manifest.permission.SEND_RESPOND_VIA_MESSAGE })
    }

    @Test
    fun `production sources never claim active Default SMS role while SmsPersistenceCapability is disabled`() {
        if (SmsPersistenceCapability.IS_ENABLED) return

        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root")

        val forbiddenClaims = listOf(
            "Default SMS role active",
            "Default SMS app: Active",
        )
        val violations = mutableListOf<String>()

        listOf("app", "core", "feature")
            .map { File(repoRoot, it) }
            .filter { it.exists() }
            .flatMap { top ->
                top.walkTopDown()
                    .onEnter { it.name != "build" }
                    .filter { it.isDirectory && it.invariantSeparatorsPath.endsWith("/src/main") }
                    .toList()
            }
            .forEach { dir ->
                dir.walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .forEach { file ->
                        val text = file.readText()
                        for (claim in forbiddenClaims) {
                            if (claim in text) {
                                violations += "${file.relativeTo(repoRoot)}: forbidden claim '$claim'"
                            }
                        }
                    }
            }

        assertTrue(
            "Found forbidden Default SMS active claims during Safe Preview containment:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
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
}
