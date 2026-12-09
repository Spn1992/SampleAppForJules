import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.AttributeCompatibilityRule
import org.gradle.api.attributes.AttributeDisambiguationRule
import org.gradle.api.attributes.CompatibilityCheckDetails
import org.gradle.api.attributes.MultipleCandidatesDetails
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment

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
    alias(libs.plugins.licensee) apply false
}

detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    source.setFrom(
        fileTree(rootDir) {
            include("**/src/main/kotlin/**/*.kt", "**/src/standard/kotlin/**/*.kt", "**/src/offline/kotlin/**/*.kt")
            exclude("**/build/**", "build-logic/**")
        }
    )
}

abstract class AndroidJvmEnvironmentCompatibilityRule : AttributeCompatibilityRule<TargetJvmEnvironment> {
    override fun execute(details: CompatibilityCheckDetails<TargetJvmEnvironment>) {
        if (details.consumerValue?.name == TargetJvmEnvironment.ANDROID &&
            details.producerValue?.name == TargetJvmEnvironment.STANDARD_JVM
        ) {
            details.compatible()
        }
    }
}

abstract class AndroidJvmEnvironmentDisambiguationRule : AttributeDisambiguationRule<TargetJvmEnvironment> {
    override fun execute(details: MultipleCandidatesDetails<TargetJvmEnvironment>) {
        val androidCandidate = details.candidateValues.firstOrNull { it.name == TargetJvmEnvironment.ANDROID }
        if (androidCandidate != null) {
            details.closestMatch(androidCandidate)
        }
    }
}

dependencies.attributesSchema {
    attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE) {
        compatibilityRules.add(AndroidJvmEnvironmentCompatibilityRule::class.java)
        disambiguationRules.add(AndroidJvmEnvironmentDisambiguationRule::class.java)
    }
}

val nativeAlignmentAudit: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(
            Usage.USAGE_ATTRIBUTE,
            objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
        )
        attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.ANDROID),
        )
        attribute(
            Attribute.of("com.android.build.api.attributes.BuildTypeAttr", String::class.java),
            "release",
        )
    }
}

dependencies {
    nativeAlignmentAudit(libs.sqlcipher.android)
    nativeAlignmentAudit(libs.argon2kt)
    nativeAlignmentAudit(libs.litert)
}

