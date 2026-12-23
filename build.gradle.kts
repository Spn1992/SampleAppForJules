import com.android.SdkConstants
import com.android.Version
import com.android.build.gradle.BasePlugin
import com.google.devtools.ksp.gradle.KSP_COROUTINES_VERSION
import com.google.devtools.ksp.gradle.KSP_KOTLIN_BASE_VERSION
import com.google.devtools.ksp.gradle.KSP_VERSION
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.AttributeCompatibilityRule
import org.gradle.api.attributes.AttributeDisambiguationRule
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.CompatibilityCheckDetails
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.MultipleCandidatesDetails
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.testing.Test
import org.gradle.process.ExecOperations
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Properties
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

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
    alias(libs.plugins.spotless)
    alias(libs.plugins.licensee) apply false
}

spotless {
    kotlin {
        target("**/*.kt")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get())
            .setEditorConfigPath(rootProject.file(".editorconfig"))
    }
    kotlinGradle {
        target("**/*.kts")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get())
            .setEditorConfigPath(rootProject.file(".editorconfig"))
    }
}

detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    baseline = file("$rootDir/config/detekt/baseline.xml")
    source.setFrom(
        fileTree(rootDir) {
            include("**/src/*/kotlin/**/*.kt")
            exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**")
        },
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

subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2",
        )
    }
}

val nativeAlignmentAudit: Configuration =
    configurations.create("nativeAlignmentAudit") {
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

val androidLintVerificationAudit: Configuration =
    configurations.create("androidLintVerificationAudit") {
        isCanBeConsumed = false
        isCanBeResolved = true
        attributes {
            attribute(
                Usage.USAGE_ATTRIBUTE,
                objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
            )
            attribute(
                Category.CATEGORY_ATTRIBUTE,
                objects.named(Category::class.java, Category.LIBRARY),
            )
            attribute(
                Bundling.BUNDLING_ATTRIBUTE,
                objects.named(Bundling::class.java, Bundling.EXTERNAL),
            )
            attribute(
                LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                objects.named(LibraryElements::class.java, LibraryElements.JAR),
            )
            attribute(
                TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
            )
        }
    }

val spotlessKtlintVerificationAudit: Configuration =
    configurations.create("spotlessKtlintVerificationAudit") {
        isCanBeConsumed = false
        isCanBeResolved = true
        attributes {
            attribute(
                Usage.USAGE_ATTRIBUTE,
                objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
            )
            attribute(
                Category.CATEGORY_ATTRIBUTE,
                objects.named(Category::class.java, Category.LIBRARY),
            )
            attribute(
                Bundling.BUNDLING_ATTRIBUTE,
                objects.named(Bundling::class.java, Bundling.EXTERNAL),
            )
            attribute(
                LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                objects.named(LibraryElements::class.java, LibraryElements.JAR),
            )
            attribute(
                TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
            )
        }
    }

val androidAapt2VerificationAudit: Configuration =
    configurations.create("androidAapt2VerificationAudit") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
    }

val kspVerificationAudit: Configuration =
    configurations.create("kspVerificationAudit") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
        attributes {
            attribute(
                Usage.USAGE_ATTRIBUTE,
                objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
            )
            attribute(
                Category.CATEGORY_ATTRIBUTE,
                objects.named(Category::class.java, Category.LIBRARY),
            )
            attribute(
                Bundling.BUNDLING_ATTRIBUTE,
                objects.named(Bundling::class.java, Bundling.EXTERNAL),
            )
            attribute(
                LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                objects.named(LibraryElements::class.java, LibraryElements.JAR),
            )
            attribute(
                TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
            )
        }
    }

val aapt2BuildNumber: String =
    checkNotNull(
        BasePlugin::class.java.classLoader.getResourceAsStream(
            "com/android/build/gradle/internal/res/aapt2_version.properties",
        ),
    ) {
        "Unable to locate AGP aapt2_version.properties on BasePlugin classpath."
    }.use { stream ->
        Properties()
            .apply { load(stream) }
            .getProperty("aapt2Version")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: error("Missing or empty 'aapt2Version' property in AGP aapt2_version.properties.")
    }

val aapt2Classifier: String =
    when (SdkConstants.currentPlatform()) {
        SdkConstants.PLATFORM_LINUX -> "linux"
        SdkConstants.PLATFORM_DARWIN -> "osx"
        SdkConstants.PLATFORM_WINDOWS -> "windows"
        else -> error("Unsupported host platform for aapt2 verification audit: ${SdkConstants.currentPlatform()}")
    }

