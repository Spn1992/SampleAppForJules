package com.mysmsapp.privatesms.feature.blocking

import android.net.Uri

/**
 * Typed navigation destination descriptor for `:feature:blocking`.
 */
object BlockingDestination {
    const val ROUTE = "blocking"
    const val ARG_SENDER = "sender"
    const val ARG_REPORT_BODY = "reportBody"
    const val ARG_OPEN_REPORT = "openReport"
    const val ROUTE_PATTERN = "$ROUTE?$ARG_SENDER={$ARG_SENDER}&$ARG_REPORT_BODY={$ARG_REPORT_BODY}&$ARG_OPEN_REPORT={$ARG_OPEN_REPORT}"

    fun createRoute(
        sender: String? = null,
        reportBody: String? = null,
        openReport: Boolean = false,
    ): String {
        val encodedSender = Uri.encode(sender.orEmpty())
        val encodedBody = Uri.encode(reportBody.orEmpty())
        return "$ROUTE?$ARG_SENDER=$encodedSender&$ARG_REPORT_BODY=$encodedBody&$ARG_OPEN_REPORT=$openReport"
    }
}
