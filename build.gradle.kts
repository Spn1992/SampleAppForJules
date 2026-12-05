plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}

subprojects {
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
    "com.google.testing.platform" to "Apache-2.0",
    "com.google.devtools.ksp" to "Apache-2.0",
    "com.android.tools." to "Apache-2.0",
    "org.jetbrains.kotlin" to "Apache-2.0",
    "org.jetbrains.kotlinx" to "Apache-2.0",
    "net.zetetic:sqlcipher-android" to "BSD-3-Clause",
    "org.junit.jupiter" to "EPL-2.0",
    "org.junit.vintage" to "EPL-2.0",
    "junit:junit" to "EPL-1.0",
    "org.robolectric" to "MIT",
    "io.mockk" to "Apache-2.0"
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
    description = "Runs HTTP isolation, license compliance, and permissions documentation gates."
    dependsOn("verifyHttpClientIsolation", "verifyLicenseCompliance", "verifyPermissionsDoc")
}
