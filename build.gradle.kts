import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import java.io.File
import java.io.RandomAccessFile
import org.gradle.api.tasks.testing.Test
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
import org.gradle.api.tasks.CacheableTask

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

subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin" && requested.name.startsWith("kotlin-stdlib")) {
                useVersion(libs.versions.kotlin.get())
                because("Align transitive kotlin-stdlib (e.g. from sqlcipher-android 4.21.0) with project Kotlin toolchain")
            }
            if (requested.group == "androidx.sqlite") {
                useVersion(libs.versions.sqlite.get())
                because("Align transitive androidx.sqlite with Room 2.7.1 and Kotlin 2.1.20")
            }
        }
    }

    tasks.withType<Test>().configureEach {
        jvmArgs(
            "--add-opens=java.base/java.io=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED",
            "--add-opens=java.base/java.util=ALL-UNNAMED"
        )
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2/"
        )
        System.getProperty("captureScreenshotPath")?.let { path ->
            systemProperty("captureScreenshotPath", path)
        }
    }
}

// ============================================================================
// Architectural Guardrail 1: HTTP Client & Legacy MMS Network Isolation Gate
// Fails the build if ANY module outside :feature:backup introduces an HTTP
// client dependency or legacy network/service class (Spec 5.2 & Task Sec 4/5).
// ============================================================================
val forbiddenHttpDependencyPrefixes = listOf(
    "com.squareup.okhttp",
    "com.squareup.okhttp3",
    "com.squareup.retrofit2",
    "io.ktor:ktor-client",
    "org.apache.httpcomponents",
    "commons-httpclient",
    "com.android.volley",
    "org.chromium.net:cronet",
    "com.klinkerapps:android-smsmms",
    "org.fossify:mmslib",
    "com.github.FossifyOrg:mmslib",
    "com.github.moezbhatti"
)

val forbiddenSourceTokensOutsideBackup = listOf(
    "okhttp3.",
    "com.squareup.okhttp",
    "retrofit2.",
    "io.ktor.client.",
    "org.apache.http.",
    "java.net.HttpURLConnection",
    "javax.net.ssl.HttpsURLConnection",
    "android.net.http.HttpResponseCache",
    "com.android.volley.",
    "org.chromium.net.CronetEngine",
    "MmsHttpClient",
    "MmsNetworkManager",
    "HttpUtils",
    "TransactionService"
)

tasks.register("verifyHttpClientIsolation") {
    group = "verification"
    description = "Fails if any module outside :feature:backup depends on or references HTTP clients or legacy MMS network classes."

    doLast {
        val violations = mutableListOf<String>()

        subprojects
            .filter { it.path != ":feature:backup" && it.path != ":lint-checks" }
            .forEach { proj ->
                // 1. Inspect declared & resolved non-test configurations
                proj.configurations
                    .filter { cfg ->
                        val lower = cfg.name.lowercase()
                        !lower.contains("test") &&
                            !lower.contains("lint") &&
                            !lower.contains("ksp") &&
                            !lower.contains("kotlincompiler")
                    }
                    .forEach { cfg ->
                        cfg.allDependencies.forEach { dep ->
                            val coord = "${dep.group ?: ""}:${dep.name}"
                            if (forbiddenHttpDependencyPrefixes.any { coord.startsWith(it, ignoreCase = true) }) {
                                violations += "Module ${proj.path} configuration '${cfg.name}' declares forbidden HTTP/MMS dependency: $coord"
                            }
                        }
                    }

                // 2. Inspect main/flavor production source files
                val srcRoot = proj.file("src")
                if (srcRoot.exists()) {
                    srcRoot.walkTopDown()
                        .filter { f ->
                            f.isFile &&
                                (f.extension == "kt" || f.extension == "java" || f.extension == "kts") &&
                                !f.invariantSeparatorsPath.contains("/src/test/") &&
                                !f.invariantSeparatorsPath.contains("/src/androidTest/")
                        }
                        .forEach { srcFile ->
                            val lines = srcFile.readLines()
                            lines.forEachIndexed { idx, rawLine ->
                                val trimmed = rawLine.trim()
                                if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && !trimmed.startsWith("/*")) {
                                    forbiddenSourceTokensOutsideBackup.forEach { token ->
                                        if (trimmed.contains(token)) {
                                            violations += "${proj.path}: ${srcFile.relativeTo(rootDir)}:${idx + 1} contains forbidden HTTP/legacy symbol '$token'"
                                        }
                                    }
                                }
                            }
                        }
                }

                // 3. Ensure build.gradle.kts does not enable org.apache.http.legacy
                val gradleFile = proj.file("build.gradle.kts")
                if (gradleFile.exists()) {
                    val content = gradleFile.readText()
                    if (content.contains("useLibrary(\"org.apache.http.legacy\")") ||
                        content.contains("useLibrary('org.apache.http.legacy')")
                    ) {
                        violations += "${proj.path}: build.gradle.kts enables forbidden legacy library org.apache.http.legacy"
                    }
                }
            }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "HTTP client isolation check failed (${violations.size} violation(s)):\n" +
                    violations.joinToString("\n") { "  - $it" }
            )
        }
        println("verifyHttpClientIsolation PASSED: zero HTTP client or legacy MMS network classes outside :feature:backup.")
    }
}

