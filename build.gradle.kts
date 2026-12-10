import org.gradle.api.tasks.testing.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.tasks.CacheableTask
import org.w3c.dom.Element

plugins {
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.roborazzi) apply false
}

subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2",
        )
    }
}

val nativeAlignmentAudit: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies {
    nativeAlignmentAudit(libs.sqlcipher.android)
    nativeAlignmentAudit(libs.argon2kt)
    nativeAlignmentAudit(libs.litert)
}

@CacheableTask
abstract class VerifyNative16KbAlignmentTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val aarFiles: ConfigurableFileCollection

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val files = aarFiles.files.sortedBy { it.name }
        check(files.size == 3) {
            "Expected 3 pinned native AARs (sqlcipher-android, argon2kt, litert), resolved ${files.size}: ${files.map { it.name }}"
        }

        val requiredAbis = setOf("arm64-v8a", "x86_64")
        val minPageAlignment = 0x4000L // 16 KB (16,384 bytes)
        val reportLines = mutableListOf<String>()
        val violations = mutableListOf<String>()

        for (aar in files) {
            val foundAbis = mutableSetOf<String>()
            var soCount = 0

            ZipFile(aar).use { zip ->
                val soEntries = zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("jni/") && it.name.endsWith(".so") }
                    .sortedBy { it.name }
                    .toList()

                if (soEntries.isEmpty()) {
                    violations += "${aar.name}: contains no JNI shared libraries under jni/"
                }

                for (entry in soEntries) {
                    soCount++
                    val parts = entry.name.split('/')
                    if (parts.size >= 3) {
                        foundAbis += parts[1]
                    }

                    val elfBytes = zip.getInputStream(entry).use { it.readBytes() }
                    val loadAlignments = inspectElfPtLoadAlignments(
                        artifactName = aar.name,
                        entryName = entry.name,
                        elfBytes = elfBytes,
                        minAlignment = minPageAlignment,
                        violations = violations,
                    )
                    val formattedAlignments = loadAlignments.joinToString(", ") { "0x${it.toString(16)}" }
                    reportLines += "${aar.name}!/${entry.name} -> PT_LOAD alignments: [$formattedAlignments]"
                }
            }

            val missingAbis = requiredAbis - foundAbis
            if (missingAbis.isNotEmpty()) {
                violations += "${aar.name}: missing required 64-bit ABIs $missingAbis (found $foundAbis)"
            }
            logger.lifecycle("Verified 16 KB (0x4000) ELF alignment for ${aar.name} ($soCount shared libraries across $foundAbis)")
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(reportLines.joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Android 16 KB (0x4000) ELF PT_LOAD alignment check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }

    private fun inspectElfPtLoadAlignments(
        artifactName: String,
        entryName: String,
        elfBytes: ByteArray,
        minAlignment: Long,
        violations: MutableList<String>,
    ): List<Long> {
        if (elfBytes.size < 64 ||
            elfBytes[0] != 0x7f.toByte() ||
            elfBytes[1] != 'E'.code.toByte() ||
            elfBytes[2] != 'L'.code.toByte() ||
            elfBytes[3] != 'F'.code.toByte()
        ) {
            violations += "$artifactName!/$entryName: invalid ELF magic header"
            return emptyList()
        }

        val elfClass = elfBytes[4].toInt() and 0xFF // 1 = ELFCLASS32, 2 = ELFCLASS64
        val elfData = elfBytes[5].toInt() and 0xFF  // 1 = ELFDATA2LSB, 2 = ELFDATA2MSB
        val byteOrder = when (elfData) {
            1 -> ByteOrder.LITTLE_ENDIAN
            2 -> ByteOrder.BIG_ENDIAN
            else -> {
                violations += "$artifactName!/$entryName: unsupported ELF endianness $elfData"
                return emptyList()
            }
        }

        val buf = ByteBuffer.wrap(elfBytes).order(byteOrder)
        val phoff: Long
        val phentsize: Int
        val phnum: Int

        when (elfClass) {
            1 -> {
                phoff = buf.getInt(28).toLong() and 0xFFFF_FFFFL
                phentsize = buf.getShort(42).toInt() and 0xFFFF
                phnum = buf.getShort(44).toInt() and 0xFFFF
            }
            2 -> {
                phoff = buf.getLong(32)
                phentsize = buf.getShort(54).toInt() and 0xFFFF
                phnum = buf.getShort(56).toInt() and 0xFFFF
            }
            else -> {
                violations += "$artifactName!/$entryName: unsupported ELF class $elfClass"
                return emptyList()
            }
        }

        val ptLoad = 1
        val alignments = mutableListOf<Long>()

        for (i in 0 until phnum) {
            val offset = (phoff + i.toLong() * phentsize.toLong()).toInt()
            if (offset < 0 || offset + phentsize > elfBytes.size) {
                violations += "$artifactName!/$entryName: program header $i exceeds file bounds"
                return alignments
            }

            val pType = buf.getInt(offset)
            if (pType != ptLoad) continue

            val pOffset: Long
            val pVaddr: Long
            val pAlign: Long
            if (elfClass == 1) {
                pOffset = buf.getInt(offset + 4).toLong() and 0xFFFF_FFFFL
                pVaddr = buf.getInt(offset + 8).toLong() and 0xFFFF_FFFFL
                pAlign = buf.getInt(offset + 28).toLong() and 0xFFFF_FFFFL
            } else {
                pOffset = buf.getLong(offset + 8)
                pVaddr = buf.getLong(offset + 16)
                pAlign = buf.getLong(offset + 48)
            }

            alignments += pAlign
            val isPowerOfTwo = pAlign > 0 && (pAlign and (pAlign - 1)) == 0L
            val isCongruent = pAlign > 0 && Math.floorMod(pVaddr - pOffset, pAlign) == 0L
            if (pAlign < minAlignment || !isPowerOfTwo || !isCongruent) {
                violations += "$artifactName!/$entryName: PT_LOAD[$i] has p_align=0x${pAlign.toString(16)} " +
                    "(p_vaddr=0x${pVaddr.toString(16)}, p_offset=0x${pOffset.toString(16)}); expected >= 0x${minAlignment.toString(16)} power-of-two congruent alignment"
            }
        }

        if (alignments.isEmpty()) {
            violations += "$artifactName!/$entryName: no PT_LOAD segments found"
        }
        return alignments
    }
}

