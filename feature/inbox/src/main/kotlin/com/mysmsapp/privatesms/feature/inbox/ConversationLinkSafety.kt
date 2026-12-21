package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal enum class DetectedLinkKind {
    URL,
    PHONE,
    EMAIL,
}

internal data class DetectedLinkSpan(
    val start: Int,
    val end: Int,
    val rawText: String,
    val normalizedTarget: String,
    val kind: DetectedLinkKind,
)

internal enum class UrlRiskSignal(
    @StringRes val labelResId: Int,
) {
    INSECURE_HTTP(R.string.inbox_url_risk_insecure_http),
    IP_HOST(R.string.inbox_url_risk_ip_host),
    PUNYCODE_HOST(R.string.inbox_url_risk_punycode_host),
    HOMOGLYPH_HOST(R.string.inbox_url_risk_homoglyph_host),
    USERINFO_SPOOF(R.string.inbox_url_risk_userinfo_spoof),
    URL_SHORTENER(R.string.inbox_url_risk_shortener),
    APK_DOWNLOAD(R.string.inbox_url_risk_apk_download),
}

internal enum class UrlContextReason(
    @StringRes val labelResId: Int,
) {
    UNSAVED_SENDER(R.string.inbox_url_context_unsaved_sender),
    OTP_MESSAGE(R.string.inbox_url_context_otp_message),
    PHISHING_ALERT(R.string.inbox_url_context_phishing_alert),
    SPAM_THREAD(R.string.inbox_url_context_spam_thread),
    MALFORMED_URL(R.string.inbox_url_context_malformed_url),
}

internal data class UrlSafetyAssessment(
    val normalizedUrl: String,
    val displayUrl: String,
    val riskSignals: List<UrlRiskSignal>,
    val requiresConfirmation: Boolean,
    val contextReasons: List<UrlContextReason>,
    val destinationHost: String = "",
    val kind: DetectedLinkKind = DetectedLinkKind.URL,
)

internal object ConversationLinkDetector {
    private val urlRegex =
        Regex(
            pattern = """(?i)\b((?:https?://|www\.)[^\s<>()\[\]{}"'|^`\\]+)""",
        )

    private val emailRegex =
        Regex(
            pattern = """(?i)\b[a-z0-9._%+\-]+@[a-z0-9.\-]+\.[a-z]{2,}\b""",
        )

    // Matches realistic phone numbers (at least 7 digits, up to 15 digits) while excluding
    // 4-6 digit OTPs, currency amounts, and dates.
    private val phoneRegex =
        Regex(
            pattern = """(?<![\w@/.+])(\+?\d[\d\s\-().]{6,19}\d)(?![\w@/])""",
        )

    private val trailingPunctuation = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')

    private val urlShortenerHosts =
        setOf(
            "bit.ly",
            "tinyurl.com",
            "t.co",
            "goo.gl",
            "rb.gy",
            "cutt.ly",
            "is.gd",
            "ow.ly",
            "buff.ly",
            "shorturl.at",
            "rebrand.ly",
            "tiny.cc",
            "lnkd.in",
            "s.id",
            "v.gd",
            "u.to",
            "bl.ink",
            "short.io",
        )

    fun detectLinks(text: String): List<DetectedLinkSpan> {
        if (text.isBlank()) return emptyList()
        val spans = ArrayList<DetectedLinkSpan>()
        collectUrlSpans(text, spans)
        collectEmailSpans(text, spans)
        collectPhoneSpans(text, spans)
        spans.sortBy { it.start }
        return spans
    }

