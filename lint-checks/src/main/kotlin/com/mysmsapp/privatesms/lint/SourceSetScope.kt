package com.mysmsapp.privatesms.lint

import com.android.tools.lint.detector.api.Context
import com.android.tools.lint.detector.api.JavaContext

internal object SourceSetScope {

    private val TEST_SOURCE_SET_REGEX = Regex("""(^|/)src/(test|androidTest)[A-Za-z0-9_]*/""")

    fun isTestSourceFile(context: Context): Boolean {
        if ((context as? JavaContext)?.isTestSource == true) {
            return true
        }
        val projectDir = context.project.dir
        val file = context.file
        val relPath = runCatching {
            if (file.canonicalPath.startsWith(projectDir.canonicalPath)) {
                file.relativeTo(projectDir).invariantSeparatorsPath
            } else {
                null
            }
        }.getOrNull()
        if (relPath != null && TEST_SOURCE_SET_REGEX.containsMatchIn(relPath)) {
            return true
        }
        return false
    }

    /**
     * Returns true strictly when [context] points to a file inside `feature/backup/src/standard/`.
     * Shared backup code in `feature/backup/src/main/`, offline backup code in
     * `feature/backup/src/offline/`, and any other module (including `src/standard/` in other
     * modules) return false.
     */
    fun isAllowedBackupStandardSource(context: Context): Boolean {
        val normalizedFile = context.file.invariantSeparatorsPath
        if (normalizedFile.contains("/feature/backup/src/standard/") ||
            normalizedFile.startsWith("feature/backup/src/standard/")
        ) {
            return true
        }

        val normalizedProjectDir = context.project.dir.invariantSeparatorsPath.trimEnd('/')
        val projectName = context.project.name
        val isBackupProject = normalizedProjectDir.endsWith("/feature/backup") ||
            projectName == "feature:backup" ||
            projectName == ":feature:backup"

        if (isBackupProject) {
            val relPath = runCatching {
                context.file.relativeTo(context.project.dir).invariantSeparatorsPath
            }.getOrNull() ?: return false
            if (relPath.startsWith("src/standard/")) {
                return true
            }
        }
        return false
    }
}
