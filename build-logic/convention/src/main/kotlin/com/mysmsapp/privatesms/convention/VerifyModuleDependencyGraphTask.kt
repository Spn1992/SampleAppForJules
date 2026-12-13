package com.mysmsapp.privatesms.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

@CacheableTask
abstract class VerifyModuleDependencyGraphTask : DefaultTask() {
    @get:Input
    abstract val modulePath: Property<String>

    /**
     * Deterministic serialized edges in the form:
     * `configName|status|fromKind:fromId|group:name:version`
     * where `status` is `RESOLVED` or `UNRESOLVED` and `fromKind` is `PROJECT` or `MODULE`.
     */
    @get:Input
    abstract val serializedGraphEdges: ListProperty<String>

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val mod = modulePath.get()
        val edges = serializedGraphEdges.get()
        val violations =
            DependencyIsolationRules.evaluateSerializedEdges(
                modulePath = mod,
                serializedEdges = edges,
            )

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            buildString {
                appendLine("module=$mod")
                appendLine("checkedEdges=${edges.size}")
                appendLine("violations=${violations.size}")
                edges.forEach { appendLine(it) }
            },
        )

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Resolved dependency graph isolation check failed for $mod:\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }
    }

    companion object {
        fun collectSerializedEdgesProvider(configurationProvider: Provider<Configuration>): Provider<List<String>> =
            configurationProvider.flatMap { configuration ->
                val configName = configuration.name
                configuration.incoming.resolutionResult.rootComponent.map { root ->
                    extractSerializedEdges(configName, root)
                }
            }

        private fun extractSerializedEdges(
            configName: String,
            root: ResolvedComponentResult,
        ): List<String> {
            val edges = sortedSetOf<String>()
            val visited = mutableSetOf<ComponentIdentifier>()
            val queue = ArrayDeque<ResolvedComponentResult>()
            queue.add(root)

            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                if (!visited.add(current.id)) continue
                val fromToken = formatComponentId(current.id)

                for (dep in current.dependencies) {
                    if (dep.isConstraint) continue
                    when (dep) {
                        is ResolvedDependencyResult -> {
                            val selected = dep.selected
                            when (val selectedId = selected.id) {
                                is ModuleComponentIdentifier -> {
                                    edges +=
                                        "$configName|RESOLVED|$fromToken|${selectedId.group}:${selectedId.module}:${selectedId.version}"
                                }
                                is ProjectComponentIdentifier -> {
                                    // Still traverse into project dependencies to inspect transitive external libraries.
                                }
                                else -> Unit
                            }
                            if (selected.id !in visited) {
                                queue.addLast(selected)
                            }
                        }
                        is UnresolvedDependencyResult -> {
                            val attempted = dep.attempted
                            if (attempted is ModuleComponentSelector) {
                                edges += "$configName|UNRESOLVED|$fromToken|${attempted.group}:${attempted.module}:${attempted.version}"
                            } else {
                                edges += "$configName|UNRESOLVED|$fromToken|${attempted.displayName}"
                            }
                        }
                    }
                }
            }
            return edges.toList()
        }

        private fun formatComponentId(id: ComponentIdentifier): String =
            when (id) {
                is ProjectComponentIdentifier -> "PROJECT:${id.projectPath}"
                is ModuleComponentIdentifier -> "MODULE:${id.group}:${id.module}:${id.version}"
                else -> "OTHER:${id.displayName}"
            }
    }
}

object DependencyIsolationRules {
    private const val BACKUP_MODULE = ":feature:backup"
    private const val APP_MODULE = ":app"
    private const val APPROVED_OKHTTP_COORDINATE = "com.squareup.okhttp3:okhttp"

    fun evaluateSerializedEdges(
        modulePath: String,
        serializedEdges: List<String>,
    ): List<String> {
        val violations = mutableListOf<String>()

        for (raw in serializedEdges) {
            val parts = raw.split('|', limit = 4)
            if (parts.size < 4) continue
            val configName = parts[0]
            val status = parts[1]
            val fromToken = parts[2]
            val coordinate = parts[3]

            val coordParts = coordinate.split(':')
            val group = coordParts.getOrElse(0) { "" }.lowercase()
            val artifact = coordParts.getOrElse(1) { "" }.lowercase()
            val groupArtifact = if (artifact.isNotEmpty()) "$group:$artifact" else coordinate.lowercase()

            // 1. Globally banned ad, analytics, crash-tracking, and cloud AI libraries across ALL modules & flavors.
            val globalBanReason = classifyGloballyBannedCoordinate(group, artifact, groupArtifact)
            if (globalBanReason != null) {
                violations +=
                    "Module $modulePath [configuration=$configName] resolves globally forbidden $globalBanReason '$coordinate' (via $fromToken)"
                continue
            }

            // 2. HTTP / network client coordinates.
            val httpCategory = classifyHttpCoordinate(group, artifact, groupArtifact)
            if (httpCategory != null) {
                val isOfflineConfig = configName.startsWith("offline", ignoreCase = true)
                val isStandardConfig = configName.startsWith("standard", ignoreCase = true)
                val isRuntimeConfig = configName.endsWith("RuntimeClasspath", ignoreCase = true)

                val allowed =
                    when {
                        isOfflineConfig -> false
                        modulePath == BACKUP_MODULE && isStandardConfig ->
                            groupArtifact == APPROVED_OKHTTP_COORDINATE
                        modulePath == APP_MODULE && isStandardConfig && isRuntimeConfig ->
                            groupArtifact == APPROVED_OKHTTP_COORDINATE && fromToken == "PROJECT:$BACKUP_MODULE"
                        else -> false
                    }

                if (!allowed) {
                    violations +=
                        "Module $modulePath [configuration=$configName] resolves unauthorized HTTP/network dependency ($httpCategory) '$coordinate' (via $fromToken)"
                    continue
                }
            }

            // 3. Any unresolved dependency on a verified classpath must also fail check deterministically.
            if (status == "UNRESOLVED") {
                violations += "Module $modulePath [configuration=$configName] has unresolved dependency '$coordinate' (via $fromToken)"
            }
        }

        return violations.distinct()
    }

