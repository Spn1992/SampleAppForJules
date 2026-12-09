import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import org.w3c.dom.Element

plugins {
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.detekt)
}

abstract class VerifyNative16KbAlignmentTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val releaseApkDirectories: ConfigurableFileCollection

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    private data class ApkSoZipRecord(
        val entryName: String,
        val compressionMethod: Int,
        val localCompressionMethod: Int,
        val localHeaderOffset: Long,
        val dataOffset: Long,
    )

    @TaskAction
    fun verify() {
        val requiredAbis = setOf("arm64-v8a", "x86_64")
        val minPageAlignment = 0x4000L // 16 KB (16,384 bytes)
        val reportLines = mutableListOf<String>()
        val violations = mutableListOf<String>()

        // Inspect assembled standardRelease and offlineRelease APKs for 100% of packaged lib/<abi>/*.so files:
        //  - Uncompressed ZIP storage (STORED / method 0)
        //  - 16 KB (0x4000) ZIP file data offset alignment
        //  - 16 KB (0x4000) ELF PT_LOAD program header alignment
        val releaseApks = releaseApkDirectories.files
            .flatMap { dir ->
                if (dir.isDirectory) {
                    dir.walkTopDown().filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }.toList()
                } else if (dir.isFile && dir.extension.equals("apk", ignoreCase = true)) {
                    listOf(dir)
                } else {
                    emptyList()
                }
            }
            .distinctBy { it.canonicalPath }
            .sortedBy { it.name }

        val hasStandardRelease = releaseApks.any { it.name.contains("standard") && it.name.contains("release") }
        val hasOfflineRelease = releaseApks.any { it.name.contains("offline") && it.name.contains("release") }
        if (!hasStandardRelease || !hasOfflineRelease) {
            throw GradleException(
                "Expected assembled standardRelease and offlineRelease APKs for 16 KB native verification, found: " +
                    releaseApks.map { it.name },
            )
        }

        for (apk in releaseApks) {
            val foundAbis = mutableSetOf<String>()
            val zipSoRecords = parseApkSoZipRecords(apk, violations)
            if (zipSoRecords.isEmpty()) {
                violations += "${apk.name}: contains zero packaged native libraries under lib/<abi>/*.so"
                continue
            }

            ZipFile(apk).use { zip ->
                for (record in zipSoRecords) {
                    val parts = record.entryName.split('/')
                    if (parts.size >= 3) {
                        foundAbis += parts[1]
                    }

                    if (record.compressionMethod != ZipEntry.STORED || record.localCompressionMethod != ZipEntry.STORED) {
                        violations += "${apk.name}!/${record.entryName}: native library is compressed " +
                            "(cdMethod=${record.compressionMethod}, localMethod=${record.localCompressionMethod}); " +
                            "must be STORED (0) for 16 KB direct mmap page alignment"
                    }

                    val zipOffsetRemainder = record.dataOffset % minPageAlignment
                    if (zipOffsetRemainder != 0L) {
                        violations += "${apk.name}!/${record.entryName}: ZIP data offset 0x${record.dataOffset.toString(16)} " +
                            "is not 16 KB (0x4000) aligned (remainder=0x${zipOffsetRemainder.toString(16)})"
                    }

                    val zipEntry = zip.getEntry(record.entryName)
                    if (zipEntry == null) {
                        violations += "${apk.name}!/${record.entryName}: entry missing from ZipFile index"
                        continue
                    }

                    val elfBytes = zip.getInputStream(zipEntry).use { it.readBytes() }
                    val loadAlignments = inspectElfPtLoadAlignments(
                        artifactName = apk.name,
                        entryName = record.entryName,
                        elfBytes = elfBytes,
                        minAlignment = minPageAlignment,
                        violations = violations,
                    )
                    val formattedAlignments = loadAlignments.joinToString(", ") { "0x${it.toString(16)}" }
                    val storageLabel = if (record.compressionMethod == ZipEntry.STORED) "STORED" else "METHOD_${record.compressionMethod}"
                    reportLines += "APK ${apk.name}!/${record.entryName} -> zip=$storageLabel, " +
                        "zip_offset=0x${record.dataOffset.toString(16)} (mod 0x4000=0x${zipOffsetRemainder.toString(16)}), " +
                        "PT_LOAD alignments: [$formattedAlignments]"
                }
            }

            val missingAbis = requiredAbis - foundAbis
            if (missingAbis.isNotEmpty()) {
                violations += "${apk.name}: missing required 64-bit ABIs $missingAbis (found $foundAbis)"
            }
            logger.lifecycle(
                "Verified 16 KB (0x4000) ELF PT_LOAD and uncompressed ZIP offset alignment for ${apk.name} " +
                    "(${zipSoRecords.size} shared libraries across $foundAbis)",
            )
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(reportLines.joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Android 16 KB (0x4000) ELF PT_LOAD & ZIP alignment check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }
    }

    private fun parseApkSoZipRecords(
        apkFile: File,
        violations: MutableList<String>,
    ): List<ApkSoZipRecord> {
        val records = mutableListOf<ApkSoZipRecord>()
        RandomAccessFile(apkFile, "r").use { raf ->
            val fileLength = raf.length()
            if (fileLength < 22L) {
                violations += "${apkFile.name}: truncated ZIP archive ($fileLength bytes)"
                return emptyList()
            }

            val maxTail = minOf(fileLength, 65_557L).toInt()
            val tailBytes = ByteArray(maxTail)
            val tailStart = fileLength - maxTail
            raf.seek(tailStart)
            raf.readFully(tailBytes)
            val tailBuf = ByteBuffer.wrap(tailBytes).order(ByteOrder.LITTLE_ENDIAN)

            var eocdRelativePos = -1
            for (pos in (maxTail - 22) downTo 0) {
                if (tailBuf.getInt(pos) == 0x06054b50) {
                    eocdRelativePos = pos
                    break
                }
            }
            if (eocdRelativePos < 0) {
                violations += "${apkFile.name}: ZIP End of Central Directory (0x06054b50) not found"
                return emptyList()
            }

            val cdSize = tailBuf.getInt(eocdRelativePos + 12).toLong() and 0xFFFF_FFFFL
            val cdOffset = tailBuf.getInt(eocdRelativePos + 16).toLong() and 0xFFFF_FFFFL
            if (cdOffset < 0L || cdSize < 0L || cdOffset + cdSize > fileLength || cdSize > Int.MAX_VALUE) {
                violations += "${apkFile.name}: invalid Central Directory bounds (offset=$cdOffset, size=$cdSize)"
                return emptyList()
            }

            val cdBytes = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cdBytes)
            val cdBuf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

            var cursor = 0
            val localHeaderBytes = ByteArray(30)
            val localHeaderBuf = ByteBuffer.wrap(localHeaderBytes).order(ByteOrder.LITTLE_ENDIAN)

            while (cursor + 46 <= cdBytes.size) {
                val sig = cdBuf.getInt(cursor)
                if (sig != 0x02014b50) {
                    violations += "${apkFile.name}: unexpected Central Directory entry signature 0x${sig.toUInt().toString(16)}"
                    break
                }
                val compressionMethod = cdBuf.getShort(cursor + 10).toInt() and 0xFFFF
                val nameLen = cdBuf.getShort(cursor + 28).toInt() and 0xFFFF
                val extraLen = cdBuf.getShort(cursor + 30).toInt() and 0xFFFF
                val commentLen = cdBuf.getShort(cursor + 32).toInt() and 0xFFFF
                val localHeaderOffset = cdBuf.getInt(cursor + 42).toLong() and 0xFFFF_FFFFL

                val nameStart = cursor + 46
                if (nameStart + nameLen > cdBytes.size) {
                    violations += "${apkFile.name}: Central Directory filename exceeds buffer"
                    break
                }
                val entryName = String(cdBytes, nameStart, nameLen, StandardCharsets.UTF_8)
                cursor = nameStart + nameLen + extraLen + commentLen

                if (!entryName.startsWith("lib/") || !entryName.endsWith(".so")) {
                    continue
                }

                if (localHeaderOffset + 30L > fileLength) {
                    violations += "${apkFile.name}!/${entryName}: Local File Header offset $localHeaderOffset exceeds file bounds"
                    continue
                }
                raf.seek(localHeaderOffset)
                raf.readFully(localHeaderBytes)
                val localSig = localHeaderBuf.getInt(0)
                if (localSig != 0x04034b50) {
                    violations += "${apkFile.name}!/${entryName}: invalid Local File Header signature 0x${localSig.toUInt().toString(16)}"
                    continue
                }
                val localCompressionMethod = localHeaderBuf.getShort(8).toInt() and 0xFFFF
                val localNameLen = localHeaderBuf.getShort(26).toInt() and 0xFFFF
                val localExtraLen = localHeaderBuf.getShort(28).toInt() and 0xFFFF
                val dataOffset = localHeaderOffset + 30L + localNameLen.toLong() + localExtraLen.toLong()

                records += ApkSoZipRecord(
                    entryName = entryName,
                    compressionMethod = compressionMethod,
                    localCompressionMethod = localCompressionMethod,
                    localHeaderOffset = localHeaderOffset,
                    dataOffset = dataOffset,
                )
            }
        }
        return records.sortedBy { it.entryName }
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
    description = "Verifies 16 KB (0x4000) ELF PT_LOAD alignment and uncompressed 16 KB ZIP offsets across assembled release APKs."
    dependsOn(":app:assembleStandardRelease", ":app:assembleOfflineRelease")
    releaseApkDirectories.from(
        file("app/build/outputs/apk/standard/release"),
        file("app/build/outputs/apk/offline/release"),
    )
    reportFile.set(layout.buildDirectory.file("reports/native-alignment/16kb-alignment-report.txt"))
}

