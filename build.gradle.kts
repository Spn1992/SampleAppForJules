plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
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
