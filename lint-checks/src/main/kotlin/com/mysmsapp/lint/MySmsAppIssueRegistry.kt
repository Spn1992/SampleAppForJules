package com.mysmsapp.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

class MySmsAppIssueRegistry : IssueRegistry() {
    override val issues: List<Issue> = listOf(
        ForbiddenHttpClientDetector.HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
        ForbiddenHttpClientDetector.LEGACY_MMS_NETWORK_CLASS_ISSUE
    )

    override val api: Int = CURRENT_API

    override val minApi: Int = 14

    override val vendor: Vendor = Vendor(
        vendorName = "MySMSApp Open Engineering",
        identifier = "com.mysmsapp.privatesms:lint-checks",
        feedbackUrl = "https://github.com/Spn1992/SampleAppForJules/issues"
    )
}