dependencies {
    androidLintVerificationAudit("com.android.tools.lint:lint-gradle:${Version.ANDROID_TOOLS_BASE_VERSION}")
    spotlessKtlintVerificationAudit("com.pinterest.ktlint:ktlint-cli:${libs.versions.ktlint.get()}")
    androidAapt2VerificationAudit(
        "com.android.tools.build:aapt2:${Version.ANDROID_GRADLE_PLUGIN_VERSION}-$aapt2BuildNumber:$aapt2Classifier",
    )
    kspVerificationAudit("com.google.devtools.ksp:symbol-processing-api:$KSP_VERSION")
    kspVerificationAudit("com.google.devtools.ksp:symbol-processing-common-deps:$KSP_VERSION")
    kspVerificationAudit("com.google.devtools.ksp:symbol-processing-aa-embeddable:$KSP_VERSION")
    kspVerificationAudit("org.jetbrains.kotlin:kotlin-stdlib:$KSP_KOTLIN_BASE_VERSION")
    kspVerificationAudit("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:$KSP_COROUTINES_VERSION")
}

@CacheableTask
abstract class VerifyNative16KbAlignmentTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val aarFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val releaseApkDirs: ConfigurableFileCollection

    @get:Input
    abstract val expectedApkCount: Property<Int>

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
        val resolvedArtifacts =
            aarFiles.files
                .filter { it.isFile && it.extension == "aar" }
                .sortedBy { it.name }

        var nativeAarCount = 0
        for (aar in resolvedArtifacts) {
            ZipFile(aar).use { zip ->
                val soEntries =
                    zip
                        .entries()
                        .asSequence()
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
                    val loadAlignments =
                        inspectElfPtLoadAlignments(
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
                    "Verified 16 KB (0x4000) ELF alignment for AAR ${aar.name} (${soEntries.size} shared libraries across $foundAbis)",
                )
            }
        }

        if (nativeAarCount == 0) {
            violations += "Resolved zero native AARs containing jni/<abi>/*.so from nativeAlignmentAudit"
        }

        // 2. Inspect assembled release APKs for 100% of packaged lib/<abi>/*.so libraries:
        //    enforce both PT_LOAD 0x4000 ELF alignment and uncompressed (STORED) 0x4000 ZIP offsets.
        val resolvedApks =
            releaseApkDirs.files
                .sortedBy { it.invariantSeparatorsPath }
                .mapNotNull { dirOrFile -> resolveActiveReleaseApk(dirOrFile, violations) }

        val minApkCount = expectedApkCount.get()
        if (resolvedApks.size < minApkCount) {
            violations +=
                "Expected at least $minApkCount assembled release APK(s), found ${resolvedApks.size}: ${resolvedApks.map {
                    it.name
                }}"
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
                    val loadAlignments =
                        inspectElfPtLoadAlignments(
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
                    "(${nativeEntries.size} shared libraries across $foundAbis)",
            )
        }

        logger.lifecycle("Total release APK native shared libraries verified for 16 KB ELF + ZIP alignment: $totalApkSoCount")

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(reportLines.joinToString(separator = "\n", postfix = "\n"))

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Android 16 KB (0x4000) ELF PT_LOAD & APK ZIP alignment check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }
    }

    private fun resolveActiveReleaseApk(
        dirOrFile: File,
        violations: MutableList<String>,
    ): File? {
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
        val apks =
            dirOrFile
                .listFiles()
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
                    violations += "${apkFile.name}!/$entryName: invalid local file header offset $localHeaderOffset"
                    continue
                }

                val localHdr = ByteArray(30)
                raf.seek(localHeaderOffset)
                raf.readFully(localHdr)
                val localBuf = ByteBuffer.wrap(localHdr).order(ByteOrder.LITTLE_ENDIAN)
                val localSig = localBuf.getInt(0)
                if (localSig != 0x04034b50) {
                    violations += "${apkFile.name}!/$entryName: invalid local file header signature 0x${localSig.toUInt().toString(16)}"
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
                        violations +=
                            "${apkFile.name}!/$entryName: expected ELF header magic at ZIP dataOffset 0x${dataOffset.toString(16)}"
                    }
                }

                entries +=
                    ZipNativeEntry(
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
        val elfData = elfBytes[5].toInt() and 0xFF // 1 = ELFDATA2LSB, 2 = ELFDATA2MSB
        val byteOrder =
            when (elfData) {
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
                    "(p_vaddr=0x${pVaddr.toString(
                        16,
                    )}, p_offset=0x${pOffset.toString(16)}); expected >= 0x${minAlignment.toString(16)} power-of-two congruent alignment"
            }
        }

        if (alignments.isEmpty()) {
            violations += "$artifactName!/$entryName: no PT_LOAD segments found"
        }
        return alignments
    }
}

