import com.mysmsapp.privatesms.convention.ResolveVerificationDependenciesTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register

class VerificationDependenciesConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val root = target.rootProject
        val rootResolveTask = ensureRootResolveVerificationDependenciesTask(root)

        if (target == root) return

        val moduleResolveTask = registerResolveVerificationDependenciesTask(target)
        rootResolveTask.configure {
            dependsOn(moduleResolveTask)
        }
    }

    private fun ensureRootResolveVerificationDependenciesTask(root: Project): TaskProvider<ResolveVerificationDependenciesTask> =
        if (TASK_NAME in root.tasks.names) {
            root.tasks.named<ResolveVerificationDependenciesTask>(TASK_NAME)
        } else {
            registerResolveVerificationDependenciesTask(root).apply {
                configure {
                    dependsOn(
                        root.gradle.includedBuild("build-logic").task(":convention:resolveVerificationDependencies"),
                    )
                }
            }
        }

    private fun registerResolveVerificationDependenciesTask(project: Project): TaskProvider<ResolveVerificationDependenciesTask> =
        project.tasks.register<ResolveVerificationDependenciesTask>(TASK_NAME) {
            group = "verification"
            description =
                "Resolves all resolvable external dependency configurations for dependency verification metadata capture and strict checks."
            projectPathLabel.set(project.path)

            val resolvableConfigs =
                project.configurations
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

    private companion object {
        const val TASK_NAME = "resolveVerificationDependencies"
    }
}
