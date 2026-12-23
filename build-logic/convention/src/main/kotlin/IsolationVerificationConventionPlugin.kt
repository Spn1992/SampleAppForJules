import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.mysmsapp.privatesms.convention.VerifyAccessibleActionSnackbarTask
import com.mysmsapp.privatesms.convention.VerifyBytecodeNetworkIsolationTask
import com.mysmsapp.privatesms.convention.VerifyDetektBaselineTask
import com.mysmsapp.privatesms.convention.VerifyManifestPermissionsTask
import com.mysmsapp.privatesms.convention.VerifyModuleDependencyGraphTask
import com.mysmsapp.privatesms.convention.resolveBrandingProperty
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.kotlin.dsl.findByType
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

class IsolationVerificationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val root = target.rootProject
        val verifyResolvedDependencies =
            ensureRootLifecycleTask(
                root = root,
                name = "verifyResolvedDependencies",
                description =
                    "Verifies incoming.resolutionResult classpaths across all 27 modules " +
                        "for HTTP, ad, analytics, and cloud-AI isolation.",
            )
        val verifyBytecodeIsolation =
            ensureRootLifecycleTask(
                root = root,
                name = "verifyBytecodeIsolation",
                description =
                    "Scans compiled ASM bytecode across offlineDebug/offlineRelease (all Android modules) " +
                        "and standardDebug/standardRelease/main (26 non-backup modules).",
            )
        val verifyManifestPermissionsAndIsolation =
            ensureRootManifestTask(
                root = root,
                baseAppId = target.resolveBrandingProperty("applicationId"),
            )
        ensureRootDetektBaselineTask(root)
        val verifyAccessibleActionSnackbars =
            ensureRootAccessibleSnackbarTask(root = root)

        if (target == root) return

        registerSubprojectInputs(
            target = target,
            verifyManifestPermissionsAndIsolation = verifyManifestPermissionsAndIsolation,
            verifyAccessibleActionSnackbars = verifyAccessibleActionSnackbars,
        )

        target.plugins.withId("com.android.application") {
            configureAndroidModuleVerification(
                sub = target,
                verifyResolvedDependencies = verifyResolvedDependencies,
                verifyBytecodeIsolation = verifyBytecodeIsolation,
            )
            wireAppMergedManifests(target, verifyManifestPermissionsAndIsolation)
        }

        target.plugins.withId("com.android.library") {
            configureAndroidModuleVerification(
                sub = target,
                verifyResolvedDependencies = verifyResolvedDependencies,
                verifyBytecodeIsolation = verifyBytecodeIsolation,
            )
        }

        target.plugins.withId("org.jetbrains.kotlin.jvm") {
            configureJvmModuleVerification(
                sub = target,
                verifyResolvedDependencies = verifyResolvedDependencies,
                verifyBytecodeIsolation = verifyBytecodeIsolation,
            )
        }
    }

    private fun registerSubprojectInputs(
        target: Project,
        verifyManifestPermissionsAndIsolation: TaskProvider<VerifyManifestPermissionsTask>,
        verifyAccessibleActionSnackbars: TaskProvider<VerifyAccessibleActionSnackbarTask>,
    ) {
        // Register this module's non-test source AndroidManifest.xml files with root XML DOM manifest verification
        verifyManifestPermissionsAndIsolation.configure {
            sourceManifests.from(
                target.fileTree("src") {
                    include("**/AndroidManifest.xml")
                    exclude("test/**", "test*/**", "androidTest/**", "androidTest*/**")
                },
            )
        }
        verifyAccessibleActionSnackbars.configure {
            sourceFiles.from(
                target.fileTree("src/main") {
                    include("**/*.kt")
                },
            )
        }
    }

    private fun ensureRootLifecycleTask(
        root: Project,
        name: String,
        description: String,
    ): TaskProvider<Task> =
        if (name in root.tasks.names) {
            root.tasks.named(name)
        } else {
            root.tasks.register(name) {
                group = "verification"
                this.description = description
            }
        }

    private fun ensureRootManifestTask(
        root: Project,
        baseAppId: String,
    ): TaskProvider<VerifyManifestPermissionsTask> =
        if ("verifyManifestPermissionsAndIsolation" in root.tasks.names) {
            root.tasks.named<VerifyManifestPermissionsTask>("verifyManifestPermissionsAndIsolation")
        } else {
            root.tasks.register<VerifyManifestPermissionsTask>("verifyManifestPermissionsAndIsolation") {
                group = "verification"
                description =
                    "Verifies source and four-variant :app merged AndroidManifest.xml files " +
                    "via XML DOM per-element rules and flavor allowlists."
                baseApplicationId.set(baseAppId)
                versionCatalogFile.set(root.layout.projectDirectory.file("gradle/libs.versions.toml"))
                standardBackupSourceManifest.set(
                    root.layout.projectDirectory.file("feature/backup/src/standard/AndroidManifest.xml"),
                )
                reportFile.set(
                    root.layout.buildDirectory.file("reports/isolation/manifest-permissions-report.txt"),
                )
            }
        }

    private fun ensureRootDetektBaselineTask(root: Project): TaskProvider<VerifyDetektBaselineTask> =
        if ("verifyDetektBaseline" in root.tasks.names) {
            root.tasks.named<VerifyDetektBaselineTask>("verifyDetektBaseline")
        } else {
            root.tasks.register<VerifyDetektBaselineTask>("verifyDetektBaseline") {
                group = "verification"
                description =
                    "Verifies config/detekt/baseline.xml contains zero duplicate, malformed, or stale/drifted " +
                    "entries referencing missing Kotlin files or symbols."
                baselineFile.set(root.layout.projectDirectory.file("config/detekt/baseline.xml"))
                kotlinSources.from(
                    root.fileTree(root.layout.projectDirectory) {
                        include("**/src/*/kotlin/**/*.kt")
                        exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**")
                    },
                )
                reportFile.set(
                    root.layout.buildDirectory.file("reports/guardrails/detekt-baseline-report.txt"),
                )
            }
        }

    private fun ensureRootAccessibleSnackbarTask(root: Project): TaskProvider<VerifyAccessibleActionSnackbarTask> =
        if ("verifyAccessibleActionSnackbars" in root.tasks.names) {
            root.tasks.named<VerifyAccessibleActionSnackbarTask>("verifyAccessibleActionSnackbars")
        } else {
            root.tasks.register<VerifyAccessibleActionSnackbarTask>("verifyAccessibleActionSnackbars") {
                group = "verification"
                description =
                    "Verifies production src/main Kotlin sources outside AccessibleSnackbar.kt " +
                    "do not call showSnackbar with a non-null actionLabel."
                rootDirectory.set(root.layout.projectDirectory)
                reportFile.set(
                    root.layout.buildDirectory.file("reports/guardrails/accessible-action-snackbars-report.txt"),
                )
            }
        }

    private fun wireAppMergedManifests(
        appProject: Project,
        manifestTaskProvider: TaskProvider<VerifyManifestPermissionsTask>,
    ) {
        val androidComponents =
            appProject.extensions.findByType<ApplicationAndroidComponentsExtension>()
                ?: return

        androidComponents.onVariants { variant ->
            val mergedArtifact = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
            when (variant.name) {
                "offlineDebug" ->
                    manifestTaskProvider.configure {
                        offlineDebugMergedManifest.set(mergedArtifact)
                    }
                "offlineRelease" ->
                    manifestTaskProvider.configure {
                        offlineReleaseMergedManifest.set(mergedArtifact)
                    }
                "standardDebug" ->
                    manifestTaskProvider.configure {
                        standardDebugMergedManifest.set(mergedArtifact)
                    }
                "standardRelease" ->
                    manifestTaskProvider.configure {
                        standardReleaseMergedManifest.set(mergedArtifact)
                    }
            }
        }

        manifestTaskProvider.configure {
            dependsOn(
                "${appProject.path}:processOfflineDebugManifest",
                "${appProject.path}:processOfflineReleaseManifest",
                "${appProject.path}:processStandardDebugManifest",
                "${appProject.path}:processStandardReleaseManifest",
            )
        }
    }

    private fun configureAndroidModuleVerification(
        sub: Project,
        verifyResolvedDependencies: TaskProvider<Task>,
        verifyBytecodeIsolation: TaskProvider<Task>,
    ) {
        sub.afterEvaluate {
            val androidExtension = sub.extensions.findByName("android") as? CommonExtension<*, *, *, *, *, *>
            val hasDistributionFlavors = androidExtension?.flavorDimensions?.contains("distribution") == true

            val androidConfigurations =
                if (hasDistributionFlavors) {
                    listOf(
                        "offlineDebugCompileClasspath",
                        "offlineDebugRuntimeClasspath",
                        "offlineReleaseCompileClasspath",
                        "offlineReleaseRuntimeClasspath",
                        "standardDebugCompileClasspath",
                        "standardDebugRuntimeClasspath",
                        "standardReleaseCompileClasspath",
                        "standardReleaseRuntimeClasspath",
                    )
                } else {
                    listOf(
                        "debugCompileClasspath",
                        "debugRuntimeClasspath",
                        "releaseCompileClasspath",
                        "releaseRuntimeClasspath",
                    )
                }

            val depTask =
                sub.tasks.register<VerifyModuleDependencyGraphTask>("verifyModuleResolvedDependencies") {
                    group = "verification"
                    description = "Checks incoming.resolutionResult across compile and runtime classpaths for ${sub.path}."
                    modulePath.set(sub.path)
                    for (cfgName in androidConfigurations) {
                        serializedGraphEdges.addAll(
                            VerifyModuleDependencyGraphTask.collectSerializedEdgesProvider(
                                sub.providers.provider { sub.configurations.getByName(cfgName) },
                            ),
                        )
                    }
                    reportFile.set(sub.layout.buildDirectory.file("reports/isolation/resolved-dependencies.txt"))
                }

            verifyResolvedDependencies.configure {
                dependsOn(depTask)
            }

            val variantsToScan =
                when {
                    !hasDistributionFlavors -> listOf("debug", "release")
                    sub.path == ":feature:backup" -> listOf("offlineDebug", "offlineRelease")
                    else -> listOf("offlineDebug", "offlineRelease", "standardDebug", "standardRelease")
                }

            val moduleBytecodeTasks =
                variantsToScan.map { variantName ->
                    val variantCap = variantName.replaceFirstChar { it.uppercaseChar() }

                    sub.tasks.register<VerifyBytecodeNetworkIsolationTask>("verify${variantCap}BytecodeIsolation") {
                        group = "verification"
                        description =
                            "Scans compiled $variantName .class files in ${sub.path} " +
                            "with ASM ClassReader for banned network APIs."
                        modulePath.set(sub.path)
                        this.variantName.set(variantName)

                        classDirectories.from(
                            sub.providers
                                .provider {
                                    sub.tasks.named<KotlinCompile>("compile${variantCap}Kotlin")
                                }.flatMap { taskProvider -> taskProvider.flatMap { it.destinationDirectory } },
                            sub.providers
                                .provider {
                                    sub.tasks.named<JavaCompile>("compile${variantCap}JavaWithJavac")
                                }.flatMap { taskProvider -> taskProvider.flatMap { it.destinationDirectory } },
                        )

                        val candidateSourceDirs =
                            if (hasDistributionFlavors) {
                                val isOffline = variantName.startsWith("offline")
                                val isDebug = variantName.endsWith("Debug")
                                val flavorDir = if (isOffline) "offline" else "standard"
                                val buildTypeDir = if (isDebug) "debug" else "release"
                                listOf(
                                    "src/main",
                                    "src/$flavorDir",
                                    "src/$buildTypeDir",
                                    "src/$variantName",
                                )
                            } else {
                                listOf(
                                    "src/main",
                                    "src/$variantName",
                                )
                            }.map { sub.layout.projectDirectory.dir(it) }
                        sourceDirectories.from(candidateSourceDirs)

                        reportFile.set(sub.layout.buildDirectory.file("reports/isolation/bytecode-$variantName.txt"))
                    }
                }

            val moduleBytecodeLifecycle =
                sub.tasks.register("verifyModuleBytecodeIsolation") {
                    group = "verification"
                    description = "Runs ASM bytecode network isolation checks across applicable variants of ${sub.path}."
                    dependsOn(moduleBytecodeTasks)
                }

            verifyBytecodeIsolation.configure {
                dependsOn(moduleBytecodeLifecycle)
            }

            sub.tasks.matching { it.name == "check" }.configureEach {
                dependsOn(depTask, moduleBytecodeLifecycle)
            }
        }
    }

    private fun configureJvmModuleVerification(
        sub: Project,
        verifyResolvedDependencies: TaskProvider<Task>,
        verifyBytecodeIsolation: TaskProvider<Task>,
    ) {
        val jvmConfigurations =
            listOf(
                "compileClasspath",
                "runtimeClasspath",
            )

        val depTask =
            sub.tasks.register<VerifyModuleDependencyGraphTask>("verifyModuleResolvedDependencies") {
                group = "verification"
                description = "Checks incoming.resolutionResult across JVM compile and runtime classpaths for ${sub.path}."
                modulePath.set(sub.path)
                for (cfgName in jvmConfigurations) {
                    serializedGraphEdges.addAll(
                        VerifyModuleDependencyGraphTask.collectSerializedEdgesProvider(
                            sub.configurations.named(cfgName),
                        ),
                    )
                }
                reportFile.set(sub.layout.buildDirectory.file("reports/isolation/resolved-dependencies.txt"))
            }

        verifyResolvedDependencies.configure {
            dependsOn(depTask)
        }

        val javaExt = sub.extensions.getByType<JavaPluginExtension>()
        val bytecodeTask =
            sub.tasks.register<VerifyBytecodeNetworkIsolationTask>("verifyMainBytecodeIsolation") {
                group = "verification"
                description = "Scans compiled JVM main .class files in ${sub.path} with ASM ClassReader for banned network APIs."
                modulePath.set(sub.path)
                variantName.set("main")
                classDirectories.from(javaExt.sourceSets.named("main").map { it.output.classesDirs })
                sourceDirectories.from(sub.layout.projectDirectory.dir("src/main"))
                reportFile.set(sub.layout.buildDirectory.file("reports/isolation/bytecode-main.txt"))
            }

        val moduleBytecodeLifecycle =
            sub.tasks.register("verifyModuleBytecodeIsolation") {
                group = "verification"
                description = "Runs ASM bytecode network isolation checks for JVM module ${sub.path}."
                dependsOn(bytecodeTask)
            }

        verifyBytecodeIsolation.configure {
            dependsOn(moduleBytecodeLifecycle)
        }

        sub.tasks.matching { it.name == "check" }.configureEach {
            dependsOn(depTask, moduleBytecodeLifecycle)
        }
    }
}