val verifyNative16KbAlignment by tasks.registering(VerifyNative16KbAlignmentTask::class) {
    group = "verification"
    description = "Verifies 16 KB (0x4000) ELF PT_LOAD alignment for pinned native Android AARs."
    aarFiles.from(nativeAlignmentAudit)
    reportFile.set(layout.buildDirectory.file("reports/native-alignment/16kb-alignment-report.txt"))
}

abstract class VerifyNetworkIsolationTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val versionCatalogFile: RegularFileProperty

    @get:Input
    abstract val resolvedClasspathRecords: ListProperty<String>

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val violations = mutableListOf<String>()
        val reportLines = mutableListOf<String>()

        val catalogContent = versionCatalogFile.get().asFile.readText()
        GLOBALLY_FORBIDDEN_CATALOG_TOKENS.forEach { banned ->
            if (catalogContent.contains(banned, ignoreCase = true)) {
                violations += "gradle/libs.versions.toml contains forbidden telemetry/ad/cloud-AI coordinate '$banned'"
            }
        }

        val records = resolvedClasspathRecords.get()
        check(records.isNotEmpty()) {
            "Expected resolved classpath records across subprojects, but received 0 configurations."
        }

        var totalConfigurationsInspected = 0
        for (block in records) {
            val lines = block.lineSequence().filter { it.isNotBlank() }.toList()
            if (lines.isEmpty()) continue
            val headerParts = lines.first().split('\t')
            if (headerParts.size < 3 || headerParts[0] != "CONFIG") continue
            val projectPath = headerParts[1]
            val configName = headerParts[2]
            totalConfigurationsInspected++
            reportLines += "Checked $projectPath [$configName] (${lines.size - 1} resolved module edges)"

            for (edgeLine in lines.drop(1)) {
                val parts = edgeLine.split('\t')
                if (parts[0] == "UNRESOLVED" && parts.size >= 3) {
                    val requested = parts[2]
                    val reqCoords = requested.split(':')
                    if (reqCoords.size >= 2) {
                        val reqGroup = reqCoords[0]
                        val reqModule = reqCoords[1]
                        if (isGloballyForbiddenCoordinate(reqGroup, reqModule) ||
                            isHttpClientCoordinate(reqGroup, reqModule)
                        ) {
                            violations += "$projectPath [$configName] requested unauthorized dependency '$requested' (from ${parts[1]})"
                        }
                    }
                    continue
                }
                if (parts[0] != "EDGE" || parts.size < 6) continue
                val fromType = parts[1]
                val fromId = parts[2]
                val group = parts[3]
                val module = parts[4]
                val version = parts[5]
                val coord = "$group:$module:$version"

                if (isGloballyForbiddenCoordinate(group, module)) {
                    violations += "$projectPath [$configName] resolved globally forbidden telemetry/ad/cloud-AI dependency '$coord' (via $fromId)"
                    continue
                }

                if (isHttpClientCoordinate(group, module)) {
                    val isApprovedOkHttpInStandard = group == "com.squareup.okhttp3" &&
                        configName.startsWith("standard")
                    val isAllowedInBackupStandard = isApprovedOkHttpInStandard &&
                        projectPath == ":feature:backup"
                    val isAllowedTransitiveInAppStandardRuntime = isApprovedOkHttpInStandard &&
                        projectPath == ":app" &&
                        configName.endsWith("RuntimeClasspath") &&
                        ((fromType == "PROJECT" && fromId == ":feature:backup") ||
                            (fromType == "MODULE" && fromId.startsWith("com.squareup.okhttp3:")))

                    if (!isAllowedInBackupStandard && !isAllowedTransitiveInAppStandardRuntime) {
                        violations += "$projectPath [$configName] resolved unauthorized HTTP dependency '$coord' (declared/pulled by $fromId)"
                    }
                }
            }
        }

        check(totalConfigurationsInspected >= 50) {
            "Expected at least 50 production compile/runtime classpaths across 28 modules, inspected $totalConfigurationsInspected"
        }

        val out = reportFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText(reportLines.joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Network & dependency classpath isolation check failed:\n" +
                    violations.distinct().joinToString(separator = "\n") { " - $it" }
            )
        }
    }

    companion object {
        private val GLOBALLY_FORBIDDEN_CATALOG_TOKENS = listOf(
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

        fun isGloballyForbiddenCoordinate(group: String, module: String): Boolean {
            val g = group.lowercase()
            val m = module.lowercase()
            return (g == "com.google.firebase" && (m.startsWith("firebase-analytics") || m.startsWith("firebase-crashlytics"))) ||
                (g == "com.google.android.gms" && m.startsWith("play-services-ads")) ||
                g == "com.amplitude" || g.startsWith("com.amplitude.") ||
                g == "com.mixpanel" || g.startsWith("com.mixpanel.") ||
                g == "com.segment" || g.startsWith("com.segment.") ||
                g == "com.openai" || g.startsWith("com.openai.") ||
                g == "com.google.ai.client.generativeai" ||
                g == "com.anthropic" || g.startsWith("com.anthropic.")
        }

        /**
         * Matches all 9+ HTTP/network client Maven coordinate families:
         * 1. OkHttp (`com.squareup.okhttp3`, `com.squareup.okhttp`)
         * 2. Retrofit (`com.squareup.retrofit2`, `com.squareup.retrofit`)
         * 3. Ktor Client (`io.ktor:ktor-client*`, `io.ktor:ktor-network*`)
         * 4. Volley (`com.android.volley`)
         * 5. Cronet (`org.chromium.net`, `com.google.android.gms:play-services-cronet*`, `com.google.net.cronet`)
         * 6. Google API Client (`com.google.api-client`, `com.google.apis`)
         * 7. Google HTTP Client (`com.google.http-client`)
         * 8. Apache HttpComponents (`org.apache.httpcomponents`, `org.apache.httpcomponents.client5`)
         * 9. Coil Network / Fuel / AsyncHttpClient / Netty HTTP / Jetty Client
         */
        fun isHttpClientCoordinate(group: String, module: String): Boolean {
            val g = group.lowercase()
            val m = module.lowercase()
            return g == "com.squareup.okhttp3" ||
                g == "com.squareup.okhttp" ||
                g == "com.squareup.retrofit2" ||
                g == "com.squareup.retrofit" ||
                (g == "io.ktor" && (m.startsWith("ktor-client") || m.startsWith("ktor-network"))) ||
                g == "com.android.volley" ||
                g == "org.chromium.net" ||
                g == "com.google.net.cronet" ||
                (g == "com.google.android.gms" && m.startsWith("play-services-cronet")) ||
                g == "com.google.api-client" ||
                g == "com.google.apis" ||
                g == "com.google.http-client" ||
                g == "org.apache.httpcomponents" ||
                g == "org.apache.httpcomponents.client5" ||
                ((g == "io.coil-kt.coil3" || g == "io.coil-kt") && m.startsWith("coil-network")) ||
                g == "com.github.kittinunf.fuel" ||
                g.startsWith("com.github.kittinunf.fuel.") ||
                g == "org.asynchttpclient" ||
                (g == "io.netty" && m.startsWith("netty-codec-http")) ||
                (g == "org.eclipse.jetty" && m.startsWith("jetty-client"))
        }

        fun serializeResolutionResult(
            projectPath: String,
            configName: String,
            root: ResolvedComponentResult,
        ): String {
            val sb = StringBuilder()
            sb.append("CONFIG\t").append(projectPath).append('\t').append(configName).append('\n')

            val visited = HashSet<ComponentIdentifier>()
            val queue = ArrayDeque<ResolvedComponentResult>()
            visited.add(root.id)
            queue.add(root)

            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                val (fromType, fromId) = describeComponentId(current.id)
                for (dep in current.dependencies) {
                    when (dep) {
                        is ResolvedDependencyResult -> {
                            val selected = dep.selected
                            val selectedId = selected.id
                            if (selectedId is ModuleComponentIdentifier) {
                                sb.append("EDGE\t")
                                    .append(fromType).append('\t')
                                    .append(fromId).append('\t')
                                    .append(selectedId.group).append('\t')
                                    .append(selectedId.module).append('\t')
                                    .append(selectedId.version).append('\n')
                            }
                            if (visited.add(selectedId)) {
                                queue.addLast(selected)
                            }
                        }
                        is UnresolvedDependencyResult -> {
                            sb.append("UNRESOLVED\t")
                                .append(fromId).append('\t')
                                .append(dep.attempted.displayName).append('\n')
                        }
                    }
                }
            }
            return sb.toString()
        }

        private fun describeComponentId(id: ComponentIdentifier): Pair<String, String> = when (id) {
            is ProjectComponentIdentifier -> "PROJECT" to id.projectPath
            is ModuleComponentIdentifier -> "MODULE" to "${id.group}:${id.module}:${id.version}"
            else -> "OTHER" to id.displayName
        }
    }
}