// ============================================================================
// Architectural Guardrail 2: Open-Source License & Attribution Gate
// Confirms Apache-2.0 AOSP attribution in NOTICE and docs/DEPENDENCIES.md,
// and rejects GPL-3.0, AGPL, LGPL, or unknown/unlicensed packages.
// ============================================================================
val approvedDependencyGroups = mapOf(
    "androidx." to "Apache-2.0",
    "com.google.android." to "Apache-2.0",
    "com.google.dagger" to "Apache-2.0",
    "com.google.testing.platform" to "Apache-2.0",
    "com.google.devtools.ksp" to "Apache-2.0",
    "com.android.tools." to "Apache-2.0",
    "org.jetbrains.kotlin" to "Apache-2.0",
    "org.jetbrains.kotlinx" to "Apache-2.0",
    "com.google.crypto.tink" to "Apache-2.0",
    "com.google.ai.edge.litert" to "Apache-2.0",
    "com.lambdapioneer.argon2kt" to "MIT",
    "org.bouncycastle" to "MIT",
    "net.zetetic:sqlcipher-android" to "BSD-3-Clause",
    "org.junit" to "EPL-2.0",
    "junit:junit" to "EPL-1.0",
    "org.robolectric" to "MIT",
    "org.json" to "JSON",
    "io.github.takahirom.roborazzi" to "Apache-2.0",
    "io.mockk" to "Apache-2.0",
    "app.cash.turbine" to "Apache-2.0",
    "javax.inject" to "Apache-2.0",
    "com.squareup.okhttp3" to "Apache-2.0"
)

val prohibitedPackagesAndLicenses = listOf(
    "GPL-3.0",
    "GPLv3",
    "GNU General Public License",
    "AGPL-3.0",
    "FossifyOrg/mmslib",
    "org.fossify",
    "com.moez.QKSMS",
    "moezbhatti/qksms",
    "com.klinkerapps"
)

tasks.register("verifyLicenseCompliance") {
    group = "verification"
    description = "Verifies Apache-2.0 AOSP attribution in NOTICE and docs/DEPENDENCIES.md and rejects GPL-3.0 or unknown licenses."

    doLast {
        val violations = mutableListOf<String>()

        val noticeFile = rootProject.file("NOTICE")
        if (!noticeFile.exists()) {
            violations += "Missing root NOTICE file required for Apache-2.0 AOSP PDU attribution."
        } else {
            val noticeText = noticeFile.readText()
            if (!noticeText.contains("The Android Open Source Project")) {
                violations += "NOTICE must attribute The Android Open Source Project."
            }
            if (!noticeText.contains("Apache License, Version 2.0")) {
                violations += "NOTICE must include Apache License, Version 2.0 attribution."
            }
            if (!noticeText.contains("packages/apps/Messaging")) {
                violations += "NOTICE must identify AOSP packages/apps/Messaging PDU source."
            }
        }

        val depsDoc = rootProject.file("docs/DEPENDENCIES.md")
        if (!depsDoc.exists()) {
            violations += "Missing docs/DEPENDENCIES.md."
        } else {
            val depsText = depsDoc.readText()
            if (!depsText.contains("Apache-2.0") || !depsText.contains("packages/apps/Messaging")) {
                violations += "docs/DEPENDENCIES.md must record the Apache-2.0 AOSP Messaging PDU package attribution."
            }
        }

        // Scan all subprojects' external module dependencies against the approved license allowlist
        subprojects.forEach { proj ->
            proj.configurations.forEach { cfg ->
                cfg.allDependencies
                    .filter { it !is ProjectDependency && it.group != null }
                    .forEach { dep ->
                        val coord = "${dep.group}:${dep.name}"
                        if (prohibitedPackagesAndLicenses.any { coord.contains(it, ignoreCase = true) }) {
                            violations += "${proj.path} (${cfg.name}) uses prohibited dependency: $coord"
                        }
                        val isApproved = approvedDependencyGroups.keys.any { prefix ->
                            coord.startsWith(prefix)
                        }
                        if (!isApproved) {
                            violations += "${proj.path} (${cfg.name}) uses dependency with unverified/unknown license: $coord"
                        }
                    }
            }

            // Scan source headers for accidental GPL copy
            val srcDir = proj.file("src")
            if (srcDir.exists()) {
                srcDir.walkTopDown()
                    .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                    .forEach { f ->
                        val head = f.useLines { seq -> seq.take(30).joinToString("\n") }
                        if (head.contains("GNU General Public License", ignoreCase = true) ||
                            head.contains("GPL-3.0", ignoreCase = true)
                        ) {
                            violations += "Prohibited GPL header found in ${f.relativeTo(rootDir)}"
                        }
                    }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "License compliance verification failed (${violations.size} violation(s)):\n" +
                    violations.joinToString("\n") { "  - $it" }
            )
        }
        println("verifyLicenseCompliance PASSED: Apache-2.0 AOSP NOTICE verified; zero GPL-3.0 or unknown licenses.")
    }
}