val verifyNative16KbAlignment =
    tasks.register<VerifyNative16KbAlignmentTask>("verifyNative16KbAlignment") {
        group = "verification"
        description =
            "Verifies 16 KB (0x4000) ELF PT_LOAD alignment and uncompressed 16 KB APK ZIP offsets across release APKs and native AARs."
        dependsOn(":app:assembleStandardRelease", ":app:assembleOfflineRelease")
        aarFiles.from(nativeAlignmentAudit)
        releaseApkDirs.from(
            file("app/build/outputs/apk/standard/release"),
            file("app/build/outputs/apk/offline/release"),
        )
        expectedApkCount.set(2)
        reportFile.set(layout.buildDirectory.file("reports/native-alignment/16kb-alignment-report.txt"))
    }

val verifyStandardNative16KbAlignment =
    tasks.register<VerifyNative16KbAlignmentTask>("verifyStandardNative16KbAlignment") {
        group = "verification"
        description =
            "Verifies 16 KB (0x4000) ELF PT_LOAD alignment and uncompressed 16 KB APK ZIP offsets across standardRelease APK and native AARs."
        dependsOn(":app:assembleStandardRelease")
        aarFiles.from(nativeAlignmentAudit)
        releaseApkDirs.from(
            file("app/build/outputs/apk/standard/release"),
        )
        expectedApkCount.set(1)
        reportFile.set(layout.buildDirectory.file("reports/native-alignment/standard-16kb-alignment-report.txt"))
    }

val verifyOfflineNative16KbAlignment =
    tasks.register<VerifyNative16KbAlignmentTask>("verifyOfflineNative16KbAlignment") {
        group = "verification"
        description =
            "Verifies 16 KB (0x4000) ELF PT_LOAD alignment and uncompressed 16 KB APK ZIP offsets across offlineRelease APK and native AARs."
        dependsOn(":app:assembleOfflineRelease")
        aarFiles.from(nativeAlignmentAudit)
        releaseApkDirs.from(
            file("app/build/outputs/apk/offline/release"),
        )
        expectedApkCount.set(1)
        reportFile.set(layout.buildDirectory.file("reports/native-alignment/offline-16kb-alignment-report.txt"))
    }

@CacheableTask
abstract class VerifyLoggingGuardrailsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val rawLogCallRegex = Regex("""\bLog\s*\.\s*(?:v|d|i|w|e|wtf|println|getStackTraceString)\s*\(""")
        val printlnCallRegex = Regex("""(?<![.\w])println\s*\(|System\.(?:out|err)\.print(?:ln)?\s*\(|\.printStackTrace\s*\(""")
        val printableCodeInterpRegex = Regex("""\$\{?[^}\n]*\bprintableCode\b""")
        val sensitiveLogArgRegex =
            Regex(
                """(?i)\b(?:[A-Za-z0-9_]*log(?:ger)?|Log|println|print)\s*(?:\.\s*(?:v|d|i|w|e|wtf|info|warn|error|debug|verbose|record\w*))?\s*\([^;{}]{0,400}?(?:\bprintableCode\b|\.\s*body\b|\bsmsBody\b|\bmmsBody\b|\brawBody\b|\bmessageBody\b)""",
            )

        val rootDir = rootDirectory.get().asFile
        val violations = mutableListOf<String>()
        var checkedCount = 0

        sourceFiles.files
            .asSequence()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { sourceFile ->
                val relFromRoot = sourceFile.relativeTo(rootDir).invariantSeparatorsPath
                val srcMarkerIndex = relFromRoot.indexOf("/src/")
                val modulePath =
                    if (srcMarkerIndex > 0) {
                        ":" + relFromRoot.substring(0, srcMarkerIndex).replace('/', ':')
                    } else {
                        ":"
                    }
                val rel =
                    if (srcMarkerIndex >= 0) {
                        relFromRoot.substring(srcMarkerIndex + 1)
                    } else {
                        relFromRoot
                    }
                val isTestSource = rel.startsWith("src/test") || rel.startsWith("src/androidTest")

                if (!isTestSource) {
                    checkedCount++
                    val codeOnly =
                        sourceFile
                            .readText()
                            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                            .lines()
                            .filterNot { it.trimStart().startsWith("//") }
                            .joinToString("\n")

                    if (modulePath != ":core:logging") {
                        if (codeOnly.contains("import android.util.Log") ||
                            codeOnly.contains("android.util.Log.") ||
                            rawLogCallRegex.containsMatchIn(codeOnly)
                        ) {
                            violations += "$modulePath/$rel uses raw android.util.Log outside :core:logging"
                        }
                    }

                    if (printlnCallRegex.containsMatchIn(codeOnly)) {
                        violations += "$modulePath/$rel uses forbidden stdout/stderr println or printStackTrace in production code"
                    }

                    if (printableCodeInterpRegex.containsMatchIn(codeOnly)) {
                        violations += "$modulePath/$rel interpolates RecoveryKey.printableCode into a String"
                    }

                    if (sensitiveLogArgRegex.containsMatchIn(codeOnly)) {
                        violations += "$modulePath/$rel logs sensitive printableCode or message body content"
                    }
                }
            }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Logging & PII guardrail check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            "Verified $checkedCount production Kotlin/Java source files with 0 logging/PII violations.\n",
            StandardCharsets.UTF_8,
        )
    }
}

