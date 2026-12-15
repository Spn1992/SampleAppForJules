package com.mysmsapp.privatesms.feature.inbox

object OtpCodeExtractor {
    private val otpKeywordRegex =
        Regex(
            pattern = "\\b(otp|one[-\\s]?time\\s+password|verification\\s+code|login\\s+code|passcode)\\b",
            option = RegexOption.IGNORE_CASE,
        )
    private val otpDigitsRegex = Regex("\\b\\d{4,8}\\b")

    fun extractOtpCode(body: String): String? {
        if (!otpKeywordRegex.containsMatchIn(body)) return null
        return otpDigitsRegex.find(body)?.value
    }
}