val verifyNetworkIsolation by tasks.registering(VerifyNetworkIsolationTask::class) {
    group = "verification"
    description = "Verifies resolved production classpaths restrict HTTP clients strictly to :feature:backup (standard) and reject banned SDKs."
    versionCatalogFile.set(layout.projectDirectory.file("gradle/libs.versions.toml"))
    reportFile.set(layout.buildDirectory.file("reports/network-isolation/resolved-classpath-report.txt"))
}

gradle.projectsEvaluated {
    val providersList = mutableListOf<Provider<String>>()
    rootProject.subprojects
        .sortedBy { it.path }
        .forEach { sub ->
            sub.configurations
                .filter { cfg ->
                    cfg.isCanBeResolved &&
                        !cfg.name.contains("Test", ignoreCase = true) &&
                        (cfg.name.endsWith("CompileClasspath", ignoreCase = true) ||
                            cfg.name.endsWith("RuntimeClasspath", ignoreCase = true))
                }
                .sortedBy { it.name }
                .forEach { cfg ->
                    val projPath = sub.path
                    val cfgName = cfg.name
                    providersList += cfg.incoming.resolutionResult.rootComponent.map { root ->
                        VerifyNetworkIsolationTask.serializeResolutionResult(projPath, cfgName, root)
                    }
                }
        }
    verifyNetworkIsolation.configure {
        providersList.forEach { resolvedClasspathRecords.add(it) }
    }
}

abstract class VerifyMergedManifestPermissionsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val offlineDebugManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val offlineReleaseManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standardDebugManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standardReleaseManifest: RegularFileProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val variants = listOf(
            VariantSpec(
                variantName = "offlineDebug",
                expectedPackage = "com.mysmsapp.privatesms.offline.debug",
                isStandardFlavor = false,
                manifestFile = offlineDebugManifest.get().asFile,
            ),
            VariantSpec(
                variantName = "offlineRelease",
                expectedPackage = "com.mysmsapp.privatesms.offline",
                isStandardFlavor = false,
                manifestFile = offlineReleaseManifest.get().asFile,
            ),
            VariantSpec(
                variantName = "standardDebug",
                expectedPackage = "com.mysmsapp.privatesms.debug",
                isStandardFlavor = true,
                manifestFile = standardDebugManifest.get().asFile,
            ),
            VariantSpec(
                variantName = "standardRelease",
                expectedPackage = "com.mysmsapp.privatesms",
                isStandardFlavor = true,
                manifestFile = standardReleaseManifest.get().asFile,
            ),
        )

        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }

        val violations = mutableListOf<String>()
        val reportLines = mutableListOf<String>()

        for (spec in variants) {
            if (!spec.manifestFile.isFile) {
                violations += "${spec.variantName}: merged manifest not found at ${spec.manifestFile}"
                continue
            }

            val doc = dbf.newDocumentBuilder().parse(spec.manifestFile)
            val root = doc.documentElement
            val actualPackage = root.getAttribute("package").trim()
            if (actualPackage != spec.expectedPackage) {
                violations += "${spec.variantName}: expected package='${spec.expectedPackage}', found '$actualPackage'"
            }

            val appNodes = root.getElementsByTagName("application")
            if (appNodes.length != 1) {
                violations += "${spec.variantName}: expected exactly 1 <application> tag, found ${appNodes.length}"
            } else {
                val appEl = appNodes.item(0) as Element
                val allowBackup = appEl.getAttributeNS(ANDROID_NS, "allowBackup")
                    .ifEmpty { appEl.getAttribute("android:allowBackup") }
                    .trim()
                if (allowBackup != "false") {
                    violations += "${spec.variantName}: expected android:allowBackup=\"false\", found '$allowBackup'"
                }
            }

            val allowedPermissions = buildSet {
                addAll(COMMON_ALLOWED_PERMISSIONS)
                add("${spec.expectedPackage}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
                if (spec.isStandardFlavor) {
                    addAll(STANDARD_ONLY_NETWORK_PERMISSIONS)
                }
            }

            val grantedPermissions = linkedSetOf<String>()
            for (tagName in PERMISSION_TAGS) {
                val nodes = root.getElementsByTagName(tagName)
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as Element
                    val toolsNode = el.getAttributeNS(TOOLS_NS, "node")
                        .ifEmpty { el.getAttribute("tools:node") }
                        .trim()
                    if (toolsNode == "remove" || toolsNode == "removeAll") {
                        continue
                    }
                    val permName = el.getAttributeNS(ANDROID_NS, "name")
                        .ifEmpty { el.getAttribute("android:name") }
                        .trim()
                    if (permName.isEmpty()) {
                        violations += "${spec.variantName}: <$tagName> missing android:name attribute"
                        continue
                    }
                    grantedPermissions += permName
                    if (permName in STRICTLY_FORBIDDEN_PERMISSIONS) {
                        violations += "${spec.variantName}: merged manifest contains strictly forbidden permission '$permName'"
                    } else if (permName !in allowedPermissions) {
                        violations += "${spec.variantName}: merged manifest contains unauthorized permission '$permName' outside docs/PERMISSIONS.md allowlist"
                    }
                }
            }

            if (!spec.isStandardFlavor) {
                for (netPerm in STANDARD_ONLY_NETWORK_PERMISSIONS) {
                    if (netPerm in grantedPermissions) {
                        violations += "${spec.variantName}: offline merged manifest MUST NOT contain '$netPerm'"
                    }
                }
            } else {
                for (netPerm in STANDARD_ONLY_NETWORK_PERMISSIONS) {
                    if (netPerm !in grantedPermissions) {
                        violations += "${spec.variantName}: standard merged manifest expected '$netPerm' from :feature:backup"
                    }
                }
            }

            reportLines += "${spec.variantName} ($actualPackage) -> ${grantedPermissions.sorted()}"
            logger.lifecycle("Verified merged manifest allowlist for ${spec.variantName}: ${grantedPermissions.size} approved permissions")
        }

        val out = reportFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText(reportLines.joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Merged AndroidManifest permission allowlist check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }

    private data class VariantSpec(
        val variantName: String,
        val expectedPackage: String,
        val isStandardFlavor: Boolean,
        val manifestFile: File,
    )

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"
        private val PERMISSION_TAGS = listOf(
            "uses-permission",
            "uses-permission-sdk-23",
            "uses-permission-sdk-m",
        )

        val COMMON_ALLOWED_PERMISSIONS = setOf(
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
            "android.permission.WAKE_LOCK",
        )

        val STANDARD_ONLY_NETWORK_PERMISSIONS = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )

        val STRICTLY_FORBIDDEN_PERMISSIONS = setOf(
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
    }
}

