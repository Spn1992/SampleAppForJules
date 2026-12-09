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
    dependsOn(verifyNative16KbAlignment, verifyNetworkIsolation, verifyArchitectureBoundaries)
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
