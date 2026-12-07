package com.mysmsapp.privatesms.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

class PrivateSmsIssueRegistry : IssueRegistry() {
    override val issues: List<Issue> = listOf(
        NetworkApiIsolationDetector.ISSUE,
        ManifestPermissionAllowlistDetector.ISSUE,
    )

    override val api: Int = CURRENT_API

    override val minApi: Int = 14

    override val vendor: Vendor = Vendor(
        vendorName = "MySMSApp",
        identifier = "com.mysmsapp.privatesms:lint-checks",
        feedbackUrl = "https://github.com/Spn1992/SampleAppForJules/issues",
    )
}
