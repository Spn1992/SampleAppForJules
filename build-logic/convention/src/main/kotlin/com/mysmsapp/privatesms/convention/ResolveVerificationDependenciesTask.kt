package com.mysmsapp.privatesms.convention

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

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