val verifyLoggingGuardrails =
    tasks.register<VerifyLoggingGuardrailsTask>("verifyLoggingGuardrails") {
        group = "verification"
        description =
            "Verifies production sources do not use raw android.util.Log outside :core:logging, stdout/stderr prints, or sensitive printableCode/body logging."
        sourceFiles.from(
            subprojects.map { sub ->
                sub.fileTree("src") {
                    include("**/*.kt", "**/*.java")
                    exclude("test/**", "test*/**", "androidTest/**", "androidTest*/**")
                }
            },
        )
        rootDirectory.set(layout.projectDirectory)
        reportFile.set(layout.buildDirectory.file("reports/guardrails/logging-guardrails-report.txt"))
    }

val verifyNetworkIsolation =
    tasks.register("verifyNetworkIsolation") {
        group = "verification"
        description =
            "Verifies only :feature:backup (standard flavor) uses HTTP clients, network bytecode APIs, or INTERNET permission, zero banned SDKs exist, and logging guardrails hold."
        dependsOn(
            "verifyResolvedDependencies",
            "verifyBytecodeIsolation",
            "verifyManifestPermissionsAndIsolation",
            verifyLoggingGuardrails,
        )
    }

val verifyOfflineManifestNoInternet =
    tasks.register("verifyOfflineManifestNoInternet") {
        group = "verification"
        description = "Delegates to verifyManifestPermissionsAndIsolation to validate all four :app merged manifests via XML DOM."
        dependsOn("verifyManifestPermissionsAndIsolation")
    }

