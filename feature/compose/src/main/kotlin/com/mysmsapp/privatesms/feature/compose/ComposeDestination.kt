package com.mysmsapp.privatesms.feature.compose

import kotlinx.serialization.Serializable

/**
 * Typed navigation destination descriptor for `:feature:compose`.
 * Supports optional pre-filled `recipients`, `body`, `scheduleUuid`, `openSchedule`, and
 * `attachmentUris` arguments routed from in-app entry points and `ComposeSmsEntryActivity`
 * (`sms:`, `smsto:`, `mms:`, `mmsto:`).
 */
@Serializable
data class ComposeDestination(
    val recipients: String = "",
    val body: String = "",
    val scheduleUuid: String = "",
    val openSchedule: Boolean = false,
    val attachmentUris: String = "",
) {
    companion object {
        const val EXTRA_OPEN_COMPOSE = "com.mysmsapp.privatesms.extra.OPEN_COMPOSE"
        const val EXTRA_RECIPIENTS = "com.mysmsapp.privatesms.extra.COMPOSE_RECIPIENTS"
        const val EXTRA_BODY = "com.mysmsapp.privatesms.extra.COMPOSE_BODY"
        const val EXTRA_ATTACHMENT_URIS = "com.mysmsapp.privatesms.extra.COMPOSE_ATTACHMENT_URIS"
        const val EXTRA_DIRECT_SHARE_SHORTCUT_ID = "com.mysmsapp.privatesms.extra.COMPOSE_DIRECT_SHARE_SHORTCUT_ID"

        fun encodeAttachmentUris(uris: List<String>): String =
            uris
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")

        fun decodeAttachmentUris(raw: String?): List<String> =
            raw
                .orEmpty()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()

        fun withAttachments(
            recipients: String = "",
            body: String = "",
            scheduleUuid: String = "",
            openSchedule: Boolean = false,
            attachmentUris: List<String> = emptyList(),
        ): ComposeDestination =
            ComposeDestination(
                recipients = recipients,
                body = body,
                scheduleUuid = scheduleUuid,
                openSchedule = openSchedule,
                attachmentUris = encodeAttachmentUris(attachmentUris),
            )
    }
}