    fun classifyGloballyBannedCoordinate(
        group: String,
        artifact: String,
        groupArtifact: String = "$group:$artifact",
    ): String? {
        // Allow on-device LiteRT explicitly
        if (group.startsWith("com.google.ai.edge.litert")) return null

        // Cloud AI SDKs
        if (
            group == "com.openai" ||
            group.startsWith("com.openai.") ||
            group.startsWith("com.aallam.openai") ||
            group.startsWith("com.google.ai.client.generativeai") ||
            group == "com.google.genai" ||
            group.startsWith("com.google.genai.") ||
            groupArtifact.startsWith("com.google.firebase:firebase-vertexai") ||
            groupArtifact.startsWith("com.google.firebase:firebase-ai") ||
            groupArtifact.startsWith("com.google.cloud:google-cloud-aiplatform") ||
            group == "com.anthropic" ||
            group.startsWith("com.anthropic.") ||
            group.startsWith("dev.langchain4j") ||
            group.startsWith("ai.koog") ||
            group == "com.cohere" ||
            group.startsWith("com.cohere.") ||
            group.startsWith("ai.mistral")
        ) {
            return "cloud-AI SDK"
        }

        // Ad & monetization SDKs
        if (
            groupArtifact.startsWith("com.google.android.gms:play-services-ads") ||
            groupArtifact.startsWith("com.google.ads.") ||
            group.startsWith("com.facebook.android") ||
            group.startsWith("com.applovin") ||
            group.startsWith("com.unity3d.ads") ||
            group.startsWith("com.ironsource") ||
            group.startsWith("com.inmobi") ||
            group.startsWith("com.vungle") ||
            group.startsWith("com.chartboost")
        ) {
            return "ad SDK"
        }

        // Analytics, telemetry, and remote crash-reporting trackers
        if (
            groupArtifact.startsWith("com.google.firebase:firebase-analytics") ||
            groupArtifact.startsWith("com.google.firebase:firebase-crashlytics") ||
            groupArtifact.startsWith("com.google.firebase:firebase-perf") ||
            groupArtifact.startsWith("com.google.firebase:firebase-config") ||
            groupArtifact.startsWith("com.google.firebase:firebase-messaging") ||
            groupArtifact.startsWith("com.google.android.gms:play-services-analytics") ||
            groupArtifact.startsWith("com.google.android.gms:play-services-measurement") ||
            groupArtifact.startsWith("com.google.android.gms:play-services-tagmanager") ||
            group == "com.amplitude" ||
            group.startsWith("com.amplitude.") ||
            group.startsWith("com.mixpanel") ||
            group == "com.segment" ||
            group.startsWith("com.segment.") ||
            group.startsWith("io.sentry") ||
            group.startsWith("com.bugsnag") ||
            group.startsWith("com.appsflyer") ||
            group.startsWith("com.adjust.sdk") ||
            group.startsWith("com.onesignal") ||
            group.startsWith("com.braze") ||
            group.startsWith("com.clevertap") ||
            group.startsWith("com.moengage") ||
            group.startsWith("com.posthog") ||
            group.startsWith("com.datadoghq") ||
            group.startsWith("com.newrelic") ||
            group.startsWith("com.flurry.android") ||
            group.startsWith("com.microsoft.appcenter")
        ) {
            return "analytics/telemetry SDK"
        }

        return null
    }

    fun classifyHttpCoordinate(
        group: String,
        artifact: String,
        groupArtifact: String = "$group:$artifact",
    ): String? =
        when {
            group == "com.squareup.okhttp3" || group.startsWith("com.squareup.okhttp") -> "okhttp3"
            group == "com.squareup.retrofit2" || group.startsWith("com.squareup.retrofit") -> "retrofit2"
            group == "io.ktor" &&
                (
                    artifact.startsWith("ktor-client") ||
                        artifact.startsWith("ktor-network") ||
                        artifact.startsWith("ktor-http-cio")
                ) -> "ktor-client"
            group == "com.android.volley" || artifact == "volley" -> "volley"
            group == "org.chromium.net" ||
                artifact.startsWith("cronet") ||
                groupArtifact.startsWith("com.google.android.gms:play-services-cronet") -> "cronet"
            (group == "io.coil-kt.coil3" && artifact.startsWith("coil-network")) ||
                (
                    group == "io.coil-kt" &&
                        (
                            artifact == "coil" ||
                                artifact == "coil-base" ||
                                artifact.startsWith(
                                    "coil-network",
                                )
                        )
                ) -> "coil-network"
            group.startsWith("org.apache.httpcomponents.client5") ||
                artifact.startsWith("httpclient5") ||
                (group == "org.apache.httpcomponents" && artifact.startsWith("http")) -> "httpclient5"
            group.startsWith("com.google.http-client") ||
                group.startsWith("com.google.api-client") ||
                group.startsWith("org.asynchttpclient") ||
                group.startsWith("com.github.kittinunf.fuel") ||
                group == "io.grpc" ||
                group.startsWith("io.grpc.") -> "http-client"
            else -> null
        }
}
