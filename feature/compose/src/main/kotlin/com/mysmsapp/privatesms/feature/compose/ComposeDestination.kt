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
    const val ROUTE_PATTERN = "$ROUTE?$ARG_RECIPIENTS={$ARG_RECIPIENTS}&$ARG_BODY={$ARG_BODY}"

    const val EXTRA_OPEN_COMPOSE = "com.mysmsapp.privatesms.extra.OPEN_COMPOSE"
    const val EXTRA_RECIPIENTS = "com.mysmsapp.privatesms.extra.COMPOSE_RECIPIENTS"
    const val EXTRA_BODY = "com.mysmsapp.privatesms.extra.COMPOSE_BODY"

    fun createRoute(
        recipients: String = "",
        body: String = "",
    ): String {
        if (recipients.isEmpty() && body.isEmpty()) {
            return ROUTE
        }
        return "$ROUTE?$ARG_RECIPIENTS=${Uri.encode(recipients)}&$ARG_BODY=${Uri.encode(body)}"
    }
}
