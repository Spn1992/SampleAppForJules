package com.mysmsapp.privatesms.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@CacheableTask
abstract class VerifyManifestPermissionsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceManifests: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standardBackupSourceManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val versionCatalogFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val offlineDebugMergedManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val offlineReleaseMergedManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standardDebugMergedManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standardReleaseMergedManifest: RegularFileProperty

    @get:Input
    abstract val baseApplicationId: Property<String>

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val violations = mutableListOf<String>()
        val reportLines = mutableListOf<String>()
        val appId = baseApplicationId.get()

        // 1. Check version catalog for globally forbidden telemetry/ad/cloud-AI coordinates
        val catalog = versionCatalogFile.get().asFile
        if (catalog.exists()) {
            val catalogText = catalog.readText()
            for (banned in ManifestPermissionRules.CATALOG_FORBIDDEN_TOKENS) {
                if (catalogText.contains(banned, ignoreCase = true)) {
                    violations += "gradle/libs.versions.toml contains forbidden telemetry/ad/cloud-AI coordinate '$banned'"
                }
            }
        }

        // 2. Validate every module source AndroidManifest.xml via XML DOM per-element checks
        val standardBackupCanonical = standardBackupSourceManifest.get().asFile.canonicalFile
        val sortedSources = sourceManifests.files.sortedBy { it.invariantSeparatorsPath }
        for (manifestFile in sortedSources) {
            if (!manifestFile.exists()) continue
            val isStandardBackup = manifestFile.canonicalFile == standardBackupCanonical
            val sourceViolations =
                ManifestPermissionRules.validateSourceManifestXml(
                    manifestFile = manifestFile,
                    displayPath = manifestFile.invariantSeparatorsPath,
                    isStandardBackupManifest = isStandardBackup,
                )
            violations += sourceViolations
            reportLines += "SOURCE ${manifestFile.name} (standardBackup=$isStandardBackup): violations=${sourceViolations.size}"
        }

        // 3. Validate all four :app merged variant manifests via XML DOM
        val mergedVariants =
            listOf(
                Triple("offlineDebug", true, offlineDebugMergedManifest.get().asFile),
                Triple("offlineRelease", true, offlineReleaseMergedManifest.get().asFile),
                Triple("standardDebug", false, standardDebugMergedManifest.get().asFile),
                Triple("standardRelease", false, standardReleaseMergedManifest.get().asFile),
            )

        for ((variantName, isOfflineFlavor, mergedFile) in mergedVariants) {
            if (!mergedFile.exists()) {
                violations += "Missing merged manifest for variant '$variantName' at ${mergedFile.invariantSeparatorsPath}"
                continue
            }
            val mergedViolations =
                ManifestPermissionRules.validateMergedManifestXml(
                    manifestFile = mergedFile,
                    variantName = variantName,
                    isOfflineFlavor = isOfflineFlavor,
                    baseApplicationId = appId,
                )
            violations += mergedViolations
            reportLines += "MERGED $variantName (${mergedFile.name}): violations=${mergedViolations.size}"
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText((reportLines + violations.map { "VIOLATION: $it" }).joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "XML DOM manifest permission & flavor isolation verification failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }
    }
}

object ManifestPermissionRules {
    const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    const val TOOLS_NS = "http://schemas.android.com/tools"

    private val PERMISSION_TAG_NAMES = setOf("uses-permission", "uses-permission-sdk-23")

    /**
     * Approved permissions for BOTH flavors from `SPEC.md` Section 7 and `docs/PERMISSIONS.md` Section 2.
     */
    val BASE_APPROVED_PERMISSIONS: Set<String> =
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

    /**
     * Transitive non-network permission contributed by `androidx.work:work-runtime` in merged `:app` manifests.
     */
    val MERGED_TRANSITIVE_SYSTEM_PERMISSIONS: Set<String> =
        setOf(
            "android.permission.WAKE_LOCK",
        )

