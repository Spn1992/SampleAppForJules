package com.mysmsapp.lint

import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UImportStatement
import org.jetbrains.uast.USimpleNameReferenceExpression

/**
 * Enforces Spec Section 5.2 & MMS Architecture Guardrails:
 * 1. Zero HTTP client classes outside `:feature:backup` (blocks OkHttp, Retrofit, Ktor client,
 *    Apache HttpClient, Volley, Cronet, HttpURLConnection, HttpsURLConnection).
 * 2. Zero legacy MMS app-process network/service classes (`MmsHttpClient`, `MmsNetworkManager`,
 *    `HttpUtils`, `TransactionService`) anywhere in `:core:telephony` or other modules.
 */
class ForbiddenHttpClientDetector : Detector(), SourceCodeScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(
        UImportStatement::class.java,
        UClass::class.java,
        UCallExpression::class.java,
        USimpleNameReferenceExpression::class.java
    )

    override fun createUastHandler(context: JavaContext): UElementHandler? {
        val projectPath = context.project.dir.invariantSeparatorsPath
        val isBackupModule = projectPath.endsWith("/feature/backup") ||
            context.project.name == "backup"

        return object : UElementHandler() {
            override fun visitImportStatement(node: UImportStatement) {
                val fqName = node.importReference?.asRenderString() ?: return
                if (!isBackupModule && isForbiddenHttpType(fqName)) {
                    context.report(
                        HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                        node,
                        context.getLocation(node),
                        "HTTP client `$fqName` is prohibited outside `:feature:backup`. Delegate MMS transfers to platform `SmsManager` IPC."
                    )
                }
                if (isForbiddenLegacyMmsClass(fqName)) {
                    context.report(
                        LEGACY_MMS_NETWORK_CLASS_ISSUE,
                        node,
                        context.getLocation(node),
                        "Legacy MMS network/service class `$fqName` is prohibited. Use platform `SmsManager` IPC with the adapted AOSP PDU codec."
                    )
                }
            }

            override fun visitClass(node: UClass) {
                val name = node.name ?: return
                if (name in FORBIDDEN_LEGACY_CLASS_NAMES) {
                    context.report(
                        LEGACY_MMS_NETWORK_CLASS_ISSUE,
                        node,
                        context.getNameLocation(node),
                        "Declaring legacy MMS network/service class `$name` is prohibited in `:core:telephony`."
                    )
                }
            }

            override fun visitCallExpression(node: UCallExpression) {
                val resolved = node.resolve()
                val ownerFqName = resolved?.containingClass?.qualifiedName
                if (ownerFqName != null) {
                    if (!isBackupModule && isForbiddenHttpType(ownerFqName)) {
                        context.report(
                            HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                            node,
                            context.getLocation(node),
                            "Calling HTTP client API `$ownerFqName.${resolved.name}` is prohibited outside `:feature:backup`."
                        )
                    }
                    if (!isBackupModule && ownerFqName == "java.net.URL" && resolved.name == "openConnection") {
                        context.report(
                            HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                            node,
                            context.getLocation(node),
                            "Opening network sockets via `URL.openConnection()` is prohibited outside `:feature:backup`."
                        )
                    }
                }
            }

            override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression) {
                val resolved = node.resolve() as? com.intellij.psi.PsiClass ?: return
                val fqName = resolved.qualifiedName ?: return
                if (!isBackupModule && isForbiddenHttpType(fqName)) {
                    context.report(
                        HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                        node,
                        context.getLocation(node),
                        "Referencing HTTP client `$fqName` is prohibited outside `:feature:backup`."
                    )
                }
            }
        }
    }

    companion object {
        private fun pkg(vararg segments: String): String = segments.joinToString(".")

        private val FORBIDDEN_HTTP_PREFIXES = listOf(
            pkg("okhttp3", ""),
            pkg("com", "squareup", "okhttp", ""),
            pkg("retrofit2", ""),
            pkg("io", "ktor", "client", ""),
            pkg("org", "apache", "http", ""),
            pkg("com", "android", "volley", ""),
            pkg("org", "chromium", "net", "CronetEngine"),
            pkg("java", "net", "HttpURLConnection"),
            pkg("javax", "net", "ssl", "HttpsURLConnection"),
            pkg("android", "net", "http", "HttpResponseCache")
        )

        private val FORBIDDEN_LEGACY_CLASS_NAMES = setOf(
            "MmsHttpClient",
            "MmsNetworkManager",
            "HttpUtils",
            "TransactionService"
        )

        fun isForbiddenHttpType(fqName: String): Boolean =
            FORBIDDEN_HTTP_PREFIXES.any { fqName == it.trimEnd('.') || fqName.startsWith(it) }

        fun isForbiddenLegacyMmsClass(fqName: String): Boolean {
            val simple = fqName.substringAfterLast('.')
            return simple in FORBIDDEN_LEGACY_CLASS_NAMES
        }

        @JvmField
        val HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE: Issue = Issue.create(
            id = "ForbiddenHttpClientOutsideBackup",
            briefDescription = "HTTP client used outside `:feature:backup`",
            explanation = """
                All intelligence and SMS/MMS processing must run offline without app-process HTTP sockets.
                Outbound MMSC uploads and inbound downloads must be delegated to `android.telephony.SmsManager`.
                Only `:feature:backup` may contain HTTP client code for optional E2E-encrypted Drive backups.
            """.trimIndent(),
            category = Category.SECURITY,
            priority = 10,
            severity = Severity.ERROR,
            implementation = Implementation(
                ForbiddenHttpClientDetector::class.java,
                Scope.JAVA_FILE_SCOPE
            )
        )

        @JvmField
        val LEGACY_MMS_NETWORK_CLASS_ISSUE: Issue = Issue.create(
            id = "ForbiddenLegacyMmsNetworkClass",
            briefDescription = "Legacy MMS network/service class prohibited",
            explanation = """
                Legacy app-process MMS transport classes (`MmsHttpClient`, `MmsNetworkManager`,
                `HttpUtils`, `TransactionService`) call removed connectivity APIs and embed HTTP
                sockets that violate the `offline` flavor. Use `SmsManager` IPC instead.
            """.trimIndent(),
            category = Category.SECURITY,
            priority = 10,
            severity = Severity.ERROR,
            implementation = Implementation(
                ForbiddenHttpClientDetector::class.java,
                Scope.JAVA_FILE_SCOPE
            )
        )
    }
}