    private fun collectUrlSpans(
        text: String,
        spans: MutableList<DetectedLinkSpan>,
    ) {
        for (match in urlRegex.findAll(text)) {
            val trimmedEnd = trimTrailingPunctuation(text, match.range.first, match.range.last + 1)
            if (trimmedEnd <= match.range.first) continue
            val raw = text.substring(match.range.first, trimmedEnd)
            val normalized =
                if (raw.startsWith("www.", ignoreCase = true)) {
                    "https://$raw"
                } else {
                    raw
                }
            spans +=
                DetectedLinkSpan(
                    start = match.range.first,
                    end = trimmedEnd,
                    rawText = raw,
                    normalizedTarget = normalized,
                    kind = DetectedLinkKind.URL,
                )
        }
    }

    private fun collectEmailSpans(
        text: String,
        spans: MutableList<DetectedLinkSpan>,
    ) {
        for (match in emailRegex.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (overlapsAny(spans, start, end)) continue
            val raw = text.substring(start, end)
            spans +=
                DetectedLinkSpan(
                    start = start,
                    end = end,
                    rawText = raw,
                    normalizedTarget = raw,
                    kind = DetectedLinkKind.EMAIL,
                )
        }
    }

    private fun collectPhoneSpans(
        text: String,
        spans: MutableList<DetectedLinkSpan>,
    ) {
        for (match in phoneRegex.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (overlapsAny(spans, start, end)) continue
            val raw = text.substring(start, end).trim()
            val digitsOnly = raw.filter(Char::isDigit)
            if (digitsOnly.length !in 7..15 || looksLikeDateOrTime(raw)) continue
            val normalized =
                buildString {
                    if (raw.startsWith("+")) append('+')
                    append(digitsOnly)
                }
            spans +=
                DetectedLinkSpan(
                    start = start,
                    end = end,
                    rawText = raw,
                    normalizedTarget = normalized,
                    kind = DetectedLinkKind.PHONE,
                )
        }
    }

    fun assessUrlSafety(
        url: String,
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean = false,
    ): UrlSafetyAssessment =
        assessLinkSafety(
            target = url,
            kind = DetectedLinkKind.URL,
            isSavedContact = isSavedContact,
            isOtpMessage = isOtpMessage,
            hasPhishingBanner = hasPhishingBanner,
            isSpamThread = isSpamThread,
        )

    @Suppress("LongParameterList")
    fun assessLinkSafety(
        target: String,
        kind: DetectedLinkKind,
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean = false,
    ): UrlSafetyAssessment =
        when (kind) {
            DetectedLinkKind.URL ->
                assessUrlTarget(
                    url = target,
                    isSavedContact = isSavedContact,
                    isOtpMessage = isOtpMessage,
                    hasPhishingBanner = hasPhishingBanner,
                    isSpamThread = isSpamThread,
                )

            DetectedLinkKind.PHONE -> {
                val normalized = target.trim()
                val contextReasons =
                    collectUrlContextReasons(
                        isSavedContact = isSavedContact,
                        isOtpMessage = isOtpMessage,
                        hasPhishingBanner = hasPhishingBanner,
                        isSpamThread = isSpamThread,
                        isStrictlyValidUrl = true,
                    )
                UrlSafetyAssessment(
                    normalizedUrl = normalized,
                    displayUrl = normalized,
                    riskSignals = emptyList(),
                    requiresConfirmation = contextReasons.isNotEmpty(),
                    contextReasons = contextReasons,
                    destinationHost = "",
                    kind = DetectedLinkKind.PHONE,
                )
            }

            DetectedLinkKind.EMAIL -> {
                val normalized = target.trim()
                val domain = normalized.substringAfterLast('@', missingDelimiterValue = "").trim().lowercase(Locale.ROOT)
                val signals = DomainSpoofSignalDetector.collect(domain)
                val contextReasons =
                    collectUrlContextReasons(
                        isSavedContact = isSavedContact,
                        isOtpMessage = isOtpMessage,
                        hasPhishingBanner = hasPhishingBanner,
                        isSpamThread = isSpamThread,
                        isStrictlyValidUrl = true,
                    )
                UrlSafetyAssessment(
                    normalizedUrl = normalized,
                    displayUrl = normalized,
                    riskSignals = signals,
                    requiresConfirmation = contextReasons.isNotEmpty() || signals.isNotEmpty(),
                    contextReasons = contextReasons,
                    destinationHost = domain,
                    kind = DetectedLinkKind.EMAIL,
                )
            }
        }