@CacheableTask
abstract class GenerateReleaseCycloneDxSbomTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standardLicenseeReport: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val offlineLicenseeReport: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val verificationMetadataFile: RegularFileProperty

    @get:Input
    abstract val appName: Property<String>

    @get:Input
    abstract val applicationId: Property<String>

    @get:Input
    abstract val companyName: Property<String>

    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val versionCode: Property<String>

    @get:Input
    @get:Optional
    abstract val sourceDateEpoch: Property<String>

    @get:OutputFile
    abstract val standardSbomOutput: RegularFileProperty

    @get:OutputFile
    abstract val offlineSbomOutput: RegularFileProperty

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    private fun parseVerificationSha256Hashes(metadataXml: File): Map<String, String> {
        if (!metadataXml.isFile) {
            throw GradleException("Missing Gradle verification metadata file: $metadataXml")
        }
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
        val document = factory.newDocumentBuilder().parse(metadataXml)
        val components = document.getElementsByTagName("component")
        val hashes = linkedMapOf<String, String>()
        val sha256Regex = Regex("^[0-9a-fA-F]{64}$")

        for (i in 0 until components.length) {
            val componentEl = components.item(i) as? Element ?: continue
            val group = componentEl.getAttribute("group").trim()
            val name = componentEl.getAttribute("name").trim()
            val version = componentEl.getAttribute("version").trim()
            if (group.isEmpty() || name.isEmpty() || version.isEmpty()) continue

            val preferredAar = "$name-$version.aar"
            val preferredJar = "$name-$version.jar"
            var preferredHash: String? = null
            var fallbackHash: String? = null

            val artifacts = componentEl.getElementsByTagName("artifact")
            for (j in 0 until artifacts.length) {
                val artifactEl = artifacts.item(j) as? Element ?: continue
                val artifactName = artifactEl.getAttribute("name").trim()
                val isBinary =
                    (artifactName.endsWith(".aar") || artifactName.endsWith(".jar")) &&
                        !artifactName.endsWith("-sources.jar") &&
                        !artifactName.endsWith("-javadoc.jar")
                if (!isBinary) continue

                val shaNodes = artifactEl.getElementsByTagName("sha256")
                val digest =
                    (0 until shaNodes.length)
                        .asSequence()
                        .mapNotNull { (shaNodes.item(it) as? Element)?.getAttribute("value")?.trim() }
                        .firstOrNull { sha256Regex.matches(it) }
                        ?.lowercase()
                        ?: continue

                if (artifactName == preferredAar || artifactName == preferredJar) {
                    preferredHash = digest
                    break
                } else if (fallbackHash == null) {
                    fallbackHash = digest
                }
            }

            val resolvedHash = preferredHash ?: fallbackHash
            if (resolvedHash != null) {
                hashes["$group:$name:$version"] = resolvedHash
            }
        }
        return hashes
    }

    private fun buildLicenses(item: Map<String, Any?>): List<Map<String, Any>> {
        val licenses = mutableListOf<Map<String, Any>>()

        @Suppress("UNCHECKED_CAST")
        val spdxLicenses = item["spdxLicenses"] as? List<Map<String, Any?>> ?: emptyList()
        spdxLicenses.forEach { entry ->
            val identifier = entry["identifier"]?.toString()?.trim().orEmpty()
            val url = entry["url"]?.toString()?.trim().orEmpty()
            if (identifier.isNotEmpty()) {
                val licenseObj = linkedMapOf<String, Any>("id" to identifier)
                if (url.isNotEmpty()) {
                    licenseObj["url"] = url
                }
                licenses += mapOf("license" to licenseObj)
            }
        }

        @Suppress("UNCHECKED_CAST")
        val unknownLicenses = item["unknownLicenses"] as? List<Map<String, Any?>> ?: emptyList()
        unknownLicenses.forEach { entry ->
            val rawName = entry["name"]?.toString()?.trim().orEmpty()
            val url = entry["url"]?.toString()?.trim().orEmpty()
            val resolvedName = rawName.ifEmpty { url }
            if (resolvedName.isNotEmpty()) {
                val licenseObj = linkedMapOf<String, Any>("name" to resolvedName)
                if (url.isNotEmpty()) {
                    licenseObj["url"] = url
                }
                licenses += mapOf("license" to licenseObj)
            }
        }

        return licenses
    }

    private fun resolveTimestamp(): String {
        val rawEpoch = sourceDateEpoch.orNull?.trim()
        val instant =
            if (!rawEpoch.isNullOrEmpty()) {
                val epochSeconds =
                    rawEpoch.toLongOrNull()
                        ?: throw GradleException("Invalid SOURCE_DATE_EPOCH value '$rawEpoch': expected integer Unix seconds")
                Instant.ofEpochSecond(epochSeconds)
            } else {
                Instant.now().truncatedTo(ChronoUnit.SECONDS)
            }
        return instant.toString()
    }

    @TaskAction
    fun generate() {
        val rootDir = rootDirectory.get().asFile
        val baseAppName = appName.get()
        val baseApplicationId = applicationId.get()
        val vendorName = companyName.get()
        val appVersionName = versionName.get()
        val appVersionCode = versionCode.get()
        val timestamp = resolveTimestamp()
        val sha256Hashes = parseVerificationSha256Hashes(verificationMetadataFile.get().asFile)
        val slurper = JsonSlurper()

        data class FlavorSbomSpec(
            val inputFile: File,
            val outputFile: File,
            val flavorApplicationId: String,
            val flavorAppName: String,
        )

        listOf(
            FlavorSbomSpec(
                inputFile = standardLicenseeReport.get().asFile,
                outputFile = standardSbomOutput.get().asFile,
                flavorApplicationId = baseApplicationId,
                flavorAppName = baseAppName,
            ),
            FlavorSbomSpec(
                inputFile = offlineLicenseeReport.get().asFile,
                outputFile = offlineSbomOutput.get().asFile,
                flavorApplicationId = "$baseApplicationId.offline",
                flavorAppName = "$baseAppName (Offline)",
            ),
        ).forEach { spec ->
            val inFile = spec.inputFile
            val outFile = spec.outputFile
            if (!inFile.isFile) {
                throw GradleException("Missing Licensee dependency inventory: $inFile")
            }
            @Suppress("UNCHECKED_CAST")
            val artifacts = slurper.parse(inFile) as List<Map<String, Any?>>
            val components =
                artifacts.map { item ->
                    val group = item["groupId"].toString()
                    val name = item["artifactId"].toString()
                    val version = item["version"].toString()
                    val component =
                        linkedMapOf<String, Any>(
                            "type" to "library",
                            "group" to group,
                            "name" to name,
                            "version" to version,
                            "purl" to "pkg:maven/$group/$name@$version",
                        )
                    val licenses = buildLicenses(item)
                    if (licenses.isNotEmpty()) {
                        component["licenses"] = licenses
                    }
                    val sha256 = sha256Hashes["$group:$name:$version"]
                    if (sha256 != null) {
                        component["hashes"] = listOf(mapOf("alg" to "SHA-256", "content" to sha256))
                    }
                    component
                }

            val serialSeed =
                buildString {
                    append("cyclonedx:1.5:")
                    append(spec.flavorApplicationId)
                    append(':')
                    append(appVersionName)
                    append('+')
                    append(appVersionCode)
                    components.forEach { comp ->
                        append('|')
                        append(comp["purl"])
                        append(':')
                        append(comp["hashes"] ?: "")
                    }
                }
            val serialNumber = "urn:uuid:${UUID.nameUUIDFromBytes(serialSeed.toByteArray(StandardCharsets.UTF_8))}"

            val metadata =
                linkedMapOf<String, Any>(
                    "timestamp" to timestamp,
                    "tools" to
                        listOf(
                            linkedMapOf(
                                "vendor" to vendorName,
                                "name" to "GenerateReleaseCycloneDxSbomTask",
                                "version" to appVersionName,
                            ),
                        ),
                    "component" to
                        linkedMapOf(
                            "type" to "application",
                            "group" to spec.flavorApplicationId,
                            "name" to spec.flavorAppName,
                            "version" to "$appVersionName+$appVersionCode",
                            "purl" to "pkg:generic/${spec.flavorApplicationId}@$appVersionName",
                        ),
                )

            val sbom =
                linkedMapOf<String, Any>(
                    "bomFormat" to "CycloneDX",
                    "specVersion" to "1.5",
                    "serialNumber" to serialNumber,
                    "version" to 1,
                    "metadata" to metadata,
                    "components" to components,
                )
            outFile.parentFile.mkdirs()
            outFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(sbom)) + "\n")
            logger.lifecycle("Generated CycloneDX 1.5 SBOM (${components.size} runtime components): ${outFile.relativeTo(rootDir)}")
        }
    }
}