val verifyOfflineManifestNoInternet by tasks.registering(VerifyMergedManifestPermissionsTask::class) {
    group = "verification"
    description = "Validates all four :app merged manifests (offlineDebug, offlineRelease, standardDebug, standardRelease) via XML DOM allowlists."
    dependsOn(
        ":app:processOfflineDebugManifest",
        ":app:processOfflineReleaseManifest",
        ":app:processStandardDebugManifest",
        ":app:processStandardReleaseManifest",
    )
    offlineDebugManifest.set(
        layout.projectDirectory.file("app/build/intermediates/merged_manifests/offlineDebug/processOfflineDebugManifest/AndroidManifest.xml")
    )
    offlineReleaseManifest.set(
        layout.projectDirectory.file("app/build/intermediates/merged_manifests/offlineRelease/processOfflineReleaseManifest/AndroidManifest.xml")
    )
    standardDebugManifest.set(
        layout.projectDirectory.file("app/build/intermediates/merged_manifests/standardDebug/processStandardDebugManifest/AndroidManifest.xml")
    )
    standardReleaseManifest.set(
        layout.projectDirectory.file("app/build/intermediates/merged_manifests/standardRelease/processStandardReleaseManifest/AndroidManifest.xml")
    )
    reportFile.set(layout.buildDirectory.file("reports/manifest-isolation/merged-manifest-permissions-report.txt"))
}