    private fun assessUrlTarget(
        url: String,
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean,
    ): UrlSafetyAssessment {
        val trimmed = url.trim()
        val normalized =
            if (trimmed.startsWith("www.", ignoreCase = true)) {
                "https://$trimmed"
            } else {
                trimmed
            }
        val parsedUrl = ParsedUrlComponents.parse(normalized)
        val signals = collectUrlRiskSignals(normalized, parsedUrl)
        val contextReasons =
            collectUrlContextReasons(
                isSavedContact = isSavedContact,
                isOtpMessage = isOtpMessage,
                hasPhishingBanner = hasPhishingBanner,
                isSpamThread = isSpamThread,
                isStrictlyValidUrl = parsedUrl.isStrictlyValid,
            )
        val decodedDisplay =
            runCatching {
                URLDecoder.decode(normalized, "UTF-8")
            }.getOrDefault(normalized)

        return UrlSafetyAssessment(
            normalizedUrl = normalized,
            displayUrl = decodedDisplay,
            riskSignals = signals,
            requiresConfirmation = contextReasons.isNotEmpty() || signals.isNotEmpty(),
            contextReasons = contextReasons,
            destinationHost = parsedUrl.host,
            kind = DetectedLinkKind.URL,
        )
    }

    private fun collectUrlRiskSignals(
        normalized: String,
        parsedUrl: ParsedUrlComponents,
    ): List<UrlRiskSignal> {
        val scheme = parsedUrl.scheme
        val host = parsedUrl.host
        val path = parsedUrl.path
        val lowerNormalized = normalized.lowercase(Locale.ROOT)
        val pathWithoutQueryOrFragment = lowerNormalized.substringBefore('#').substringBefore('?')
        return buildList {
            if (scheme == "http" || lowerNormalized.startsWith("http://")) {
                add(UrlRiskSignal.INSECURE_HTTP)
            }
            if (parsedUrl.hasUserinfo) {
                add(UrlRiskSignal.USERINFO_SPOOF)
            }
            if (isIpAddressHost(host)) {
                add(UrlRiskSignal.IP_HOST)
            }
            addAll(DomainSpoofSignalDetector.collect(host))
            if (ParsedUrlComponents.isShortenerHost(host, urlShortenerHosts)) {
                add(UrlRiskSignal.URL_SHORTENER)
            }
            if (path.endsWith(".apk") || pathWithoutQueryOrFragment.endsWith(".apk")) {
                add(UrlRiskSignal.APK_DOWNLOAD)
            }
        }
    }

    private fun collectUrlContextReasons(
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean,
        isStrictlyValidUrl: Boolean,
    ): List<UrlContextReason> =
        buildList {
            if (!isSavedContact) {
                add(UrlContextReason.UNSAVED_SENDER)
            }
            if (isOtpMessage) {
                add(UrlContextReason.OTP_MESSAGE)
            }
            if (hasPhishingBanner) {
                add(UrlContextReason.PHISHING_ALERT)
            }
            if (isSpamThread) {
                add(UrlContextReason.SPAM_THREAD)
            }
            if (!isStrictlyValidUrl) {
                add(UrlContextReason.MALFORMED_URL)
            }
        }

    private fun trimTrailingPunctuation(
        text: String,
        start: Int,
        initialEnd: Int,
    ): Int {
        var end = initialEnd
        while (end > start && text[end - 1] in trailingPunctuation) {
            // Preserve balanced closing paren if URL itself contains an opening paren
            if (text[end - 1] == ')' && text.substring(start, end - 1).contains('(')) {
                break
            }
            end--
        }
        return end
    }
}