abstract class VerifyNative16KbAlignmentTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val aarFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val releaseApkDirs: ConfigurableFileCollection

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    private data class ZipNativeEntry(
        val name: String,
        val cdCompressionMethod: Int,
        val localCompressionMethod: Int,
        val dataOffset: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
    )

    @TaskAction
    fun verify() {
        val requiredAbis = setOf("arm64-v8a", "x86_64")
        val minPageAlignment = 0x4000L // 16 KB (16,384 bytes)
        val reportLines = mutableListOf<String>()
        val violations = mutableListOf<String>()

        // 1. Audit transitive native AARs that bundle JNI shared libraries under jni/<abi>/*.so
        val resolvedArtifacts = aarFiles.files
            .filter { it.isFile && it.extension == "aar" }
            .sortedBy { it.name }

        var nativeAarCount = 0
        for (aar in resolvedArtifacts) {
            ZipFile(aar).use { zip ->
                val soEntries = zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("jni/") && it.name.endsWith(".so") }
                    .sortedBy { it.name }
                    .toList()

                if (soEntries.isEmpty()) {
                    return@use
                }
                nativeAarCount++
                val foundAbis = mutableSetOf<String>()
                for (entry in soEntries) {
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
                    reportLines += "AAR ${aar.name}!/${entry.name} -> PT_LOAD alignments: [$formattedAlignments]"
                }

                val missingAbis = requiredAbis - foundAbis
                if (missingAbis.isNotEmpty()) {
                    violations += "${aar.name}: missing required 64-bit ABIs $missingAbis (found $foundAbis)"
                }
                logger.lifecycle(
                    "Verified 16 KB (0x4000) ELF alignment for AAR ${aar.name} (${soEntries.size} shared libraries across $foundAbis)"
                )
            }
        }

        if (nativeAarCount == 0) {
            violations += "Resolved zero native AARs containing jni/<abi>/*.so from nativeAlignmentAudit"
        }

        // 2. Inspect assembled release APKs for 100% of packaged lib/<abi>/*.so libraries:
        //    enforce both PT_LOAD 0x4000 ELF alignment and uncompressed (STORED) 0x4000 ZIP offsets.
        val resolvedApks = releaseApkDirs.files
            .sortedBy { it.invariantSeparatorsPath }
            .mapNotNull { dirOrFile -> resolveActiveReleaseApk(dirOrFile, violations) }

        if (resolvedApks.size < 2) {
            violations += "Expected assembled standard and offline release APKs (2 total), found ${resolvedApks.size}: ${resolvedApks.map { it.name }}"
        }

        var totalApkSoCount = 0
        for (apk in resolvedApks) {
            val foundAbis = mutableSetOf<String>()
            val nativeEntries = parseApkNativeLibraryOffsets(apk, violations)
            if (nativeEntries.isEmpty()) {
                violations += "${apk.name}: contains zero packaged native libraries under lib/<abi>/*.so"
                continue
            }

            ZipFile(apk).use { zip ->
                for (nativeEntry in nativeEntries) {
                    totalApkSoCount++
                    val parts = nativeEntry.name.split('/')
                    if (parts.size >= 3) {
                        foundAbis += parts[1]
                    }

                    if (nativeEntry.cdCompressionMethod != ZipEntry.STORED ||
                        nativeEntry.localCompressionMethod != ZipEntry.STORED
                    ) {
                        violations += "${apk.name}!/${nativeEntry.name}: must be stored uncompressed (STORED=0) for 16 KB direct mmap, " +
                            "found cdMethod=${nativeEntry.cdCompressionMethod}, localMethod=${nativeEntry.localCompressionMethod}"
                    }

                    if (nativeEntry.dataOffset <= 0L || nativeEntry.dataOffset % minPageAlignment != 0L) {
                        violations += "${apk.name}!/${nativeEntry.name}: ZIP entry data offset 0x${nativeEntry.dataOffset.toString(16)} " +
                            "(${nativeEntry.dataOffset}) is not 16 KB (0x4000) page-aligned"
                    }

                    val zipEntry = zip.getEntry(nativeEntry.name)
                    if (zipEntry == null) {
                        violations += "${apk.name}!/${nativeEntry.name}: missing from ZipFile index"
                        continue
                    }

                    val elfBytes = zip.getInputStream(zipEntry).use { it.readBytes() }
                    val loadAlignments = inspectElfPtLoadAlignments(
                        artifactName = apk.name,
                        entryName = nativeEntry.name,
                        elfBytes = elfBytes,
                        minAlignment = minPageAlignment,
                        violations = violations,
                    )
                    val formattedAlignments = loadAlignments.joinToString(", ") { "0x${it.toString(16)}" }
                    reportLines += "APK ${apk.name}!/${nativeEntry.name} -> " +
                        "zipOffset=0x${nativeEntry.dataOffset.toString(16)} (method=${nativeEntry.localCompressionMethod}), " +
                        "PT_LOAD alignments: [$formattedAlignments]"
                }
            }

            val missingAbis = requiredAbis - foundAbis
            if (missingAbis.isNotEmpty()) {
                violations += "${apk.name}: missing required 64-bit ABIs $missingAbis (found $foundAbis)"
            }
            logger.lifecycle(
                "Verified 16 KB (0x4000) ELF PT_LOAD + uncompressed ZIP alignment for APK ${apk.name} " +
                    "(${nativeEntries.size} shared libraries across $foundAbis)"
            )
        }

        logger.lifecycle("Total release APK native shared libraries verified for 16 KB ELF + ZIP alignment: $totalApkSoCount")

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(reportLines.joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Android 16 KB (0x4000) ELF PT_LOAD & APK ZIP alignment check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }

    private fun resolveActiveReleaseApk(dirOrFile: File, violations: MutableList<String>): File? {
        if (dirOrFile.isFile && dirOrFile.extension == "apk") {
            return dirOrFile
        }
        if (!dirOrFile.isDirectory) {
            violations += "Release APK output directory does not exist: $dirOrFile"
            return null
        }
        val metadataFile = File(dirOrFile, "output-metadata.json")
        if (metadataFile.isFile) {
            val match = Regex(""""outputFile"\s*:\s*"([^"]+\.apk)"""").find(metadataFile.readText())
            if (match != null) {
                val candidate = File(dirOrFile, match.groupValues[1])
                if (candidate.isFile) {
                    return candidate
                }
            }
        }
        val apks = dirOrFile.listFiles()
            ?.filter { it.isFile && it.extension == "apk" }
            .orEmpty()
        val signed = apks.firstOrNull { !it.name.endsWith("-unsigned.apk") }
        if (signed != null) return signed
        val unsigned = apks.firstOrNull()
        if (unsigned == null) {
            violations += "No .apk artifact found under $dirOrFile"
        }
        return unsigned
    }

    private fun parseApkNativeLibraryOffsets(
        apkFile: File,
        violations: MutableList<String>,
    ): List<ZipNativeEntry> {
        val entries = mutableListOf<ZipNativeEntry>()
        RandomAccessFile(apkFile, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen < 22L) {
                violations += "${apkFile.name}: truncated ZIP file ($fileLen bytes)"
                return emptyList()
            }

            // Locate End of Central Directory (EOCD, 0x06054b50) scanning backward up to 64 KiB + 22 bytes
            val searchSize = minOf(fileLen, 65_557L).toInt()
            val tailBytes = ByteArray(searchSize)
            val tailStart = fileLen - searchSize
            raf.seek(tailStart)
            raf.readFully(tailBytes)
            val tailBuf = ByteBuffer.wrap(tailBytes).order(ByteOrder.LITTLE_ENDIAN)

            var eocdPos = -1
            for (pos in (searchSize - 22) downTo 0) {
                if (tailBuf.getInt(pos) == 0x06054b50) {
                    eocdPos = pos
                    break
                }
            }
            if (eocdPos < 0) {
                violations += "${apkFile.name}: missing ZIP End of Central Directory (EOCD) signature"
                return emptyList()
            }

            val cdEntriesTotal = tailBuf.getShort(eocdPos + 10).toInt() and 0xFFFF
            val cdSize = tailBuf.getInt(eocdPos + 12).toLong() and 0xFFFF_FFFFL
            val cdOffset = tailBuf.getInt(eocdPos + 16).toLong() and 0xFFFF_FFFFL

            if (cdOffset < 0L || cdOffset + cdSize > fileLen) {
                violations += "${apkFile.name}: invalid Central Directory bounds (offset=$cdOffset, size=$cdSize, fileLen=$fileLen)"
                return emptyList()
            }

            val cdBytes = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cdBytes)
            val cdBuf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

            var cursor = 0
            for (idx in 0 until cdEntriesTotal) {
                if (cursor + 46 > cdBytes.size) {
                    violations += "${apkFile.name}: Central Directory truncated at entry $idx"
                    break
                }
                val sig = cdBuf.getInt(cursor)
                if (sig != 0x02014b50) {
                    violations += "${apkFile.name}: invalid Central Directory header signature 0x${sig.toUInt().toString(16)} at entry $idx"
                    break
                }

                val cdMethod = cdBuf.getShort(cursor + 10).toInt() and 0xFFFF
                val compressedSize = cdBuf.getInt(cursor + 20).toLong() and 0xFFFF_FFFFL
                val uncompressedSize = cdBuf.getInt(cursor + 24).toLong() and 0xFFFF_FFFFL
                val nameLen = cdBuf.getShort(cursor + 28).toInt() and 0xFFFF
                val extraLen = cdBuf.getShort(cursor + 30).toInt() and 0xFFFF
                val commentLen = cdBuf.getShort(cursor + 32).toInt() and 0xFFFF
                val localHeaderOffset = cdBuf.getInt(cursor + 42).toLong() and 0xFFFF_FFFFL

                val nameStart = cursor + 46
                if (nameStart + nameLen > cdBytes.size) {
                    violations += "${apkFile.name}: Central Directory entry $idx name exceeds buffer"
                    break
                }
                val entryName = String(cdBytes, nameStart, nameLen, StandardCharsets.UTF_8)
                cursor = nameStart + nameLen + extraLen + commentLen

                if (!entryName.startsWith("lib/") || !entryName.endsWith(".so")) {
                    continue
                }

                if (localHeaderOffset < 0L || localHeaderOffset + 30L > fileLen) {
                    violations += "${apkFile.name}!/${entryName}: invalid local file header offset $localHeaderOffset"
                    continue
                }

                val localHdr = ByteArray(30)
                raf.seek(localHeaderOffset)
                raf.readFully(localHdr)
                val localBuf = ByteBuffer.wrap(localHdr).order(ByteOrder.LITTLE_ENDIAN)
                val localSig = localBuf.getInt(0)
                if (localSig != 0x04034b50) {
                    violations += "${apkFile.name}!/${entryName}: invalid local file header signature 0x${localSig.toUInt().toString(16)}"
                    continue
                }
                val localMethod = localBuf.getShort(8).toInt() and 0xFFFF
                val localNameLen = localBuf.getShort(26).toInt() and 0xFFFF
                val localExtraLen = localBuf.getShort(28).toInt() and 0xFFFF
                val dataOffset = localHeaderOffset + 30L + localNameLen.toLong() + localExtraLen.toLong()

                if (localMethod == ZipEntry.STORED && dataOffset + 4L <= fileLen) {
                    val magic = ByteArray(4)
                    raf.seek(dataOffset)
                    raf.readFully(magic)
                    if (magic[0] != 0x7f.toByte() ||
                        magic[1] != 'E'.code.toByte() ||
                        magic[2] != 'L'.code.toByte() ||
                        magic[3] != 'F'.code.toByte()
                    ) {
                        violations += "${apkFile.name}!/${entryName}: expected ELF header magic at ZIP dataOffset 0x${dataOffset.toString(16)}"
                    }
                }

                entries += ZipNativeEntry(
                    name = entryName,
                    cdCompressionMethod = cdMethod,
                    localCompressionMethod = localMethod,
                    dataOffset = dataOffset,
                    compressedSize = compressedSize,
                    uncompressedSize = uncompressedSize,
                )
            }
        }
        return entries.sortedBy { it.name }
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
    description = "Verifies 16 KB (0x4000) ELF PT_LOAD alignment and uncompressed 16 KB APK ZIP offsets across release APKs and native AARs."
    dependsOn(":app:assembleStandardRelease", ":app:assembleOfflineRelease")
    aarFiles.from(nativeAlignmentAudit)
    releaseApkDirs.from(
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
    description = "Verifies merged offline debug & release manifests contain zero network permissions while standard includes backup network permission."
    dependsOn(
        ":app:processOfflineDebugManifest",
        ":app:processOfflineReleaseManifest",
        ":app:processStandardDebugManifest",
        ":app:processStandardReleaseManifest",
    )

    doLast {
        val mergedRoot = file("app/build/intermediates/merged_manifests")
        val offlineManifests = mergedRoot
            .walkTopDown()
            .filter { it.isFile && it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("/offline") }
            .toList()

        val hasOfflineDebug = offlineManifests.any { it.invariantSeparatorsPath.contains("offlineDebug") }
        val hasOfflineRelease = offlineManifests.any { it.invariantSeparatorsPath.contains("offlineRelease") }
        if (!hasOfflineDebug || !hasOfflineRelease) {
            throw GradleException(
                "Expected both offlineDebug and offlineRelease merged AndroidManifest.xml files under app/build/intermediates/merged_manifests, " +
                    "found: ${offlineManifests.map { it.relativeTo(projectDir) }}"
            )
        }

        offlineManifests.forEach { manifest ->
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

        val standardManifests = mergedRoot
            .walkTopDown()
            .filter { it.isFile && it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("/standard") }
            .toList()

        val hasStandardDebug = standardManifests.any { it.invariantSeparatorsPath.contains("standardDebug") }
        val hasStandardRelease = standardManifests.any { it.invariantSeparatorsPath.contains("standardRelease") }
        if (!hasStandardDebug || !hasStandardRelease) {
            throw GradleException(
                "Expected both standardDebug and standardRelease merged AndroidManifest.xml files under app/build/intermediates/merged_manifests, " +
                    "found: ${standardManifests.map { it.relativeTo(projectDir) }}"
            )
        }

        standardManifests.forEach { manifest ->
            val content = manifest.readText()
            if (!content.contains("android.permission.INTERNET")) {
                throw GradleException(
                    "Standard merged manifest ${manifest.relativeTo(projectDir)} expected android.permission.INTERNET from :feature:backup!"
                )
            }
        }
    }
}

val generateReleaseCycloneDxSbom by tasks.registering {
    group = "verification"
    description = "Generates CycloneDX 1.5 SBOM files for standardRelease and offlineRelease runtime dependency graphs."
    dependsOn(":app:licensee")

    val standardInput = file("app/build/reports/licensee/androidStandardRelease/artifacts.json")
    val offlineInput = file("app/build/reports/licensee/androidOfflineRelease/artifacts.json")
    val standardOutput = file("app/build/reports/sbom/standardRelease.cdx.json")
    val offlineOutput = file("app/build/reports/sbom/offlineRelease.cdx.json")

    inputs.files(standardInput, offlineInput)
    outputs.files(standardOutput, offlineOutput)

    doLast {
        val slurper = JsonSlurper()
        listOf(
            standardInput to standardOutput,
            offlineInput to offlineOutput,
        ).forEach { (inFile, outFile) ->
            if (!inFile.isFile) {
                throw GradleException("Missing Licensee dependency inventory: $inFile")
            }
            @Suppress("UNCHECKED_CAST")
            val artifacts = slurper.parse(inFile) as List<Map<String, Any?>>
            val components = artifacts.map { item ->
                val group = item["groupId"].toString()
                val name = item["artifactId"].toString()
                val version = item["version"].toString()
                mapOf(
                    "type" to "library",
                    "group" to group,
                    "name" to name,
                    "version" to version,
                    "purl" to "pkg:maven/$group/$name@$version",
                )
            }
            val sbom = mapOf(
                "bomFormat" to "CycloneDX",
                "specVersion" to "1.5",
                "version" to 1,
                "components" to components,
            )
            outFile.parentFile.mkdirs()
            outFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(sbom)) + "\n")
            logger.lifecycle("Generated CycloneDX 1.5 SBOM (${components.size} runtime components): ${outFile.relativeTo(projectDir)}")
        }
    }
}

tasks.named("check") {
    dependsOn(
        verifyNative16KbAlignment,
        verifyNetworkIsolation,
        verifyOfflineManifestNoInternet,
        tasks.named("detekt"),
        ":app:licensee",
        generateReleaseCycloneDxSbom,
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
