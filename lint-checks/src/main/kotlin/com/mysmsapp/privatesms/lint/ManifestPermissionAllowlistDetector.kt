package com.mysmsapp.privatesms.lint

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_NAME
import com.android.SdkConstants.TAG_USES_PERMISSION
import com.android.SdkConstants.TAG_USES_PERMISSION_SDK_23
import com.android.SdkConstants.TAG_USES_PERMISSION_SDK_M
import com.android.SdkConstants.TOOLS_URI
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.XmlContext
import com.android.tools.lint.detector.api.XmlScanner
import org.w3c.dom.Element

/**
 * Enforces `docs/PERMISSIONS.md` Section 2 & Section 3 across all module `AndroidManifest.xml`
 * files by inspecting each `<uses-permission>` element individually.
 *
 * Unlike whole-file text scans, per-element DOM inspection ensures a `tools:node="remove"` tag
 * cannot mask an adjacent unauthorized permission declaration in the same manifest file.
 */
class ManifestPermissionAllowlistDetector : Detector(), XmlScanner {

    override fun getApplicableElements(): Collection<String> = listOf(
        TAG_USES_PERMISSION,
        TAG_USES_PERMISSION_SDK_23,
        TAG_USES_PERMISSION_SDK_M,
    )

    override fun visitElement(context: XmlContext, element: Element) {
        if (SourceSetScope.isTestSourceFile(context)) {
            return
        }

        val toolsNode = element.getAttributeNS(TOOLS_URI, "node")
            .ifEmpty { element.getAttribute("tools:node") }
            .trim()
        if (toolsNode == "remove" || toolsNode == "removeAll") {
            return
        }

        val permissionName = element.getAttributeNS(ANDROID_URI, ATTR_NAME)
            .ifEmpty { element.getAttribute("android:name") }
            .trim()
        if (permissionName.isEmpty()) {
            return
        }

        val manifestPackage = element.ownerDocument?.documentElement
            ?.getAttribute("package")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        if (permissionName in STRICTLY_FORBIDDEN_PERMISSIONS) {
            context.report(
                issue = ISSUE,
                scope = element,
                location = context.getLocation(element),
                message = "Permission `$permissionName` is strictly forbidden by `docs/PERMISSIONS.md` Section 3.",
            )
            return
        }

        if (permissionName in STANDARD_BACKUP_ONLY_PERMISSIONS) {
            if (!SourceSetScope.isAllowedBackupStandardSource(context)) {
                context.report(
                    issue = ISSUE,
                    scope = element,
                    location = context.getLocation(element),
                    message = "Network permission `$permissionName` is only permitted in " +
                        "`feature/backup/src/standard/AndroidManifest.xml` (unless marked `tools:node=\"remove\"`).",
                )
            }
            return
        }

        if (permissionName in APPROVED_COMMON_PERMISSIONS ||
            isApprovedDynamicReceiverPermission(permissionName, manifestPackage)
        ) {
            return
        }

        context.report(
            issue = ISSUE,
            scope = element,
            location = context.getLocation(element),
            message = "Permission `$permissionName` is not in the approved `docs/PERMISSIONS.md` allowlist.",
        )
    }

    companion object {
        private const val DYNAMIC_RECEIVER_SUFFIX = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        private val BRAND_DYNAMIC_RECEIVER_REGEX = Regex(
            """^com\.mysmsapp\.privatesms(\.[a-z][a-z0-9_]*)*\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$"""
        )

        /**
         * Approved flavor-independent permissions from `docs/PERMISSIONS.md` Section 2.
         */
        val APPROVED_COMMON_PERMISSIONS: Set<String> = setOf(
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

        /**
         * Network permissions restricted strictly to `:feature:backup` `standard` flavor
         * (`docs/PERMISSIONS.md` lines 39-40).
         */
        val STANDARD_BACKUP_ONLY_PERMISSIONS: Set<String> = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )

        /**
         * Strictly forbidden permissions from `docs/PERMISSIONS.md` Section 3 (lines 45-52).
         */
        val STRICTLY_FORBIDDEN_PERMISSIONS: Set<String> = setOf(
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

        internal fun isApprovedDynamicReceiverPermission(
            permissionName: String,
            manifestPackage: String?,
        ): Boolean {
            if (permissionName == "\${applicationId}$DYNAMIC_RECEIVER_SUFFIX") {
                return true
            }
            if (BRAND_DYNAMIC_RECEIVER_REGEX.matches(permissionName)) {
                return true
            }
            if (!manifestPackage.isNullOrEmpty() &&
                permissionName == "$manifestPackage$DYNAMIC_RECEIVER_SUFFIX"
            ) {
                return true
            }
            return false
        }

        @JvmField
        val ISSUE: Issue = Issue.create(
            id = "ManifestPermissionAllowlist",
            briefDescription = "Unauthorized or forbidden Android permission in `AndroidManifest.xml`",
            explanation = """
                Per `docs/PERMISSIONS.md` and `SPEC.md` Section 7, `MySMSApp` enforces a strict \
                least-privilege permission allowlist. `INTERNET` and `ACCESS_NETWORK_STATE` may \
                only be granted in `feature/backup/src/standard/AndroidManifest.xml` (or stripped \
                via per-element `tools:node="remove"`), and location, camera, microphone, call-log, \
                external-storage, overlay, accessibility, and restricted-settings system permissions \
                are strictly forbidden.
            """.trimIndent(),
            category = Category.SECURITY,
            priority = 10,
            severity = Severity.ERROR,
            implementation = Implementation(
                ManifestPermissionAllowlistDetector::class.java,
                Scope.MANIFEST_SCOPE,
            ),
        )
    }
}