private const val MAX_ASCII_CODE = 0x7F

private data class ParsedUrlComponents(
    val scheme: String,
    val host: String,
    val path: String,
    val isStrictlyValid: Boolean,
    val hasUserinfo: Boolean,
) {
    companion object {
        fun parse(normalized: String): ParsedUrlComponents {
            val strictUri = runCatching { URI(normalized) }.getOrNull()
            val strictHost = strictUri?.host
            if (strictUri != null && !strictHost.isNullOrBlank()) {
                val hasUserinfo =
                    !strictUri.rawUserInfo.isNullOrEmpty() ||
                        strictUri.rawAuthority?.contains('@') == true
                return ParsedUrlComponents(
                    scheme = strictUri.scheme?.lowercase(Locale.ROOT).orEmpty(),
                    host = strictHost.lowercase(Locale.ROOT),
                    path = strictUri.path?.lowercase(Locale.ROOT).orEmpty(),
                    isStrictlyValid = true,
                    hasUserinfo = hasUserinfo,
                )
            }
            return parseFallback(normalized)
        }

        fun isShortenerHost(
            host: String,
            shortenerHosts: Set<String>,
        ): Boolean {
            if (host.isEmpty()) return false
            val normalizedHost = host.trimEnd('.').removePrefix("www.")
            return normalizedHost in shortenerHosts ||
                shortenerHosts.any { shortener -> normalizedHost.endsWith(".$shortener") }
        }

        private fun parseFallback(normalized: String): ParsedUrlComponents {
            val schemeEnd = normalized.indexOf("://")
            val scheme =
                if (schemeEnd > 0) {
                    normalized.substring(0, schemeEnd).lowercase(Locale.ROOT)
                } else {
                    ""
                }
            val afterScheme =
                if (schemeEnd >= 0) {
                    normalized.substring(schemeEnd + 3)
                } else {
                    normalized
                }
            val authorityEnd =
                afterScheme
                    .indexOfAny(charArrayOf('/', '?', '#'))
                    .let { if (it < 0) afterScheme.length else it }
            val rawAuthority = afterScheme.substring(0, authorityEnd)
            val remainder = afterScheme.substring(authorityEnd)
            val path =
                if (remainder.startsWith("/")) {
                    remainder.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
                } else {
                    ""
                }
            return ParsedUrlComponents(
                scheme = scheme,
                host = extractHostFromAuthority(rawAuthority),
                path = path,
                isStrictlyValid = false,
                hasUserinfo = '@' in rawAuthority,
            )
        }

        private fun extractHostFromAuthority(rawAuthority: String): String {
            val hostPort = rawAuthority.substringAfterLast('@')
            val host =
                if (hostPort.startsWith("[")) {
                    val closingBracket = hostPort.indexOf(']')
                    if (closingBracket > 0) {
                        hostPort.substring(0, closingBracket + 1)
                    } else {
                        hostPort
                    }
                } else {
                    hostPort.substringBefore(':')
                }
            return host.trim().lowercase(Locale.ROOT)
        }
    }
}

private val ipv4HostRegex = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
private val dateLikeCandidateRegex = Regex("""^\d{2,4}[-/]\d{1,2}[-/]\d{1,4}$""")

private fun isIpAddressHost(host: String): Boolean {
    if (host.isEmpty()) return false
    if (ipv4HostRegex.matches(host)) return true
    // IPv6 literal in URI host is wrapped in brackets or contains colons
    return host.contains(':')
}

private fun looksLikeDateOrTime(candidate: String): Boolean {
    if (candidate.startsWith("+")) return false
    return dateLikeCandidateRegex.matches(candidate)
}

private fun overlapsAny(
    existing: List<DetectedLinkSpan>,
    start: Int,
    end: Int,
): Boolean = existing.any { span -> start < span.end && end > span.start }