val verifyMergedManifestPermissions by tasks.registering {
    group = "verification"
    description = "Alias for verifyOfflineManifestNoInternet validating all four :app merged manifests against docs/PERMISSIONS.md."
    dependsOn(verifyOfflineManifestNoInternet)
}

val verifyLoggingGuardrails by tasks.registering {
    group = "verification"
    description = "Verifies production sources ban raw android.util.Log outside :core:logging, stdout/stderr println, and sensitive printableCode/body logging."

    doLast {
        val rawLogCallRegex = Regex("""\bLog\s*\.\s*(?:v|d|i|w|e|wtf|println|getStackTraceString)\s*\(""")
        val printlnCallRegex = Regex("""(?<![.\w])println\s*\(|System\.(?:out|err)\.print(?:ln)?\s*\(|\.printStackTrace\s*\(""")
        val printableCodeInterpRegex = Regex("""\$\{?[^}\n]*\bprintableCode\b""")
        val sensitiveLogArgRegex = Regex(
            """(?i)\b(?:[A-Za-z0-9_]*log(?:ger)?|Log|println|print)\s*(?:\.\s*(?:v|d|i|w|e|wtf|info|warn|error|debug|verbose|record\w*))?\s*\([^;{}]{0,400}?(?:\bprintableCode\b|\.\s*body\b|\bsmsBody\b|\bmmsBody\b|\brawBody\b|\bmessageBody\b)"""
        )
        val violations = mutableListOf<String>()

        for (sub in rootProject.subprojects) {
            val srcRoot = sub.file("src")
            if (!srcRoot.exists()) continue

            for (sourceFile in srcRoot.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }) {
                val rel = sourceFile.relativeTo(sub.projectDir).invariantSeparatorsPath
                val isTestSource = rel.startsWith("src/test") || rel.startsWith("src/androidTest")
                if (isTestSource) continue

                val codeOnly = sourceFile.readText()
                    .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                    .lines()
                    .filterNot { it.trimStart().startsWith("//") }
                    .joinToString("\n")

                if (sub.path != ":core:logging") {
                    if (codeOnly.contains("import android.util.Log") ||
                        codeOnly.contains("android.util.Log.") ||
                        rawLogCallRegex.containsMatchIn(codeOnly)
                    ) {
                        violations += "${sub.path}/$rel uses raw android.util.Log outside :core:logging"
                    }
                }

                if (printlnCallRegex.containsMatchIn(codeOnly)) {
                    violations += "${sub.path}/$rel uses forbidden stdout/stderr println or printStackTrace in production code"
                }

                if (printableCodeInterpRegex.containsMatchIn(codeOnly)) {
                    violations += "${sub.path}/$rel interpolates RecoveryKey.printableCode into a String"
                }

                if (sensitiveLogArgRegex.containsMatchIn(codeOnly)) {
                    violations += "${sub.path}/$rel logs sensitive printableCode or message body content"
                }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Logging & PII redaction guardrail check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }
}

verifyNetworkIsolation.configure {
    dependsOn(verifyLoggingGuardrails)
}

val verifyArchitectureBoundaries by tasks.registering {
    group = "verification"
    description = "Verifies single namespace (com.mysmsapp.privatesms), single Room @Database (PrivateSmsDatabase), exportSchema=true, no destructive migrations, and consolidated theme/logger boundaries."

    doLast {
        val violations = mutableListOf<String>()
        val databaseDeclarations = mutableListOf<String>()

        subprojects.forEach { sub ->
            val srcRoot = sub.file("src")
            if (srcRoot.exists()) {
                srcRoot.walkTopDown().forEach { entry ->
                    val rel = entry.relativeTo(sub.projectDir).invariantSeparatorsPath
                    if (entry.isDirectory && entry.name == "rupeevault") {
                        violations += "${sub.path}/$rel: forbidden legacy 'rupeevault' source directory"
                    }
                    if (entry.isFile && (entry.extension == "kt" || entry.extension == "java")) {
                        val isTestSource = rel.startsWith("src/test") || rel.startsWith("src/androidTest")
                        val text = entry.readText()

                        if (text.contains("com.rupeevault")) {
                            violations += "${sub.path}/$rel: contains forbidden 'com.rupeevault' reference"
                        }

                        if (!isTestSource) {
                            if (Regex("""@Database\s*\(""").containsMatchIn(text)) {
                                databaseDeclarations += "${sub.path}/$rel"
                                if (sub.path != ":core:database" || !text.contains("class PrivateSmsDatabase")) {
                                    violations += "${sub.path}/$rel: @Database must only be PrivateSmsDatabase in :core:database"
                                }
                            }
                            if (Regex("""exportSchema\s*=\s*false""").containsMatchIn(text)) {
                                violations += "${sub.path}/$rel: exportSchema = false is forbidden"
                            }
                            if (Regex("""fallbackToDestructiveMigration\w*\s*\(""").containsMatchIn(text)) {
                                violations += "${sub.path}/$rel: fallbackToDestructiveMigration is strictly forbidden"
                            }
                            val forbiddenLegacySymbols = listOf(
                                "SmsAppDatabase",
                                "SqlCipherKeyManager",
                                "PassbookEntryEntity",
                                "PassbookExtractor",
                                "RedactingPrivacySafeLogger",
                                "RupeeVaultTheme",
                                "PrivateSmsTheme",
                                "PassbookColors",
                            )
                            forbiddenLegacySymbols.forEach { symbol ->
                                if (text.contains(symbol)) {
                                    violations += "${sub.path}/$rel: references retired legacy symbol '$symbol'"
                                }
                            }
                        }
                    }
                }
            }
        }

        if (databaseDeclarations.size != 1) {
            violations += "Expected exactly 1 Room @Database declaration across all modules, found ${databaseDeclarations.size}: $databaseDeclarations"
        }

        val schemaDir = file("core/database/schemas/com.mysmsapp.privatesms.core.database.PrivateSmsDatabase")
        listOf("1.json", "2.json").forEach { schemaFile ->
            if (!schemaDir.resolve(schemaFile).isFile) {
                violations += "Missing exported Room schema file: ${schemaDir.relativeTo(projectDir)}/$schemaFile"
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Architecture boundary verification failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }
}

tasks.named("check") {
    dependsOn(
        verifyNative16KbAlignment,
        "verifyResolvedDependencies",
        "verifyBytecodeIsolation",
        "verifyManifestPermissionsAndIsolation",
        verifyNetworkIsolation,
        verifyLoggingGuardrails,
        verifyOfflineManifestNoInternet,
        verifyArchitectureBoundaries,
    )
}

subprojects {
    tasks.withType<Test>().configureEach {
        if (systemProperties["robolectric.dependency.repo.url"] == null) {
            systemProperty(
                "robolectric.dependency.repo.url",
                "https://maven-central.storage-download.googleapis.com/maven2",
            )
        }
    }
}