val generateReleaseCycloneDxSbom =
    tasks.register<GenerateReleaseCycloneDxSbomTask>("generateReleaseCycloneDxSbom") {
        group = "verification"
        description = "Generates CycloneDX 1.5 SBOM files for standardRelease and offlineRelease runtime dependency graphs."
        dependsOn(":app:licensee")
        standardLicenseeReport.set(layout.projectDirectory.file("app/build/reports/licensee/androidStandardRelease/artifacts.json"))
        offlineLicenseeReport.set(layout.projectDirectory.file("app/build/reports/licensee/androidOfflineRelease/artifacts.json"))
        verificationMetadataFile.set(layout.projectDirectory.file("gradle/verification-metadata.xml"))
        appName.set(providers.gradleProperty("appName"))
        applicationId.set(providers.gradleProperty("applicationId"))
        companyName.set(providers.gradleProperty("companyName"))
        versionName.set(providers.gradleProperty("versionName"))
        versionCode.set(providers.gradleProperty("versionCode"))
        sourceDateEpoch.set(providers.environmentVariable("SOURCE_DATE_EPOCH"))
        standardSbomOutput.set(layout.projectDirectory.file("app/build/reports/sbom/standardRelease.cdx.json"))
        offlineSbomOutput.set(layout.projectDirectory.file("app/build/reports/sbom/offlineRelease.cdx.json"))
        rootDirectory.set(layout.projectDirectory)
    }