@Immutable
internal data class MessageBodyHighlightColors(
    val linkColor: Color,
    val searchHighlightBackground: Color,
    val searchHighlightContent: Color,
)

@Immutable
internal data class MessageLinkCallbacks(
    val onUrlClick: (String) -> Unit,
    val onPhoneClick: (String) -> Unit,
    val onEmailClick: (String) -> Unit,
)

internal fun buildMessageBodyAnnotatedString(
    body: String,
    searchQuery: String,
    highlightColors: MessageBodyHighlightColors,
    callbacks: MessageLinkCallbacks,
): AnnotatedString =
    buildAnnotatedString {
        append(body)

        val links = ConversationLinkDetector.detectLinks(body)
        val linkStyles =
            TextLinkStyles(
                style =
                    SpanStyle(
                        color = highlightColors.linkColor,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Medium,
                    ),
            )
        for (span in links) {
            val annotation =
                LinkAnnotation.Clickable(
                    tag = "${span.kind.name}:${span.normalizedTarget}",
                    styles = linkStyles,
                    linkInteractionListener = {
                        when (span.kind) {
                            DetectedLinkKind.URL -> callbacks.onUrlClick(span.normalizedTarget)
                            DetectedLinkKind.PHONE -> callbacks.onPhoneClick(span.normalizedTarget)
                            DetectedLinkKind.EMAIL -> callbacks.onEmailClick(span.normalizedTarget)
                        }
                    },
                )
            addLink(annotation, start = span.start, end = span.end)
        }

        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isNotEmpty()) {
            val lowerBody = body.lowercase(Locale.ROOT)
            val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
            var searchIndex = lowerBody.indexOf(lowerQuery, startIndex = 0)
            while (searchIndex >= 0) {
                val endIndex = (searchIndex + lowerQuery.length).coerceAtMost(body.length)
                addStyle(
                    style =
                        SpanStyle(
                            background = highlightColors.searchHighlightBackground,
                            color = highlightColors.searchHighlightContent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    start = searchIndex,
                    end = endIndex,
                )
                searchIndex = lowerBody.indexOf(lowerQuery, startIndex = endIndex)
            }
        }
    }

@Composable
internal fun UrlSafetyConfirmationDialog(
    assessment: UrlSafetyAssessment,
    onOpenInBrowser: () -> Unit,
    onCopyLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val copy = LinkSafetyDialogCopy.forKind(assessment.kind)
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(copy.titleResId),
        modifier = Modifier.testTag("conversation_url_safety_dialog"),
        confirmButton = {
            TextButton(
                onClick = onOpenInBrowser,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_url_safety_open"),
            ) {
                Text(stringResource(copy.openLabelResId))
            }
        },
        neutralButton = {
            TextButton(
                onClick = onCopyLink,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_url_safety_copy"),
            ) {
                Text(stringResource(copy.copyLabelResId))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_url_safety_cancel"),
            ) {
                Text(stringResource(R.string.inbox_url_safety_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(copy.bodyResId),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (assessment.destinationHost.isNotBlank()) {
                val isSpoofedHost =
                    UrlRiskSignal.USERINFO_SPOOF in assessment.riskSignals ||
                        UrlRiskSignal.HOMOGLYPH_HOST in assessment.riskSignals ||
                        UrlRiskSignal.PUNYCODE_HOST in assessment.riskSignals
                Surface(
                    color = if (isSpoofedHost) colors.errorContainer else colors.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("conversation_url_safety_destination_host"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(copy.destinationHostLabelResId),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSpoofedHost) colors.onErrorContainer else colors.onSecondaryContainer,
                        )
                        Text(
                            text = assessment.destinationHost,
                            style =
                                MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = if (isSpoofedHost) colors.onErrorContainer else colors.onSecondaryContainer,
                        )
                    }
                }
            }
            Surface(
                color = colors.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = assessment.displayUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurface,
                    modifier =
                        Modifier
                            .padding(10.dp)
                            .testTag("conversation_url_safety_full_url"),
                )
            }
            val warningResIds =
                assessment.riskSignals.map { it.labelResId } + assessment.contextReasons.map { it.labelResId }
            if (warningResIds.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (warningResId in warningResIds) {
                        Surface(
                            color = colors.errorContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = stringResource(warningResId),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun launchDialerIntent(
    context: Context,
    phoneNumber: String,
): String? {
    val intent =
        Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber.trim(), null)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_dialer),
    )
}

internal fun launchOpenUrlIntent(
    context: Context,
    url: String,
): String? {
    val trimmed = url.trim()
    val normalized =
        if (trimmed.startsWith("www.", ignoreCase = true)) {
            "https://$trimmed"
        } else {
            trimmed
        }
    val intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_browser),
    )
}

