package com.mysmsapp.privatesms.feature.compose

import android.net.Uri

/**
 * Typed navigation destination descriptor for `:feature:compose`.
 * Preserves canonical [ROUTE] (`"messages/compose"`) while supporting optional pre-filled
 * `recipients` and `body` arguments routed from `ComposeSmsEntryActivity` (`sms:`, `smsto:`,
 * `mms:`, `mmsto:`).
 */
object ComposeDestination {
    const val ROUTE = "messages/compose"
    const val ARG_RECIPIENTS = "recipients"
    const val ARG_BODY = "body"
    const val ARG_SCHEDULE_UUID = "scheduleUuid"
    const val ARG_OPEN_SCHEDULE_SHEET = "openSchedule"
    const val ROUTE_PATTERN =
        "$ROUTE?$ARG_RECIPIENTS={$ARG_RECIPIENTS}&$ARG_BODY={$ARG_BODY}" +
            "&$ARG_SCHEDULE_UUID={$ARG_SCHEDULE_UUID}&$ARG_OPEN_SCHEDULE_SHEET={$ARG_OPEN_SCHEDULE_SHEET}"

    const val EXTRA_OPEN_COMPOSE = "com.mysmsapp.privatesms.extra.OPEN_COMPOSE"
    const val EXTRA_RECIPIENTS = "com.mysmsapp.privatesms.extra.COMPOSE_RECIPIENTS"
    const val EXTRA_BODY = "com.mysmsapp.privatesms.extra.COMPOSE_BODY"
    const val ARG_ATTACHMENT_URIS = "attachmentUris"
    const val EXTRA_ATTACHMENT_URIS = "com.mysmsapp.privatesms.extra.COMPOSE_ATTACHMENT_URIS"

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

    fun createRoute(
        recipients: String = "",
        body: String = "",
        scheduleUuid: String = "",
        openSchedule: Boolean = false,
    ): String {
        if (recipients.isEmpty() && body.isEmpty() && scheduleUuid.isEmpty() && !openSchedule) {
            return ROUTE
        }
        return "$ROUTE?$ARG_RECIPIENTS=${Uri.encode(recipients)}" +
            "&$ARG_BODY=${Uri.encode(body)}" +
            "&$ARG_SCHEDULE_UUID=${Uri.encode(scheduleUuid)}" +
            "&$ARG_OPEN_SCHEDULE_SHEET=$openSchedule"
    }
}