@CacheableTask
abstract class VerifyArchitectureBoundariesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val subprojectSourceDirs: ConfigurableFileCollection

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val schemaDirectory: DirectoryProperty

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val rootDir = rootDirectory.get().asFile
        val violations = mutableListOf<String>()
        val databaseDeclarations = mutableListOf<String>()
        val forbiddenLegacySymbols =
            listOf(
                "SmsAppDatabase",
                "SqlCipherKeyManager",
                "PassbookEntryEntity",
                "PassbookExtractor",
                "RedactingPrivacySafeLogger",
                "RupeeVaultTheme",
                "PrivateSmsTheme",
                "PassbookColors",
            )
        val databaseAnnotationRegex = Regex("""@Database\s*\(""")
        val databaseVersionRegex = Regex("""\bversion\s*=\s*(\d+)\b""")
        val exportSchemaFalseRegex = Regex("""exportSchema\s*=\s*false""")
        val destructiveMigrationRegex = Regex("""fallbackToDestructiveMigration\w*\s*\(""")
        val rawSharedPrefsEditRegex = Regex("""(?:\?\.|\.)edit\s*\(\s*\)""")
        val rawSharedPrefsEditAllowlist =
            setOf(
                ":core:telephony/src/main/kotlin/com/mysmsapp/privatesms/core/telephony/TelephonyDataErasureCleaner.kt",
                ":feature:backup/src/main/kotlin/com/mysmsapp/privatesms/feature/backup/BackupExternalPreferencesContributor.kt",
            )
        val rawUriParseRegex = Regex("""\bUri\s*\.\s*parse\s*\(""")
        val standardCharsetsRegex =
            Regex("""(?:import\s+java\.nio\.charset\.StandardCharsets\b|\bStandardCharsets\s*\.)""")
        var declaredDatabaseVersion: Int? = null
        var checkedFiles = 0

        fun extractDatabaseAnnotationVersion(sourceText: String): Int? {
            val match = databaseAnnotationRegex.find(sourceText) ?: return null
            val openParenIdx = match.range.last
            var depth = 0
            var closeParenIdx = -1
            for (idx in openParenIdx until sourceText.length) {
                when (sourceText[idx]) {
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) {
                            closeParenIdx = idx
                            break
                        }
                    }
                }
            }
            if (closeParenIdx <= openParenIdx) return null
            val annotationBody = sourceText.substring(openParenIdx + 1, closeParenIdx)
            val versionMatch = databaseVersionRegex.find(annotationBody) ?: return null
            return versionMatch.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        }

        subprojectSourceDirs.files
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { srcRoot ->
                if (srcRoot.exists()) {
                    val subProjectDir = srcRoot.parentFile
                    val modulePath = ":" + subProjectDir.relativeTo(rootDir).invariantSeparatorsPath.replace('/', ':')
                    srcRoot
                        .walkTopDown()
                        .sortedBy { it.invariantSeparatorsPath }
                        .forEach { entry ->
                            val rel = entry.relativeTo(subProjectDir).invariantSeparatorsPath
                            if (entry.isDirectory && entry.name == "rupeevault") {
                                violations += "$modulePath/$rel: forbidden legacy 'rupeevault' source directory"
                            }
                            if (entry.isFile && (entry.extension == "kt" || entry.extension == "java")) {
                                checkedFiles++
                                val isTestSource = rel.startsWith("src/test") || rel.startsWith("src/androidTest")
                                val text = entry.readText()

                                if (text.contains("com.rupeevault")) {
                                    violations += "$modulePath/$rel: contains forbidden 'com.rupeevault' reference"
                                }

                                if (!isTestSource) {
                                    if (databaseAnnotationRegex.containsMatchIn(text)) {
                                        databaseDeclarations += "$modulePath/$rel"
                                        if (modulePath != ":core:database" || !text.contains("class PrivateSmsDatabase")) {
                                            violations += "$modulePath/$rel: @Database must only be PrivateSmsDatabase in :core:database"
                                        } else {
                                            declaredDatabaseVersion = extractDatabaseAnnotationVersion(text)
                                        }
                                    }
                                    if (exportSchemaFalseRegex.containsMatchIn(text)) {
                                        violations += "$modulePath/$rel: exportSchema = false is forbidden"
                                    }
                                    if (destructiveMigrationRegex.containsMatchIn(text)) {
                                        violations += "$modulePath/$rel: fallbackToDestructiveMigration is strictly forbidden"
                                    }
                                    forbiddenLegacySymbols.forEach { symbol ->
                                        if (text.contains(symbol)) {
                                            violations += "$modulePath/$rel: references retired legacy symbol '$symbol'"
                                        }
                                    }
                                    val qualifiedRelPath = "$modulePath/$rel"
                                    if (
                                        rel.startsWith("src/main/kotlin/") &&
                                        entry.extension == "kt" &&
                                        qualifiedRelPath !in rawSharedPrefsEditAllowlist &&
                                        rawSharedPrefsEditRegex.containsMatchIn(text)
                                    ) {
                                        violations +=
                                            "$qualifiedRelPath: raw SharedPreferences.edit() is forbidden; use androidx.core.content.edit { ... } or edit(commit = true) { ... }"
                                    }
                                    if (
                                        rel.startsWith("src/main/kotlin/") &&
                                        entry.extension == "kt" &&
                                        rawUriParseRegex.containsMatchIn(text)
                                    ) {
                                        violations +=
                                            "$qualifiedRelPath: Uri.parse(...) is forbidden; use String.toUri() from androidx.core.net.toUri"
                                    }
                                    if (
                                        entry.extension == "kt" &&
                                        standardCharsetsRegex.containsMatchIn(text)
                                    ) {
                                        violations +=
                                            "$qualifiedRelPath: java.nio.charset.StandardCharsets is forbidden in production Kotlin sources; use auto-imported Kotlin Charsets (e.g. Charsets.UTF_8)"
                                    }
                                }
                            }
                        }
                }
            }

        if (databaseDeclarations.size != 1) {
            violations +=
                "Expected exactly 1 Room @Database declaration across all modules, found ${databaseDeclarations.size}: $databaseDeclarations"
        }

        val schemaDir = schemaDirectory.get().asFile
        val expectedVersion = declaredDatabaseVersion
        if (expectedVersion == null) {
            violations +=
                "Unable to parse positive integer Room @Database(version = <N>) literal from PrivateSmsDatabase."
        } else {
            for (schemaVersion in 1..expectedVersion) {
                val schemaFileName = "$schemaVersion.json"
                val schemaFile = schemaDir.resolve(schemaFileName)
                if (!schemaFile.isFile || schemaFile.length() == 0L) {
                    violations +=
                        "Missing or empty exported Room schema file: ${schemaDir.relativeTo(rootDir)}/$schemaFileName"
                }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Architecture boundary verification failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            "Verified $checkedFiles Kotlin/Java source files and Room schemas 1.json..$expectedVersion.json with 0 architecture boundary violations.\n",
            StandardCharsets.UTF_8,
        )
    }
}