internal fun launchSendEmailIntent(
    context: Context,
    emailAddress: String,
): String? {
    val intent =
        Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", emailAddress.trim(), null)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_email),
    )
}

internal fun launchOpenOrAddContactIntent(
    context: Context,
    phoneNumber: String,
    contactLookupKey: String?,
): String? {
    val intent =
        if (!contactLookupKey.isNullOrBlank()) {
            Intent(
                Intent.ACTION_VIEW,
                Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI, Uri.encode(contactLookupKey)),
            )
        } else {
            Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                putExtra(ContactsContract.Intents.Insert.PHONE, phoneNumber.trim())
            }
        }.apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_contacts),
    )
}

private fun startExternalIntentSafely(
    context: Context,
    intent: Intent,
    fallbackErrorMessage: String,
): String? =
    try {
        context.startActivity(intent)
        null
    } catch (_: ActivityNotFoundException) {
        fallbackErrorMessage
    } catch (_: SecurityException) {
        fallbackErrorMessage
    }

private object DomainSpoofSignalDetector {
    fun collect(host: String): List<UrlRiskSignal> =
        buildList {
            if (host.split('.').any { it.startsWith("xn--") }) {
                add(UrlRiskSignal.PUNYCODE_HOST)
            }
            if (host.any { it.code > MAX_ASCII_CODE }) {
                add(UrlRiskSignal.HOMOGLYPH_HOST)
            }
        }
}

private data class LinkSafetyDialogCopy(
    val titleResId: Int,
    val bodyResId: Int,
    val openLabelResId: Int,
    val copyLabelResId: Int,
    val destinationHostLabelResId: Int,
) {
    companion object {
        fun forKind(kind: DetectedLinkKind): LinkSafetyDialogCopy =
            when (kind) {
                DetectedLinkKind.URL ->
                    LinkSafetyDialogCopy(
                        titleResId = R.string.inbox_url_safety_title,
                        bodyResId = R.string.inbox_url_safety_body,
                        openLabelResId = R.string.inbox_url_safety_open,
                        copyLabelResId = R.string.inbox_url_safety_copy,
                        destinationHostLabelResId = R.string.inbox_url_safety_destination_host_label,
                    )

                DetectedLinkKind.PHONE ->
                    LinkSafetyDialogCopy(
                        titleResId = R.string.inbox_phone_safety_title,
                        bodyResId = R.string.inbox_phone_safety_body,
                        openLabelResId = R.string.inbox_phone_safety_open,
                        copyLabelResId = R.string.inbox_phone_safety_copy,
                        destinationHostLabelResId = R.string.inbox_url_safety_destination_host_label,
                    )

                DetectedLinkKind.EMAIL ->
                    LinkSafetyDialogCopy(
                        titleResId = R.string.inbox_email_safety_title,
                        bodyResId = R.string.inbox_email_safety_body,
                        openLabelResId = R.string.inbox_email_safety_open,
                        copyLabelResId = R.string.inbox_email_safety_copy,
                        destinationHostLabelResId = R.string.inbox_email_safety_destination_host_label,
                    )
            }
    }
}