    /**
     * Network permissions restricted strictly to `:feature:backup` (`standard` flavor only).
     */
    val STANDARD_BACKUP_NETWORK_PERMISSIONS: Set<String> =
        setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )

    /**
     * Core SMS handler permissions expected in every merged `:app` manifest.
     */
    val REQUIRED_DEFAULT_SMS_PERMISSIONS: Set<String> =
        setOf(
            "android.permission.READ_SMS",
            "android.permission.SEND_SMS",
            "android.permission.RECEIVE_SMS",
            "android.permission.RECEIVE_MMS",
            "android.permission.RECEIVE_WAP_PUSH",
        )

    /**
     * Strictly forbidden permissions from `docs/PERMISSIONS.md` Section 3 plus unapproved device/radio grants.
     */
    val STRICTLY_FORBIDDEN_PERMISSIONS: Set<String> =
        setOf(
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
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.MANAGE_ENHANCED_CONFIRMATION_STATES",
        )

    val CATALOG_FORBIDDEN_TOKENS: List<String> =
        listOf(
            "firebase-analytics",
            "firebase-crashlytics",
            "play-services-ads",
            "com.amplitude",
            "com.mixpanel",
            "com.segment",
            "com.openai",
            "com.google.ai.client.generativeai",
            "com.anthropic",
        )

    data class ParsedPermissionElement(
        val tagName: String,
        val permissionName: String,
        val toolsNode: String,
        val isRemoveDirective: Boolean,
    )

    fun parseXmlDocument(xmlFile: File): Document {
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
        return xmlFile.inputStream().use { factory.newDocumentBuilder().parse(it) }
    }

    fun extractPermissionElements(document: Document): List<ParsedPermissionElement> {
        val result = mutableListOf<ParsedPermissionElement>()
        val allNodes = document.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val element = allNodes.item(i) as? Element ?: continue
            val localOrTag = element.localName ?: element.tagName
            if (localOrTag !in PERMISSION_TAG_NAMES) continue

            val permName =
                element
                    .getAttributeNS(ANDROID_NS, "name")
                    .ifBlank { element.getAttribute("android:name") }
                    .trim()
            val toolsNode =
                element
                    .getAttributeNS(TOOLS_NS, "node")
                    .ifBlank { element.getAttribute("tools:node") }
                    .trim()
            val directives =
                toolsNode
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            val isRemove =
                directives.any {
                    it.equals("remove", ignoreCase = true) || it.equals("removeAll", ignoreCase = true)
                }

            result +=
                ParsedPermissionElement(
                    tagName = localOrTag,
                    permissionName = permName,
                    toolsNode = toolsNode,
                    isRemoveDirective = isRemove,
                )
        }
        return result
    }

    fun validateSourceManifestXml(
        manifestFile: File,
        displayPath: String,
        isStandardBackupManifest: Boolean,
    ): List<String> {
        val doc =
            runCatching { parseXmlDocument(manifestFile) }.getOrElse { err ->
                return listOf("Failed to parse XML manifest $displayPath: ${err.message}")
            }
        val violations = mutableListOf<String>()
        val elements = extractPermissionElements(doc)

        for (el in elements) {
            val isRemoveAll = el.toolsNode.equals("removeAll", ignoreCase = true)
            if (el.permissionName.isEmpty() && !isRemoveAll) {
                violations += "Source manifest $displayPath has <${el.tagName}> missing android:name"
                continue
            }
            if (el.isRemoveDirective) {
                // Element-scoped tools:node="remove" applies ONLY to this specific XML element.
                continue
            }

            val perm = el.permissionName
            when {
                perm in STRICTLY_FORBIDDEN_PERMISSIONS -> {
                    violations += "Source manifest $displayPath declares strictly forbidden permission '$perm' in <${el.tagName}>"
                }
                perm in STANDARD_BACKUP_NETWORK_PERMISSIONS -> {
                    if (!isStandardBackupManifest) {
                        violations +=
                            "Source manifest $displayPath grants network permission '$perm' in <${el.tagName}> outside :feature:backup/src/standard/AndroidManifest.xml"
                    }
                }
                perm !in BASE_APPROVED_PERMISSIONS -> {
                    violations +=
                        "Source manifest $displayPath declares unapproved permission '$perm' in <${el.tagName}> (not in docs/PERMISSIONS.md allowlist)"
                }
            }
        }
        return violations
    }

    fun validateMergedManifestXml(
        manifestFile: File,
        variantName: String,
        isOfflineFlavor: Boolean,
        baseApplicationId: String,
    ): List<String> {
        val doc =
            runCatching { parseXmlDocument(manifestFile) }.getOrElse { err ->
                return listOf("Failed to parse merged manifest ($variantName) ${manifestFile.path}: ${err.message}")
            }
        val violations = mutableListOf<String>()
        val root = doc.documentElement
        val manifestPackage = root?.getAttribute("package")?.trim().orEmpty()
        val dynamicReceiverRegex =
            Regex(
                "^${Regex.escape(baseApplicationId)}(\\.[a-z][a-z0-9_]*)*\\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$",
            )

        val elements = extractPermissionElements(doc)
        val grantedPermissions = mutableSetOf<String>()

        for (el in elements) {
            if (el.permissionName.isEmpty()) {
                violations += "Merged manifest [$variantName] contains <${el.tagName}> without android:name"
                continue
            }
            if (el.isRemoveDirective) {
                violations +=
                    "Merged manifest [$variantName] contains unmerged tools:node='${el.toolsNode}' on <${el.tagName} android:name='${el.permissionName}'>"
                continue
            }

            val perm = el.permissionName
            grantedPermissions += perm

            val isDynamicReceiverPerm =
                if (manifestPackage.isNotEmpty()) {
                    perm == "$manifestPackage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" &&
                        dynamicReceiverRegex.matches(perm)
                } else {
                    dynamicReceiverRegex.matches(perm)
                }

            if (isDynamicReceiverPerm) continue

            if (perm in STRICTLY_FORBIDDEN_PERMISSIONS) {
                violations += "Merged manifest [$variantName] grants strictly forbidden permission '$perm' via <${el.tagName}>"
                continue
            }

            if (perm in STANDARD_BACKUP_NETWORK_PERMISSIONS) {
                if (isOfflineFlavor) {
                    violations += "Offline merged manifest [$variantName] MUST NOT contain network permission '$perm'"
                }
                continue
            }

            val allowedNonNetwork = BASE_APPROVED_PERMISSIONS + MERGED_TRANSITIVE_SYSTEM_PERMISSIONS
            if (perm !in allowedNonNetwork) {
                violations +=
                    "Merged manifest [$variantName] grants unapproved permission '$perm' via <${el.tagName}> (not in flavor allowlist)"
            }
        }

        val missingCoreSms = REQUIRED_DEFAULT_SMS_PERMISSIONS - grantedPermissions
        if (missingCoreSms.isNotEmpty()) {
            violations += "Merged manifest [$variantName] is missing required Default SMS permissions: $missingCoreSms"
        }

        if (!isOfflineFlavor) {
            val missingStandardNetwork = STANDARD_BACKUP_NETWORK_PERMISSIONS - grantedPermissions
            if (missingStandardNetwork.isNotEmpty()) {
                violations +=
                    "Standard merged manifest [$variantName] expected network permissions from :feature:backup, missing: $missingStandardNetwork"
            }
        }

        // Verify <application android:allowBackup="false">
        val appNodes = doc.getElementsByTagName("application")
        if (appNodes.length == 0) {
            violations += "Merged manifest [$variantName] is missing <application> element"
        } else {
            val appEl = appNodes.item(0) as Element
            val allowBackup =
                appEl
                    .getAttributeNS(ANDROID_NS, "allowBackup")
                    .ifBlank { appEl.getAttribute("android:allowBackup") }
                    .trim()
            if (allowBackup != "false") {
                violations += "Merged manifest [$variantName] must set android:allowBackup=\"false\" (found '$allowBackup')"
            }
        }

        return violations
    }
}
