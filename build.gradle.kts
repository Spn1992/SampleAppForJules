import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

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
                srcRoot.walkTopDown()
                    .filter { it.isFile }
                    .forEach { sourceFile ->
                        val rel = sourceFile.relativeTo(sub.projectDir).invariantSeparatorsPath
                        val isTestSource = rel.startsWith("src/test/") || rel.startsWith("src/androidTest/")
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
    description = "Verifies merged offline manifests contain zero android.permission.INTERNET entries while standard includes backup network permission."
    dependsOn(":app:processOfflineDebugManifest", ":app:processStandardDebugManifest")

    doLast {
        val offlineManifests = file("app/build/intermediates/merged_manifests")
            .walkTopDown()
            .filter { it.isFile && it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("/offline") }
            .toList()

        if (offlineManifests.isEmpty()) {
            throw GradleException("Expected at least one merged offline AndroidManifest.xml under app/build/intermediates/merged_manifests")
        }

        offlineManifests.forEach { manifest ->
            val content = manifest.readText()
            if (content.contains("android.permission.INTERNET")) {
                throw GradleException(
                    "Offline merged manifest ${manifest.relativeTo(projectDir)} MUST NOT contain android.permission.INTERNET!"
                )
            }
        }

        val standardManifests = file("app/build/intermediates/merged_manifests")
            .walkTopDown()
            .filter { it.isFile && it.name == "AndroidManifest.xml" && it.invariantSeparatorsPath.contains("/standard") }
            .toList()

        if (standardManifests.isEmpty()) {
            throw GradleException("Expected at least one merged standard AndroidManifest.xml under app/build/intermediates/merged_manifests")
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

tasks.named("check") {
    dependsOn(verifyNative16KbAlignment, verifyNetworkIsolation)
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