val verifyNetworkIsolation by tasks.registering {
    group = "verification"
    description = "Verifies only :feature:backup (standard flavor) uses HTTP clients or INTERNET permission, and zero banned SDKs exist."

    doLast {
        val forbiddenHttpClientImports = listOf(
            "import okhttp3.",
            "import retrofit2.",
            "import io.ktor.client.",
            "import java.net.HttpURLConnection",
            "import javax.net.ssl.HttpsURLConnection",
            "import java.net.Socket",
            "import com.android.volley.",
            "import org.chromium.net.",
        )
        val forbiddenHttpClientDeps = listOf(
            "libs.okhttp",
            "okhttp3",
            "retrofit",
            "ktor-client",
            "volley",
            "cronet",
            "google-api-client",
        )
        val globallyForbiddenLibs = listOf(
            "firebase-analytics",
            "play-services-ads",
            "com.amplitude",
            "com.mixpanel",
            "com.segment",
            "com.openai",
            "com.google.ai.client.generativeai",
            "com.anthropic",
        )

        val violations = mutableListOf<String>()

        val rootCatalog = file("gradle/libs.versions.toml").readText()
        globallyForbiddenLibs.forEach { banned ->
            if (rootCatalog.contains(banned, ignoreCase = true)) {
                violations += "gradle/libs.versions.toml contains forbidden telemetry/ad/cloud-AI library '$banned'"
            }
        }

        subprojects.forEach { sub ->
            val buildFile = sub.file("build.gradle.kts")
            if (buildFile.exists()) {
                val buildContent = buildFile.readText()
                globallyForbiddenLibs.forEach { banned ->
                    if (buildContent.contains(banned, ignoreCase = true)) {
                        violations += "${sub.path}/build.gradle.kts declares forbidden dependency '$banned'"
                    }
                }
                if (sub.path != ":feature:backup") {
                    forbiddenHttpClientDeps.forEach { dep ->
                        if (buildContent.contains(dep)) {
                            violations += "${sub.path}/build.gradle.kts declares HTTP client dependency '$dep' outside :feature:backup"
                        }
                    }
                } else {
                    // Even inside :feature:backup, HTTP client must be scoped to standard flavor only
                    if (Regex("""(?<!standard)Implementation\s*\(\s*libs\.okhttp\s*\)""").containsMatchIn(buildContent)) {
                        violations += ":feature:backup/build.gradle.kts must scope libs.okhttp to standardImplementation only"
                    }
                }
            }

            val srcRoot = sub.file("src")
            if (srcRoot.exists()) {
                val rawLogCallRegex = Regex("""\bLog\s*\.\s*(?:v|d|i|w|e|wtf|println|getStackTraceString)\s*\(""")
                val printlnCallRegex = Regex("""(?<![.\w])println\s*\(|System\.(?:out|err)\.print(?:ln)?\s*\(|\.printStackTrace\s*\(""")
                val printableCodeInterpRegex = Regex("""\$\{?[^}\n]*\bprintableCode\b""")
                val sensitiveLogArgRegex = Regex(
                    """(?i)\b(?:[A-Za-z0-9_]*log(?:ger)?|Log|println|print)\s*(?:\.\s*(?:v|d|i|w|e|wtf|info|warn|error|debug|verbose|record\w*))?\s*\([^;{}]{0,400}?(?:\bprintableCode\b|\.\s*body\b|\bsmsBody\b|\bmmsBody\b|\brawBody\b|\bmessageBody\b)"""
                )

                srcRoot.walkTopDown()
                    .filter { it.isFile }
                    .forEach { sourceFile ->
                        val rel = sourceFile.relativeTo(sub.projectDir).invariantSeparatorsPath
                        val isTestSource = rel.startsWith("src/test") || rel.startsWith("src/androidTest")
                        val isOfflineSource = rel.startsWith("src/offline/")
                        val text = sourceFile.readText()

                        if (!isTestSource && (sourceFile.extension == "kt" || sourceFile.extension == "java")) {
                            if (sub.path != ":feature:backup" || isOfflineSource) {
                                forbiddenHttpClientImports.forEach { imp ->
                                    if (text.contains(imp)) {
                                        violations += "${sub.path}/$rel imports forbidden HTTP client '$imp'"
                                    }
                                }
                            }

                            val codeOnly = text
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

                        if (!isTestSource && sourceFile.name == "AndroidManifest.xml") {
                            val declaresInternetGrant = text.contains("android.permission.INTERNET") &&
                                !text.contains("tools:node=\"remove\"")
                            if (declaresInternetGrant && (sub.path != ":feature:backup" || !rel.startsWith("src/standard/"))) {
                                violations += "${sub.path}/$rel declares android.permission.INTERNET outside :feature:backup/src/standard"
                            }
                        }
                    }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Network & dependency isolation check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }
}

val verifyOfflineManifestNoInternet by tasks.registering {
    group = "verification"
    description = "Verifies merged offlineDebug and offlineRelease manifests contain zero network permissions while standardDebug and standardRelease include backup network permission."
    dependsOn(
        ":app:processOfflineDebugManifest",
        ":app:processOfflineReleaseManifest",
        ":app:processStandardDebugManifest",
        ":app:processStandardReleaseManifest",
    )

    doLast {
        val mergedRoot = file("app/build/intermediates/merged_manifests")
        val allManifests = mergedRoot.walkTopDown()
            .filter { it.isFile && it.name == "AndroidManifest.xml" }
            .toList()

        val offlineDebugManifests = allManifests.filter { it.invariantSeparatorsPath.contains("/offlineDebug/") }
        val offlineReleaseManifests = allManifests.filter { it.invariantSeparatorsPath.contains("/offlineRelease/") }
        if (offlineDebugManifests.isEmpty() || offlineReleaseManifests.isEmpty()) {
            throw GradleException(
                "Expected merged offlineDebug and offlineRelease AndroidManifest.xml files under app/build/intermediates/merged_manifests " +
                    "(found debug=${offlineDebugManifests.size}, release=${offlineReleaseManifests.size})"
            )
        }

        (offlineDebugManifests + offlineReleaseManifests).forEach { manifest ->
            val content = manifest.readText()
            if (content.contains("android.permission.INTERNET")) {
                throw GradleException(
                    "Offline merged manifest ${manifest.relativeTo(projectDir)} MUST NOT contain android.permission.INTERNET!"
                )
            }
            if (content.contains("android.permission.ACCESS_NETWORK_STATE")) {
                throw GradleException(
                    "Offline merged manifest ${manifest.relativeTo(projectDir)} MUST NOT contain android.permission.ACCESS_NETWORK_STATE!"
                )
            }
        }

        val standardDebugManifests = allManifests.filter { it.invariantSeparatorsPath.contains("/standardDebug/") }
        val standardReleaseManifests = allManifests.filter { it.invariantSeparatorsPath.contains("/standardRelease/") }
        if (standardDebugManifests.isEmpty() || standardReleaseManifests.isEmpty()) {
            throw GradleException(
                "Expected merged standardDebug and standardRelease AndroidManifest.xml files under app/build/intermediates/merged_manifests " +
                    "(found debug=${standardDebugManifests.size}, release=${standardReleaseManifests.size})"
            )
        }

        (standardDebugManifests + standardReleaseManifests).forEach { manifest ->
            val content = manifest.readText()
            if (!content.contains("android.permission.INTERNET")) {
                throw GradleException(
                    "Standard merged manifest ${manifest.relativeTo(projectDir)} expected android.permission.INTERNET from :feature:backup!"
                )
            }
        }
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    parallel = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    source.setFrom(
        files(
            subprojects.flatMap { sub ->
                listOf(
                    sub.file("src/main/kotlin"),
                    sub.file("src/standard/kotlin"),
                    sub.file("src/offline/kotlin"),
                    sub.file("src/test/kotlin"),
                    sub.file("src/testStandard/kotlin"),
                    sub.file("src/androidTest/kotlin"),
                )
            },
        ),
    )
}

val generateLicenseReport by tasks.registering {
    group = "reporting"
    description = "Audits release runtime dependency licences across standard and offline flavors, rejecting copyleft GPL/AGPL dependencies."

    val jsonReportFile = layout.buildDirectory.file("reports/licenses/license-report.json")
    val markdownReportFile = layout.buildDirectory.file("reports/licenses/THIRD_PARTY_NOTICES.md")
    outputs.files(jsonReportFile, markdownReportFile)

    doLast {
        val appProject = project(":app")
        val runtimeConfigs = listOf(
            appProject.configurations.getByName("standardReleaseRuntimeClasspath"),
            appProject.configurations.getByName("offlineReleaseRuntimeClasspath"),
        )

        val componentIds = runtimeConfigs
            .flatMap { cfg -> cfg.incoming.resolutionResult.allComponents.map { it.id } }
            .filterIsInstance<ModuleComponentIdentifier>()
            .distinctBy { "${it.group}:${it.module}:${it.version}" }
            .sortedBy { "${it.group}:${it.module}:${it.version}" }

        check(componentIds.isNotEmpty()) { "Resolved zero external runtime dependencies on :app release classpaths" }

        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }

        fun resolvePomFile(group: String, module: String, version: String): File? {
            val dep = dependencies.create("$group:$module:$version@pom")
            val detached = configurations.detachedConfiguration(dep).apply { isTransitive = false }
            return runCatching { detached.resolve().firstOrNull() }.getOrNull()
        }

        fun extractLicensesFromPomChain(initialPom: File?, depth: Int = 0): List<Pair<String, String>> {
            if (initialPom == null || !initialPom.isFile || depth > 5) return emptyList()
            val doc = runCatching { dbf.newDocumentBuilder().parse(initialPom) }.getOrNull() ?: return emptyList()
            val root = doc.documentElement ?: return emptyList()

            val licensesNodes = root.childNodes
            val found = mutableListOf<Pair<String, String>>()
            var parentGroup: String? = null
            var parentArtifact: String? = null
            var parentVersion: String? = null

            for (i in 0 until licensesNodes.length) {
                val node = licensesNodes.item(i) as? Element ?: continue
                if (node.tagName == "licenses") {
                    val licenseItems = node.getElementsByTagName("license")
                    for (j in 0 until licenseItems.length) {
                        val licEl = licenseItems.item(j) as? Element ?: continue
                        val name = licEl.getElementsByTagName("name").item(0)?.textContent?.trim().orEmpty()
                        val url = licEl.getElementsByTagName("url").item(0)?.textContent?.trim().orEmpty()
                        if (name.isNotEmpty() || url.isNotEmpty()) {
                            found += (name.ifEmpty { url } to url)
                        }
                    }
                } else if (node.tagName == "parent") {
                    parentGroup = node.getElementsByTagName("groupId").item(0)?.textContent?.trim()
                    parentArtifact = node.getElementsByTagName("artifactId").item(0)?.textContent?.trim()
                    parentVersion = node.getElementsByTagName("version").item(0)?.textContent?.trim()
                }
            }

            if (found.isNotEmpty()) return found
            if (!parentGroup.isNullOrBlank() && !parentArtifact.isNullOrBlank() && !parentVersion.isNullOrBlank()) {
                return extractLicensesFromPomChain(resolvePomFile(parentGroup, parentArtifact, parentVersion), depth + 1)
            }
            return emptyList()
        }

        val pomQueryResult = dependencies.createArtifactResolutionQuery()
            .forComponents(componentIds)
            .withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java)
            .execute()

        val pomByCoordinate = mutableMapOf<String, File>()
        for (component in pomQueryResult.resolvedComponents) {
            val id = component.id as? ModuleComponentIdentifier ?: continue
            val pomArtifact = component.getArtifacts(MavenPomArtifact::class.java)
                .filterIsInstance<ResolvedArtifactResult>()
                .firstOrNull()
            if (pomArtifact != null) {
                pomByCoordinate["${id.group}:${id.module}:${id.version}"] = pomArtifact.file
            }
        }

        val forbiddenLicenseTokens = listOf("GPL-3", "GNU General Public License v3", "AGPL", "SSPL", "Commons Clause")
        val violations = mutableListOf<String>()
        val jsonEntries = mutableListOf<String>()
        val mdRows = mutableListOf<String>()

        for (id in componentIds) {
            val coord = "${id.group}:${id.module}:${id.version}"
            val pomFile = pomByCoordinate[coord] ?: resolvePomFile(id.group, id.module, id.version)
            val licenses = extractLicensesFromPomChain(pomFile)
            if (licenses.isEmpty()) {
                violations += "$coord has no machine-readable <licenses> metadata in POM chain"
                continue
            }

            for ((licName, licUrl) in licenses) {
                val combined = "$licName $licUrl"
                val isLgplOnly = combined.contains("LGPL", ignoreCase = true) || combined.contains("Lesser", ignoreCase = true)
                if (!isLgplOnly && forbiddenLicenseTokens.any { combined.contains(it, ignoreCase = true) }) {
                    violations += "$coord declares forbidden copyleft license '$licName' ($licUrl)"
                }
            }

            val joinedNames = licenses.joinToString("; ") { it.first }
            val joinedUrls = licenses.map { it.second }.filter { it.isNotEmpty() }.joinToString("; ")
            val escapedNames = joinedNames.replace("\\", "\\\\").replace("\"", "\\\"")
            val escapedUrls = joinedUrls.replace("\\", "\\\\").replace("\"", "\\\"")
            jsonEntries += """    {"coordinate": "$coord", "licenses": "$escapedNames", "urls": "$escapedUrls"}"""
            mdRows += "| `$coord` | $joinedNames | ${joinedUrls.ifEmpty { "-" }} |"
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Open-source license compliance check failed:\n" +
                    violations.joinToString("\n") { " - $it" },
            )
        }

        val outJson = jsonReportFile.get().asFile
        outJson.parentFile.mkdirs()
        outJson.writeText(
            "{\n  \"dependencyCount\": ${componentIds.size},\n  \"dependencies\": [\n" +
                jsonEntries.joinToString(",\n") +
                "\n  ]\n}\n",
        )

        val outMd = markdownReportFile.get().asFile
        outMd.parentFile.mkdirs()
        outMd.writeText(
            "# Third-Party Open-Source License Report\n\n" +
                "| Coordinate | Licence | URL |\n|---|---|---|\n" +
                mdRows.joinToString("\n") +
                "\n",
        )
        logger.lifecycle("Audited ${componentIds.size} runtime dependencies with zero GPL-3.0/AGPL-3.0 violations -> ${outJson.relativeTo(projectDir)}")
    }
}

tasks.named("check") {
    dependsOn(verifyNative16KbAlignment, verifyNetworkIsolation, verifyOfflineManifestNoInternet)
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
