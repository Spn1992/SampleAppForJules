package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.common.OtpCodeExtractor as SharedOtpCodeExtractor

object OtpCodeExtractor {
    fun extractOtpCode(body: String): String? = SharedOtpCodeExtractor.extractOtpCode(body)
}