val verifyArchitectureBoundaries =
    tasks.register<VerifyArchitectureBoundariesTask>("verifyArchitectureBoundaries") {
        group = "verification"
        description =
            "Verifies single namespace (com.mysmsapp.privatesms), single Room @Database (PrivateSmsDatabase), exportSchema=true, no destructive migrations, consolidated theme/logger boundaries, SharedPreferences KTX edit usage, androidx.core.net.toUri usage, and Kotlin Charsets usage."
        subprojectSourceDirs.from(subprojects.map { it.file("src") }.filter { it.exists() })
        schemaDirectory.set(layout.projectDirectory.dir("core/database/schemas/com.mysmsapp.privatesms.core.database.PrivateSmsDatabase"))
        rootDirectory.set(layout.projectDirectory)
        reportFile.set(layout.buildDirectory.file("reports/guardrails/architecture-boundaries-report.txt"))
        dependsOn("verifyAccessibleActionSnackbars")
    }

abstract class InstallGitHooksTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val preCommitHookFile: RegularFileProperty

    @get:Internal
    abstract val repoRootDirectory: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun install() {
        val repoRoot = repoRootDirectory.get().asFile
        val preCommitHook = preCommitHookFile.get().asFile
        val relativeHookPath = preCommitHook.relativeTo(repoRoot)

        if (!preCommitHook.isFile) {
            throw GradleException("Missing pre-commit hook script: $relativeHookPath")
        }

        if (!preCommitHook.canExecute() && !preCommitHook.setExecutable(true, false)) {
            throw GradleException("Failed to set executable permissions on $relativeHookPath")
        }

        if (!preCommitHook.canExecute()) {
            throw GradleException("$relativeHookPath is not executable")
        }

        val outputStream = ByteArrayOutputStream()
        val execResult =
            execOperations.exec {
                workingDir = repoRoot
                commandLine("git", "config", "core.hooksPath", ".githooks")
                isIgnoreExitValue = true
                standardOutput = outputStream
                errorOutput = outputStream
            }
        val output = outputStream.toString(StandardCharsets.UTF_8).trim()
        if (execResult.exitValue != 0) {
            throw GradleException(
                "Failed to configure git core.hooksPath to .githooks (exit ${execResult.exitValue})" +
                    if (output.isNotEmpty()) ": $output" else "",
            )
        }

        logger.lifecycle(
            "Installed Git hooks: git config core.hooksPath=.githooks ($relativeHookPath is executable)",
        )
    }
}

val installGitHooks =
    tasks.register<InstallGitHooksTask>("installGitHooks") {
        group = "setup"
        description = "Configures local Git core.hooksPath to .githooks and verifies .githooks/pre-commit is executable."
        preCommitHookFile.set(layout.projectDirectory.file(".githooks/pre-commit"))
        repoRootDirectory.set(layout.projectDirectory)
    }

abstract class ResolveVerificationDependenciesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val resolvedArtifacts: ConfigurableFileCollection

    @get:Input
    abstract val resolvedConfigurationNames: ListProperty<String>

    @get:Input
    abstract val projectPathLabel: Property<String>

    @TaskAction
    fun resolve() {
        val artifactCount = resolvedArtifacts.files.size
        val configCount = resolvedConfigurationNames.get().size
        logger.lifecycle(
            "Resolved $artifactCount external dependency artifact file(s) across $configCount configuration(s) in ${projectPathLabel.get()}.",
        )
    }
}

allprojects {
    tasks.register<ResolveVerificationDependenciesTask>("resolveVerificationDependencies") {
        group = "verification"
        description =
            "Resolves all resolvable external dependency configurations for dependency verification metadata capture and strict checks."
        projectPathLabel.set(project.path)

        val resolvableConfigs =
            configurations
                .filter { cfg ->
                    cfg.isCanBeResolved &&
                        !cfg.name.endsWith("DependenciesMetadata") &&
                        !cfg.name.startsWith("hiltCompileOnly")
                }.sortedBy { it.name }

        resolvedConfigurationNames.set(resolvableConfigs.map { it.name })
        resolvableConfigs.forEach { cfg ->
            resolvedArtifacts.from(
                cfg.incoming
                    .artifactView {
                        componentFilter { it is ModuleComponentIdentifier }
                    }.files,
            )
        }
    }
}

tasks.named("resolveVerificationDependencies") {
    dependsOn(subprojects.map { "${it.path}:resolveVerificationDependencies" })
    dependsOn(gradle.includedBuild("build-logic").task(":convention:resolveVerificationDependencies"))
}

tasks.named("check") {
    dependsOn(
        verifyNative16KbAlignment,
        "verifyResolvedDependencies",
        "verifyBytecodeIsolation",
        "verifyManifestPermissionsAndIsolation",
        verifyNetworkIsolation,
        verifyOfflineManifestNoInternet,
        verifyArchitectureBoundaries,
        "verifyDetektBaseline",
        "verifyAccessibleActionSnackbars",
        tasks.named("detekt"),
        tasks.named("spotlessCheck"),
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
