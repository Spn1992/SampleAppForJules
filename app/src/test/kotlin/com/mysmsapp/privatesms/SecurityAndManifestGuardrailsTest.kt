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
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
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
                "INTERNET permission is strictly forbidden in offline flavor (SPEC.md Section 5.2)",
                Manifest.permission.INTERNET in requestedPermissions,
            )
            assertFalse(
                "ACCESS_NETWORK_STATE permission is strictly forbidden in offline flavor (SPEC.md Section 5.2)",
                Manifest.permission.ACCESS_NETWORK_STATE in requestedPermissions,
            )
            baseAllowedForMerged
        } else {
            // In standard flavor, network permissions are contributed solely by :feature:backup (Drive E2E sync)
            assertEquals("standard", BuildConfig.FLAVOR)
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
        val repoRoot = locateRepoRoot()
        val moduleProdDirs = locateProductionSourceDirs(repoRoot)

        assertTrue("Expected non-empty production source directories", moduleProdDirs.isNotEmpty())

        val forbiddenTokens = listOf(
            "android.app.ecm.EnhancedConfirmationManager",
            "MANAGE_ENHANCED_CONFIRMATION_STATES",
            "Class.forName(",
            ".getDeclaredMethod(",
            ".getDeclaredField(",
        )

        val violations = mutableListOf<String>()
        for (dir in moduleProdDirs) {
            dir.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .forEach { file ->
                    val codeOnly = stripComments(file.readText())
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

    @Test
    fun `AC1 merged AndroidManifest declares SCHEDULE_EXACT_ALARM and RECEIVE_BOOT_COMPLETED without USE_EXACT_ALARM and registers non-exported Direct Boot receivers`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or
                PackageManager.GET_RECEIVERS or
                PackageManager.MATCH_DIRECT_BOOT_AWARE or
                PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()

        assertTrue(
            "SCHEDULE_EXACT_ALARM must be declared in merged AndroidManifest",
            Manifest.permission.SCHEDULE_EXACT_ALARM in requestedPermissions,
        )
        assertTrue(
            "RECEIVE_BOOT_COMPLETED must be declared in merged AndroidManifest",
            Manifest.permission.RECEIVE_BOOT_COMPLETED in requestedPermissions,
        )
        assertFalse(
            "USE_EXACT_ALARM is strictly forbidden in merged AndroidManifest",
            Manifest.permission.USE_EXACT_ALARM in requestedPermissions,
        )

        val directBootFlags =
            PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE

        val lifecycleActions = listOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
        for (action in lifecycleActions) {
            val matches = pm.queryBroadcastReceivers(
                Intent(action).setPackage(context.packageName),
                directBootFlags,
            )
            val lifecycleReceiver = matches.firstOrNull {
                it.activityInfo.name == "com.mysmsapp.privatesms.core.telephony.schedule.ScheduleLifecycleReceiver"
            }
            assertTrue("Missing ScheduleLifecycleReceiver for action $action", lifecycleReceiver != null)
            assertFalse(
                "ScheduleLifecycleReceiver must not be exported for action $action",
                lifecycleReceiver!!.activityInfo.exported,
            )
            assertTrue(
                "ScheduleLifecycleReceiver must be directBootAware for action $action",
                lifecycleReceiver.activityInfo.directBootAware,
            )
        }

        val triggerMatches = pm.queryBroadcastReceivers(
            Intent("com.mysmsapp.privatesms.action.SCHEDULE_ALARM_TRIGGER")
                .setPackage(context.packageName),
            directBootFlags,
        )
        val triggerReceiver = triggerMatches.firstOrNull {
            it.activityInfo.name == "com.mysmsapp.privatesms.core.telephony.schedule.ScheduleTriggerReceiver"
        }
        assertTrue("Missing ScheduleTriggerReceiver", triggerReceiver != null)
        assertFalse("ScheduleTriggerReceiver must not be exported", triggerReceiver!!.activityInfo.exported)
        assertTrue("ScheduleTriggerReceiver must be directBootAware", triggerReceiver.activityInfo.directBootAware)

        val smsSegmentMatches = pm.queryBroadcastReceivers(
            Intent("com.mysmsapp.privatesms.action.SMS_SEGMENT_SENT")
                .setPackage(context.packageName),
            directBootFlags,
        )
        val smsSegmentReceiver = smsSegmentMatches.firstOrNull {
            it.activityInfo.name == "com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSentReceiver"
        }
        assertTrue("Missing SmsSegmentSentReceiver", smsSegmentReceiver != null)
        assertFalse("SmsSegmentSentReceiver must not be exported", smsSegmentReceiver!!.activityInfo.exported)
    }

    @Test
    fun `production sources ban raw android util Log println and printableCode or body logging outside core logging`() {
        val repoRoot = locateRepoRoot()
        val moduleProdDirs = locateProductionSourceDirs(repoRoot)
        assertTrue("Expected non-empty production source directories", moduleProdDirs.isNotEmpty())

        val violations = mutableListOf<String>()
        for (dir in moduleProdDirs) {
            dir.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .forEach { file ->
                    val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
                    val isCoreLogging = relPath.startsWith("core/logging/")
                    violations += auditLoggingGuardrails(
                        relativePath = relPath,
                        rawSource = file.readText(),
                        isCoreLoggingModule = isCoreLogging,
                    )
                }
        }

        assertTrue(
            "Found forbidden logging or PII leak patterns in production sources:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )

        // Verify R8 release rules strip non-fatal android.util.Log and PrivacySafeLogger calls
        val appProguard = File(repoRoot, "app/proguard-rules.pro").readText()
        val loggingConsumerProguard = File(repoRoot, "core/logging/consumer-rules.pro").readText()
        for (level in listOf("v(...);", "d(...);", "i(...);", "w(...);", "e(...);")) {
            assertTrue("app/proguard-rules.pro must strip Log.$level", appProguard.contains("public static int $level"))
            assertTrue(
                "core/logging/consumer-rules.pro must strip Log.$level",
                loggingConsumerProguard.contains("public static int $level"),
            )
        }
        assertTrue(
            "core/logging/consumer-rules.pro must strip PrivacySafeLogger calls",
            loggingConsumerProguard.contains("com.mysmsapp.privatesms.core.logging.PrivacySafeLogger"),
        )
    }

    @Test
    fun `logging guardrail scanner catches raw Log println printableCode and message body leaks`() {
        assertTrue(
            auditLoggingGuardrails(
                relativePath = "feature/inbox/src/main/kotlin/Sample.kt",
                rawSource = "import android.util.Log\nfun x() { Log.i(\"T\", \"hello\") }",
                isCoreLoggingModule = false,
            ).isNotEmpty(),
        )
        assertTrue(
            auditLoggingGuardrails(
                relativePath = "feature/inbox/src/main/kotlin/Sample.kt",
                rawSource = "fun x() { println(\"debug\") }",
                isCoreLoggingModule = false,
            ).isNotEmpty(),
        )
        assertTrue(
            auditLoggingGuardrails(
                relativePath = "feature/backup/src/main/kotlin/Sample.kt",
                rawSource = "fun x() { logger.error(\"fail\", mapOf(\"k\" to recoveryKey.printableCode)) }",
                isCoreLoggingModule = false,
            ).isNotEmpty(),
        )
        assertTrue(
            auditLoggingGuardrails(
                relativePath = "feature/inbox/src/main/kotlin/Sample.kt",
                rawSource = "fun x() { appLogger.info(\"sms\", sms.body) }",
                isCoreLoggingModule = false,
            ).isNotEmpty(),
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

    private fun locateProductionSourceDirs(repoRoot: File): List<File> =
        listOf("app", "domain", "core", "intelligence", "feature")
            .map { File(repoRoot, it) }
            .filter { it.exists() }
            .flatMap { top ->
                top.walkTopDown()
                    .onEnter { it.name != "build" }
                    .filter { dir ->
                        dir.isDirectory && (
                            dir.invariantSeparatorsPath.endsWith("/src/main") ||
                                dir.invariantSeparatorsPath.endsWith("/src/standard") ||
                                dir.invariantSeparatorsPath.endsWith("/src/offline")
                            )
                    }
                    .toList()
            }

    private fun stripComments(source: String): String =
        source
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .lines()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")

    private fun auditLoggingGuardrails(
        relativePath: String,
        rawSource: String,
        isCoreLoggingModule: Boolean,
    ): List<String> {
        val codeOnly = stripComments(rawSource)
        val findings = mutableListOf<String>()

        if (!isCoreLoggingModule) {
            if (codeOnly.contains("import android.util.Log") ||
                codeOnly.contains("android.util.Log.") ||
                RAW_LOG_CALL_REGEX.containsMatchIn(codeOnly)
            ) {
                findings += "$relativePath: raw android.util.Log usage is forbidden outside :core:logging"
            }
        }

        if (PRINTLN_CALL_REGEX.containsMatchIn(codeOnly)) {
            findings += "$relativePath: println / System.out / printStackTrace is forbidden in production code"
        }

        if (PRINTABLE_CODE_INTERP_REGEX.containsMatchIn(codeOnly)) {
            findings += "$relativePath: string interpolation of printableCode is forbidden"
        }

        if (SENSITIVE_LOG_ARG_REGEX.containsMatchIn(codeOnly)) {
            findings += "$relativePath: logging printableCode or message body is strictly forbidden"
        }

        return findings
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

        private val RAW_LOG_CALL_REGEX = Regex(
            """\bLog\s*\.\s*(?:v|d|i|w|e|wtf|println|getStackTraceString)\s*\("""
        )
        private val PRINTLN_CALL_REGEX = Regex(
            """(?<![.\w])println\s*\(|System\.(?:out|err)\.print(?:ln)?\s*\(|\.printStackTrace\s*\("""
        )
        private val PRINTABLE_CODE_INTERP_REGEX = Regex(
            """\$\{?[^}\n]*\bprintableCode\b"""
        )
        private val SENSITIVE_LOG_ARG_REGEX = Regex(
            """(?i)\b(?:[A-Za-z0-9_]*log(?:ger)?|Log|println|print)\s*(?:\.\s*(?:v|d|i|w|e|wtf|info|warn|error|debug|verbose|record\w*))?\s*\([^;{}]{0,400}?(?:\bprintableCode\b|\.\s*body\b|\bsmsBody\b|\bmmsBody\b|\brawBody\b|\bmessageBody\b)"""
        )
    }
}