tasks.register("verifyPermissionsDoc") {
    group = "verification"
    description = "Verifies docs/PERMISSIONS.md omits CHANGE_NETWORK_STATE and FOREGROUND_SERVICE and keeps offline flavor free of INTERNET."

    doLast {
        val permDoc = rootProject.file("docs/PERMISSIONS.md")
        if (!permDoc.exists()) {
            throw GradleException("Missing docs/PERMISSIONS.md")
        }
        val lines = permDoc.readLines()
        // Ensure CHANGE_NETWORK_STATE and FOREGROUND_SERVICE are never listed as allowed permissions
        val tableRows = lines.filter { it.trim().startsWith("|") && !it.contains("Excluded") && !it.contains("Prohibited") }
        tableRows.forEach { row ->
            if (row.contains("CHANGE_NETWORK_STATE") || row.contains("FOREGROUND_SERVICE")) {
                throw GradleException("docs/PERMISSIONS.md must not add CHANGE_NETWORK_STATE or FOREGROUND_SERVICE: $row")
            }
        }
        println("verifyPermissionsDoc PASSED.")
    }
}

tasks.register("checkArchitectureGates") {
    group = "verification"
    description = "Runs HTTP isolation, license compliance, permissions doc, and 16 KB ELF alignment gates."
    dependsOn("verifyHttpClientIsolation", "verifyLicenseCompliance", "verifyPermissionsDoc", "verifyNative16KbAlignment")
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

@CacheableTask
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

val verifyLoggingGuardrails by tasks.registering {
    group = "verification"
    description = "Verifies production sources do not use raw android.util.Log outside :core:logging, stdout/stderr prints, or sensitive printableCode/body logging."

    doLast {
        val rawLogCallRegex = Regex("""\bLog\s*\.\s*(?:v|d|i|w|e|wtf|println|getStackTraceString)\s*\(""")
        val printlnCallRegex = Regex("""(?<![.\w])println\s*\(|System\.(?:out|err)\.print(?:ln)?\s*\(|\.printStackTrace\s*\(""")
        val printableCodeInterpRegex = Regex("""\$\{?[^}\n]*\bprintableCode\b""")
        val sensitiveLogArgRegex = Regex(
            """(?i)\b(?:[A-Za-z0-9_]*log(?:ger)?|Log|println|print)\s*(?:\.\s*(?:v|d|i|w|e|wtf|info|warn|error|debug|verbose|record\w*))?\s*\([^;{}]{0,400}?(?:\bprintableCode\b|\.\s*body\b|\bsmsBody\b|\bmmsBody\b|\brawBody\b|\bmessageBody\b)"""
        )

        val violations = mutableListOf<String>()

        subprojects.forEach { sub ->
            val srcRoot = sub.file("src")
            if (srcRoot.exists()) {
                srcRoot.walkTopDown()
                    .filter { it.isFile }
                    .forEach { sourceFile ->
                        val rel = sourceFile.relativeTo(sub.projectDir).invariantSeparatorsPath
                        val isTestSource = rel.startsWith("src/test") || rel.startsWith("src/androidTest")

                        if (!isTestSource && (sourceFile.extension == "kt" || sourceFile.extension == "java")) {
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
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Logging & PII guardrail check failed:\n" +
                    violations.joinToString(separator = "\n") { " - $it" }
            )
        }
    }
}

val verifyNetworkIsolation by tasks.registering {
    group = "verification"
    description = "Verifies only :feature:backup (standard flavor) uses HTTP clients, network bytecode APIs, or INTERNET permission, zero banned SDKs exist, and logging guardrails hold."
    dependsOn(
        "verifyResolvedDependencies",
        "verifyBytecodeIsolation",
        "verifyManifestPermissionsAndIsolation",
        verifyLoggingGuardrails,
    )
}

val verifyOfflineManifestNoInternet by tasks.registering {
    group = "verification"
    description = "Delegates to verifyManifestPermissionsAndIsolation to validate all four :app merged manifests via XML DOM."
    dependsOn("verifyManifestPermissionsAndIsolation")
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
        verifyOfflineManifestNoInternet,
        verifyArchitectureBoundaries,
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
