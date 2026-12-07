package com.mysmsapp.privatesms

import android.Manifest
import android.app.AlarmManager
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
import org.junit.Assert.assertNotNull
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
    fun `merged AndroidManifest declares exact-alarm and boot permissions without USE_EXACT_ALARM and registers non-exported credential-encrypted schedule receivers`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val pkgPermissionsInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requestedPermissions = pkgPermissionsInfo.requestedPermissions?.toSet().orEmpty()

        assertTrue(
            "Expected SCHEDULE_EXACT_ALARM in merged manifest",
            Manifest.permission.SCHEDULE_EXACT_ALARM in requestedPermissions,
        )
        assertTrue(
            "Expected RECEIVE_BOOT_COMPLETED in merged manifest",
            Manifest.permission.RECEIVE_BOOT_COMPLETED in requestedPermissions,
        )
        assertFalse(
            "USE_EXACT_ALARM is strictly forbidden per Play policy and SPEC.md Section 7",
            "android.permission.USE_EXACT_ALARM" in requestedPermissions,
        )

        val lifecycleReceiverClassName =
            "com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduleLifecycleReceiver"
        val requiredLifecycleActions = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )

        for (action in requiredLifecycleActions) {
            val matches = pm.queryBroadcastReceivers(
                Intent(action).setPackage(context.packageName),
                0,
            )
            val lifecycleReceiver = matches.firstOrNull { it.activityInfo.name == lifecycleReceiverClassName }
            assertNotNull(
                "Expected $lifecycleReceiverClassName registered for broadcast action $action",
                lifecycleReceiver,
            )
            assertFalse(
                "$lifecycleReceiverClassName must NOT be exported for $action",
                lifecycleReceiver!!.activityInfo.exported,
            )
            assertFalse(
                "$lifecycleReceiverClassName must keep android:directBootAware=false for $action",
                lifecycleReceiver.activityInfo.directBootAware,
            )
        }

        val receiversPkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_RECEIVERS,
        )
        val declaredReceivers = receiversPkgInfo.receivers.orEmpty().associateBy { it.name }

        val nonExportedCredentialReceivers = listOf(
            lifecycleReceiverClassName,
            "com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduledAlarmTriggerReceiver",
            "com.mysmsapp.privatesms.feature.scheduler.receiver.SmsSegmentSentReceiver",
        )
        for (receiverName in nonExportedCredentialReceivers) {
            val info = declaredReceivers[receiverName]
            assertNotNull("Expected receiver $receiverName in merged manifest", info)
            assertFalse("Receiver $receiverName must set android:exported=false", info!!.exported)
            assertFalse(
                "Receiver $receiverName must set android:directBootAware=false so DB stays in CE storage",
                info.directBootAware,
            )
        }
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
