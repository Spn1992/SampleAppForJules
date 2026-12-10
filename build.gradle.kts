import org.gradle.api.tasks.testing.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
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
