package com.mysmsapp.privatesms.lint

import com.android.tools.lint.client.api.JavaEvaluator
import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiType
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UClassLiteralExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UImportStatement
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.UTypeReferenceExpression

/**
 * Enforces `SPEC.md` Section 5.2 network isolation across Kotlin and Java sources using UAST.
 *
 * All third-party HTTP clients and platform network / socket / WebView / DownloadManager / DNS APIs
 * are strictly forbidden outside `feature/backup/src/standard/`.
 */
class NetworkApiIsolationDetector : Detector(), SourceCodeScanner {

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(
        UImportStatement::class.java,
        UCallExpression::class.java,
        UTypeReferenceExpression::class.java,
        UClassLiteralExpression::class.java,
        UCallableReferenceExpression::class.java,
        UQualifiedReferenceExpression::class.java,
        USimpleNameReferenceExpression::class.java,
    )

    override fun createUastHandler(context: JavaContext): UElementHandler? {
        if (SourceSetScope.isTestSourceFile(context) ||
            SourceSetScope.isAllowedBackupStandardSource(context)
        ) {
            return null
        }

        return object : UElementHandler() {
            private val reportedLines = HashSet<Int>()

            override fun visitImportStatement(node: UImportStatement) {
                val rawImportPath = extractImportPath(node)
                if (rawImportPath != null) {
                    if (node.isOnDemand) {
                        val bannedWildcardTarget = matchBannedOnDemandImport(rawImportPath)
                        if (bannedWildcardTarget != null) {
                            reportViolation(node, "$bannedWildcardTarget.*")
                            return
                        }
                    } else {
                        val bannedDirectTarget = matchBannedQualifiedSymbol(rawImportPath)
                        if (bannedDirectTarget != null) {
                            reportViolation(node, bannedDirectTarget)
                            return
                        }
                    }
                }

                val resolved = node.resolve()
                val resolvedTarget = matchBannedResolvedElement(context.evaluator, resolved)
                if (resolvedTarget != null) {
                    reportViolation(node, resolvedTarget)
                }
            }

            override fun visitCallExpression(node: UCallExpression) {
                val evaluator = context.evaluator

                val resolvedMethod = node.resolve()
                if (resolvedMethod != null) {
                    val ownerMatch = matchBannedPsiClass(evaluator, resolvedMethod.containingClass)
                    if (ownerMatch != null) {
                        reportViolation(node, ownerMatch)
                        return
                    }
                    val returnMatch = matchBannedPsiType(evaluator, resolvedMethod.returnType)
                    if (returnMatch != null) {
                        reportViolation(node, returnMatch)
                        return
                    }
                }

                val classRefResolved = node.classReference?.resolve()
                val classRefMatch = matchBannedResolvedElement(evaluator, classRefResolved)
                if (classRefMatch != null) {
                    reportViolation(node, classRefMatch)
                    return
                }

                val classRefName = node.classReference?.asRenderString()
                if (classRefName != null) {
                    val textMatch = matchBannedQualifiedSymbol(classRefName)
                    if (textMatch != null) {
                        reportViolation(node, textMatch)
                        return
                    }
                }

                val receiverMatch = matchBannedPsiType(evaluator, node.receiverType)
                if (receiverMatch != null) {
                    reportViolation(node, receiverMatch)
                    return
                }

                val exprTypeMatch = matchBannedPsiType(evaluator, node.getExpressionType())
                if (exprTypeMatch != null) {
                    reportViolation(node, exprTypeMatch)
                }
            }

            override fun visitTypeReferenceExpression(node: UTypeReferenceExpression) {
                val evaluator = context.evaluator
                val typeMatch = matchBannedPsiType(evaluator, node.type)
                    ?: node.getQualifiedName()?.let(::matchBannedQualifiedSymbol)
                if (typeMatch != null) {
                    reportViolation(node, typeMatch)
                }
            }

            override fun visitClassLiteralExpression(node: UClassLiteralExpression) {
                val evaluator = context.evaluator
                val typeMatch = matchBannedPsiType(evaluator, node.type)
                    ?: matchBannedPsiType(evaluator, node.expression?.getExpressionType())
                if (typeMatch != null) {
                    reportViolation(node, typeMatch)
                }
            }

            override fun visitCallableReferenceExpression(node: UCallableReferenceExpression) {
                val evaluator = context.evaluator
                val resolvedMatch = matchBannedResolvedElement(evaluator, node.resolve())
                    ?: matchBannedPsiType(evaluator, node.qualifierType)
                if (resolvedMatch != null) {
                    reportViolation(node, resolvedMatch)
                }
            }

            override fun visitQualifiedReferenceExpression(node: UQualifiedReferenceExpression) {
                if (isInsideImport(node)) return
                val evaluator = context.evaluator
                val resolvedMatch = matchBannedResolvedElement(evaluator, node.resolve())
                    ?: matchBannedPsiType(evaluator, node.getExpressionType())
                    ?: matchBannedQualifiedSymbol(node.asRenderString())
                if (resolvedMatch != null) {
                    reportViolation(node, resolvedMatch)
                }
            }

            override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression) {
                if (isInsideImport(node)) return
                val evaluator = context.evaluator
                val resolvedMatch = matchBannedResolvedElement(evaluator, node.resolve())
                    ?: matchBannedPsiType(evaluator, node.getExpressionType())
                if (resolvedMatch != null) {
                    reportViolation(node, resolvedMatch)
                }
            }

            private fun reportViolation(element: UElement, bannedApi: String) {
                val location = context.getLocation(element)
                val line = location.start?.line ?: -1
                if (line >= 0 && !reportedLines.add(line)) {
                    return
                }
                context.report(
                    issue = ISSUE,
                    scope = element,
                    location = location,
                    message = "Network API `$bannedApi` is forbidden outside `feature/backup/src/standard/` " +
                        "(SPEC.md Section 5.2 network & flavor isolation).",
                )
            }
        }
    }

    private fun isInsideImport(element: UElement): Boolean {
        var current: UElement? = element.uastParent
        while (current != null) {
            if (current is UImportStatement) return true
            current = current.uastParent
        }
        return false
    }

    private fun extractImportPath(node: UImportStatement): String? {
        val rawPsi = node.sourcePsi?.text?.trim()
        if (!rawPsi.isNullOrEmpty()) {
            var cleaned = rawPsi
                .removePrefix("import")
                .trim()
                .removePrefix("static")
                .trim()
                .removeSuffix(";")
                .trim()
            val asIndex = cleaned.indexOf(" as ")
            if (asIndex >= 0) {
                cleaned = cleaned.substring(0, asIndex).trim()
            }
            if (cleaned.endsWith(".*")) {
                cleaned = cleaned.removeSuffix(".*").trim()
            }
            if (cleaned.isNotEmpty()) {
                return cleaned
            }
        }
        return node.importReference?.asRenderString()?.trim()?.removeSuffix(".*")
    }

    companion object {
        private fun dot(vararg segments: String): String = segments.joinToString(".")

        /**
         * Third-party & JDK HTTP/network client package prefixes (trailing dot excluded for exact
         * or subpackage boundary checks).
         */
        val BANNED_PACKAGE_PREFIXES: Set<String> = setOf(
            dot("okhttp3"),
            dot("com", "squareup", "okhttp"),
            dot("retrofit2"),
            dot("retrofit"),
            dot("io", "ktor", "client"),
            dot("com", "android", "volley"),
            dot("org", "chromium", "net"),
            dot("com", "google", "api", "client", "http"),
            dot("com", "google", "api", "client", "googleapis"),
            dot("org", "apache", "http"),
            dot("org", "apache", "hc"),
            dot("coil3", "network"),
            dot("coil", "network"),
            dot("com", "github", "kittinunf", "fuel"),
            dot("org", "asynchttpclient"),
            dot("java", "net", "http"),
        )

        /**
         * JDK and Android framework network/socket/WebView/DownloadManager/DNS classes forbidden
         * outside `feature/backup/src/standard/`.
         *
         * Offline URI/encoding helpers (`java.net.URI`, `java.net.URLDecoder`, `java.net.URLEncoder`,
         * `android.net.Uri`) are intentionally excluded.
         */
        val BANNED_CLASSES: Set<String> = setOf(
            dot("java", "net", "URL"),
            dot("java", "net", "URLConnection"),
            dot("java", "net", "HttpURLConnection"),
            dot("java", "net", "JarURLConnection"),
            dot("javax", "net", "ssl", "HttpsURLConnection"),
            dot("java", "net", "Socket"),
            dot("javax", "net", "ssl", "SSLSocket"),
            dot("java", "net", "ServerSocket"),
            dot("javax", "net", "ssl", "SSLServerSocket"),
            dot("java", "net", "DatagramSocket"),
            dot("java", "net", "MulticastSocket"),
            dot("javax", "net", "SocketFactory"),
            dot("javax", "net", "ssl", "SSLSocketFactory"),
            dot("java", "nio", "channels", "SocketChannel"),
            dot("java", "nio", "channels", "ServerSocketChannel"),
            dot("java", "nio", "channels", "DatagramChannel"),
            dot("java", "nio", "channels", "AsynchronousSocketChannel"),
            dot("java", "nio", "channels", "AsynchronousServerSocketChannel"),
            dot("android", "app", "DownloadManager"),
            dot("android", "webkit", "WebView"),
            dot("android", "webkit", "WebViewClient"),
            dot("android", "webkit", "WebChromeClient"),
            dot("android", "net", "DnsResolver"),
            dot("android", "net", "http", "HttpResponseCache"),
            dot("android", "net", "SSLCertificateSocketFactory"),
        )

        private val BANNED_BASE_HIERARCHIES: List<String> = listOf(
            dot("java", "net", "URLConnection"),
            dot("java", "net", "Socket"),
            dot("java", "net", "ServerSocket"),
            dot("java", "net", "DatagramSocket"),
            dot("javax", "net", "SocketFactory"),
            dot("java", "nio", "channels", "SocketChannel"),
            dot("android", "app", "DownloadManager"),
            dot("android", "webkit", "WebView"),
            dot("android", "webkit", "WebViewClient"),
            dot("android", "webkit", "WebChromeClient"),
            dot("android", "net", "DnsResolver"),
        )

        internal fun matchBannedOnDemandImport(packageOrClassPath: String): String? {
            for (pkg in BANNED_PACKAGE_PREFIXES) {
                if (packageOrClassPath == pkg || packageOrClassPath.startsWith("$pkg.")) {
                    return packageOrClassPath
                }
            }
            for (cls in BANNED_CLASSES) {
                if (packageOrClassPath == cls || packageOrClassPath.startsWith("$cls.")) {
                    return cls
                }
            }
            return null
        }

        internal fun matchBannedQualifiedSymbol(symbol: String): String? {
            val cleaned = symbol.trim()
            if (cleaned.isEmpty()) return null

            for (pkg in BANNED_PACKAGE_PREFIXES) {
                if (cleaned == pkg || cleaned.startsWith("$pkg.")) {
                    return cleaned.substringBefore('(').trim()
                }
            }
            for (cls in BANNED_CLASSES) {
                if (cleaned == cls ||
                    cleaned.startsWith("$cls.") ||
                    cleaned.startsWith("$cls(")
                ) {
                    return cls
                }
            }
            if (cleaned == "android.content.Context.DOWNLOAD_SERVICE") {
                return "android.app.DownloadManager"
            }
            return null
        }

        internal fun matchBannedPsiType(evaluator: JavaEvaluator, type: PsiType?): String? {
            if (type == null) return null
            val deepType = type.deepComponentType
            if (deepType is PsiClassType) {
                val resolvedClass = deepType.resolve()
                val classMatch = matchBannedPsiClass(evaluator, resolvedClass)
                if (classMatch != null) return classMatch

                for (param in deepType.parameters) {
                    val paramMatch = matchBannedPsiType(evaluator, param)
                    if (paramMatch != null) return paramMatch
                }
            }
            return matchBannedQualifiedSymbol(deepType.canonicalText)
        }

        internal fun matchBannedPsiClass(evaluator: JavaEvaluator, psiClass: PsiClass?): String? {
            if (psiClass == null) return null

            var current: PsiClass? = psiClass
            while (current != null) {
                val qName = current.qualifiedName
                if (qName != null) {
                    val direct = matchBannedQualifiedSymbol(qName)
                    if (direct != null) return qName
                }
                current = current.containingClass
            }

            for (baseFqn in BANNED_BASE_HIERARCHIES) {
                if (evaluator.inheritsFrom(psiClass, baseFqn, false)) {
                    return psiClass.qualifiedName ?: baseFqn
                }
            }
            return null
        }

        internal fun matchBannedResolvedElement(
            evaluator: JavaEvaluator,
            element: PsiElement?,
        ): String? {
            return when (element) {
                null -> null
                is PsiClass -> matchBannedPsiClass(evaluator, element)
                is PsiMethod -> {
                    matchBannedPsiClass(evaluator, element.containingClass)
                        ?: matchBannedPsiType(evaluator, element.returnType)
                }
                is PsiField -> {
                    if (element.name == "DOWNLOAD_SERVICE" &&
                        element.containingClass?.qualifiedName == "android.content.Context"
                    ) {
                        "android.app.DownloadManager"
                    } else {
                        matchBannedPsiClass(evaluator, element.containingClass)
                            ?: matchBannedPsiType(evaluator, element.type)
                    }
                }
                is PsiPackage -> matchBannedOnDemandImport(element.qualifiedName)
                else -> null
            }
        }

        @JvmField
        val ISSUE: Issue = Issue.create(
            id = "NetworkApiIsolation",
            briefDescription = "Forbidden network or HTTP API outside `:feature:backup` `standard` flavor",
            explanation = """
                Per `SPEC.md` Section 5.2 and `docs/PERMISSIONS.md`, `MySMSApp` performs all SMS \
                intelligence and storage strictly offline. HTTP client libraries and platform \
                network APIs (`java.net.URL`, `java.net.URLConnection`, `java.net.Socket`, \
                `java.nio.channels.SocketChannel`, `android.app.DownloadManager`, \
                `${dot("android", "webkit", "WebView")}`, `android.net.DnsResolver`) are restricted exclusively \
                to `feature/backup/src/standard/` for optional E2E-encrypted Google Drive sync.
            """.trimIndent(),
            category = Category.SECURITY,
            priority = 10,
            severity = Severity.ERROR,
            implementation = Implementation(
                NetworkApiIsolationDetector::class.java,
                Scope.JAVA_FILE_SCOPE,
            ),
        )
    }
}
