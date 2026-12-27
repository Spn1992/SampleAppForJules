package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale

/**
 * Deterministic, strictly on-device promotional coupon extractor for Indian retail SMS.
 *
 * Mines coupon code, discount summary, normalized merchant name, expiry timestamp,
 * confidence score, and source SMS ID in sub-millisecond time while rejecting OTPs,
 * transactional bank alerts, scam-flagged messages, and non-actionable promos.
 */
class DeterministicCouponExtractor : CouponExtractorBoundary {
    override fun extract(input: CouponExtractionInput): ExtractedCoupon? {
        if (input.phishingFlagged) return null
        val body = input.body.trim()
        if (body.length < MIN_BODY_LENGTH) return null
        val lower = body.lowercase(Locale.ROOT)

        if (isDisqualifiedMessage(lower)) return null

        val couponCode = extractCouponCode(body)
        val discountSummary = extractDiscountSummary(body)
        if (couponCode == null && discountSummary == null) return null

        // Require an explicit discount summary or strong offer cue if only a code is present
        val resolvedSummary =
            discountSummary ?: if (OFFER_INTENT_REGEX.containsMatchIn(lower)) {
                "Promo code offer"
            } else {
                return null
            }

        val (merchantNormalized, merchantDisplayName) = resolveMerchant(input.sender, lower)
        val expiryEpochMillis =
            CouponExpiryParser.parseExpiryEpochMillis(
                body = body,
                lower = lower,
                anchorEpochMillis = input.timestampEpochMillis,
                zoneId = input.zoneId,
            )
        val confidence =
            computeConfidence(
                hasCode = couponCode != null,
                hasDiscount = discountSummary != null,
                hasExpiry = expiryEpochMillis != null,
                hasKnownMerchant = merchantNormalized in KNOWN_MERCHANT_KEYS,
            )

        return ExtractedCoupon(
            sourceSmsId = input.smsId,
            senderAddress = input.sender,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            couponCode = couponCode,
            discountSummary = resolvedSummary,
            expiryEpochMillis = expiryEpochMillis,
            confidence = confidence,
        )
    }

    private fun isDisqualifiedMessage(lower: String): Boolean {
        if (OTP_REJECTION_REGEX.containsMatchIn(lower)) return true
        if (BANK_TRANSACTION_REJECTION_REGEX.containsMatchIn(lower)) return true
        if (LOAN_OR_SCAM_REJECTION_REGEX.containsMatchIn(lower)) return true
        return false
    }

    private fun extractCouponCode(body: String): String? {
        for (regex in COUPON_CODE_PATTERNS) {
            val matches = regex.findAll(body)
            for (match in matches) {
                val rawCandidate =
                    match.groupValues
                        .getOrNull(1)
                        ?.trim()
                        ?.uppercase(Locale.ROOT) ?: continue
                if (isValidCouponCode(rawCandidate)) {
                    return rawCandidate
                }
            }
        }
        return null
    }

    private fun isValidCouponCode(candidate: String): Boolean {
        if (candidate.length !in MIN_CODE_LENGTH..MAX_CODE_LENGTH) return false
        if (candidate in CODE_STOPLIST) return false
        if (!candidate.any { it.isLetter() }) return false
        return candidate.all { it.isLetterOrDigit() }
    }

    private fun extractDiscountSummary(body: String): String? {
        PERCENT_UPTO_REGEX.find(body)?.let { match ->
            val pct = match.groupValues[1]
            val cap = normalizeRupeeAmount(match.groupValues[2])
            return "$pct% off up to ₹$cap"
        }
        FLAT_INR_OFF_REGEX.find(body)?.let { match ->
            val qualifier = match.groupValues[1].trim().replaceFirstChar { it.uppercaseChar() }
            val amount = normalizeRupeeAmount(match.groupValues[2])
            val prefix = if (qualifier.isNotEmpty()) "$qualifier " else "Flat "
            return "$prefix₹$amount off"
        }
        UPTO_INR_OFF_REGEX.find(body)?.let { match ->
            val amount = normalizeRupeeAmount(match.groupValues[1])
            return "Up to ₹$amount off"
        }
        PERCENT_CASHBACK_REGEX.find(body)?.let { match ->
            val pct = match.groupValues[1]
            return "$pct% Cashback"
        }
        FLAT_CASHBACK_INR_REGEX.find(body)?.let { match ->
            val amount = normalizeRupeeAmount(match.groupValues[1])
            return "₹$amount Cashback"
        }
        UPTO_PERCENT_OFF_REGEX.find(body)?.let { match ->
            val pct = match.groupValues[1]
            return "Up to $pct% off"
        }
        PERCENT_OFF_REGEX.find(body)?.let { match ->
            val pct = match.groupValues[1]
            return "$pct% off"
        }
        if (BOGO_REGEX.containsMatchIn(body)) {
            return "Buy 1 Get 1"
        }
        if (FREE_DELIVERY_REGEX.containsMatchIn(body)) {
            return "Free Delivery"
        }
        return null
    }

    private fun normalizeRupeeAmount(raw: String): String = raw.replace(",", "").trim()

    private fun resolveMerchant(
        sender: String,
        lowerBody: String,
    ): Pair<String, String> {
        val parsedHeader = TraiHeaderParser.parse(sender)
        val entityCode = parsedHeader.principalEntityCode.orEmpty()
        val entityUpper = entityCode.uppercase(Locale.ROOT)

        val matchedBrand =
            (HEADER_BRAND_MATCHER.findFirstMatch(entityUpper) ?: BODY_BRAND_MATCHER.findFirstMatch(lowerBody))
                ?.let(BRAND_BY_NORMALIZED::get)
        if (matchedBrand != null) {
            return matchedBrand.normalized to matchedBrand.displayName
        }

        val fallbackRaw =
            entityCode
                .ifBlank { parsedHeader.normalizedSender }
                .ifBlank { sender.trim() }
                .replace(NON_ALNUM_REGEX, " ")
                .trim()
        val display =
            fallbackRaw
                .split(WHITESPACE_REGEX)
                .filter { it.isNotBlank() }
                .joinToString(" ") { token ->
                    token.lowercase(Locale.ROOT).replaceFirstChar { it.uppercaseChar() }
                }.ifBlank { "Offer" }
        val normalized =
            display
                .lowercase(Locale.ROOT)
                .replace(WHITESPACE_REGEX, "_")
                .ifBlank { "offer" }
        return normalized to display
    }

    private fun computeConfidence(
        hasCode: Boolean,
        hasDiscount: Boolean,
        hasExpiry: Boolean,
        hasKnownMerchant: Boolean,
    ): Float {
        var score = BASE_CONFIDENCE
        if (hasCode) score += CODE_WEIGHT
        if (hasDiscount) score += DISCOUNT_WEIGHT
        if (hasExpiry) score += EXPIRY_WEIGHT
        if (hasKnownMerchant) score += MERCHANT_WEIGHT
        return score.coerceIn(0.0f, MAX_CONFIDENCE)
    }

    private data class BrandDescriptor(
        val normalized: String,
        val displayName: String,
        val headerTokens: List<String>,
        val bodyTokens: List<String>,
    )

    companion object {
        private const val MIN_BODY_LENGTH = 10
        private const val MIN_CODE_LENGTH = 4
        private const val MAX_CODE_LENGTH = 18

        private const val BASE_CONFIDENCE = 0.50f
        private const val CODE_WEIGHT = 0.25f
        private const val DISCOUNT_WEIGHT = 0.15f
        private const val EXPIRY_WEIGHT = 0.05f
        private const val MERCHANT_WEIGHT = 0.04f
        private const val MAX_CONFIDENCE = 0.99f

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val NON_ALNUM_REGEX = Regex("[^A-Za-z0-9]+")

        private val OTP_REJECTION_REGEX =
            Regex(
                "\\b(?:otp|one[-\\s]?time\\s+password|verification\\s+code|security\\s+code|login\\s+code|" +
                    "auth\\s+code|passcode|mpin|cvv|do\\s+not\\s+share\\s+(?:this|your)?\\s*(?:code|otp|pin))\\b",
            )

        private val BANK_TRANSACTION_REJECTION_REGEX =
            Regex(
                "\\b(?:debited|credited|withdrawn|avl\\.?\\s*bal|available\\s+bal(?:ance)?|closing\\s+bal|" +
                    "upi\\s*ref|imps\\s*ref|neft|rtgs|autopay\\s+(?:mandate|executed|debit)|" +
                    "a/c\\s*(?:no\\.?\\s*)?(?:xx|x|\\*)+\\d{3,4}|acct\\s*(?:xx|x|\\*)+\\d{3,4})\\b",
            )

        private val LOAN_OR_SCAM_REJECTION_REGEX =
            Regex(
                "\\b(?:personal\\s+loan|pre[-\\s]?approved\\s+loan|home\\s+loan|kyc\\s+(?:expired|suspended|blocked)|" +
                    "account\\s+will\\s+be\\s+(?:blocked|suspended|frozen)|pan\\s+card\\s+block)\\b",
            )

        private val OFFER_INTENT_REGEX =
            Regex("\\b(?:off|discount|cashback|save|offer|deal|sale|coupon|promo|voucher|free)\\b")

        private val COUPON_CODE_PATTERNS =
            listOf(
                Regex(
                    "(?i)\\b(?:use|apply|enter|with|using)\\s+(?:promo\\s+|coupon\\s+|voucher\\s+|offer\\s+)?code\\s*[:\\-\"']?\\s*([A-Z0-9]{4,18})\\b",
                ),
                Regex(
                    "(?i)\\b(?:promo|coupon|voucher|offer)\\s+code\\s*[:\\-\"']?\\s*([A-Z0-9]{4,18})\\b",
                ),
                Regex(
                    "(?i)\\bcode\\s*[:\\-]\\s*[\"\']?([A-Z0-9]{4,18})[\"\']?\\b",
                ),
            )

        private val CODE_STOPLIST =
            setOf(
                "CODE",
                "PROMO",
                "COUPON",
                "OFFER",
                "VALID",
                "TILL",
                "UNTIL",
                "TODAY",
                "TONIGHT",
                "ONLY",
                "APPLY",
                "FREE",
                "FLAT",
                "SAVE",
                "CASHBACK",
                "DISCOUNT",
                "ORDER",
                "ORDERS",
                "TERMS",
                "HTTP",
                "HTTPS",
                "CLICK",
                "HERE",
                "ABOVE",
                "MINIMUM",
            )

        private val PERCENT_UPTO_REGEX =
            Regex(
                "(?i)\\b(\\d{1,2})%\\s*(?:off|discount|cashback)\\s+(?:up\\s*to|upto)\\s*(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*)\\b",
            )
        private val FLAT_INR_OFF_REGEX =
            Regex(
                "(?i)\\b(flat|extra|instant|save)?\\s*(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*)\\s*(?:off|discount)\\b",
            )
        private val UPTO_INR_OFF_REGEX =
            Regex(
                "(?i)\\b(?:up\\s*to|upto)\\s*(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*)\\s*(?:off|discount|cashback)\\b",
            )
        private val PERCENT_CASHBACK_REGEX =
            Regex("(?i)\\b(\\d{1,2})%\\s*cashback\\b")
        private val FLAT_CASHBACK_INR_REGEX =
            Regex("(?i)\\b(?:flat\\s+|get\\s+)?(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*)\\s*cashback\\b")
        private val UPTO_PERCENT_OFF_REGEX =
            Regex("(?i)\\b(?:up\\s*to|upto)\\s*(\\d{1,2})%\\s*(?:off|discount)\\b")
        private val PERCENT_OFF_REGEX =
            Regex("(?i)\\b(\\d{1,2})%\\s*(?:off|discount)\\b")
        private val BOGO_REGEX =
            Regex("(?i)\\b(?:buy\\s*1\\s*get\\s*1|bogo)\\b")
        private val FREE_DELIVERY_REGEX =
            Regex("(?i)\\bfree\\s+delivery\\b")

        private val INDIAN_BRANDS =
            listOf(
                BrandDescriptor("swiggy", "Swiggy", listOf("SWIGGY", "SWIGY"), listOf("swiggy")),
                BrandDescriptor("zomato", "Zomato", listOf("ZOMATO", "ZOMTO"), listOf("zomato")),
                BrandDescriptor("myntra", "Myntra", listOf("MYNTRA", "MYNTR"), listOf("myntra")),
                BrandDescriptor("ajio", "Ajio", listOf("AJIO", "AJIOL"), listOf("ajio")),
                BrandDescriptor("bigbasket", "BigBasket", listOf("BIGBSK", "BGBSKT", "BBASKT"), listOf("bigbasket", "big basket")),
                BrandDescriptor("amazon", "Amazon", listOf("AMAZON", "AMZN"), listOf("amazon")),
                BrandDescriptor("flipkart", "Flipkart", listOf("FLPKRT", "FLIPKT"), listOf("flipkart")),
                BrandDescriptor("blinkit", "Blinkit", listOf("BLINKT", "BLNKIT"), listOf("blinkit")),
                BrandDescriptor("zepto", "Zepto", listOf("ZEPTO", "ZEPT"), listOf("zepto")),
                BrandDescriptor("nykaa", "Nykaa", listOf("NYKAA"), listOf("nykaa")),
                BrandDescriptor("dominos", "Domino's", listOf("DOMINO", "DOMNOS"), listOf("domino's", "dominos")),
                BrandDescriptor("uber", "Uber", listOf("UBER"), listOf("uber")),
                BrandDescriptor("ola", "Ola", listOf("OLACAB", "OLA"), listOf("ola cabs", "ola ride")),
                BrandDescriptor("makemytrip", "MakeMyTrip", listOf("MMTRIP", "MAKEMY"), listOf("makemytrip")),
                BrandDescriptor("bookmyshow", "BookMyShow", listOf("BMSHOW", "BKMYSH"), listOf("bookmyshow")),
                BrandDescriptor("pharmeasy", "PharmEasy", listOf("PHARME", "PHRMES"), listOf("pharmeasy")),
                BrandDescriptor("tata_1mg", "Tata 1mg", listOf("TATA1M", "ONE1MG", "1MG"), listOf("1mg", "tata 1mg")),
                BrandDescriptor("lenskart", "Lenskart", listOf("LENSKT", "LNSKRT"), listOf("lenskart")),
                BrandDescriptor("meesho", "Meesho", listOf("MEESHO"), listOf("meesho")),
                BrandDescriptor("paytm", "Paytm", listOf("PAYTM"), listOf("paytm")),
                BrandDescriptor("phonepe", "PhonePe", listOf("PHONPE", "PHNEPE"), listOf("phonepe")),
                BrandDescriptor("cred", "CRED", listOf("CRED"), listOf("cred")),
            )

        private val BRAND_BY_NORMALIZED: Map<String, BrandDescriptor> =
            INDIAN_BRANDS.associateBy { it.normalized }

        private val HEADER_BRAND_MATCHER: AsciiAhoCorasickMatcher =
            AsciiAhoCorasickMatcher
                .Builder()
                .apply {
                    for (brand in INDIAN_BRANDS) {
                        addPatterns(brand.normalized, *brand.headerTokens.toTypedArray())
                    }
                }.build()

        private val BODY_BRAND_MATCHER: AsciiAhoCorasickMatcher =
            AsciiAhoCorasickMatcher
                .Builder()
                .apply {
                    for (brand in INDIAN_BRANDS) {
                        val priority = addValue(brand.normalized)
                        for (token in brand.bodyTokens) {
                            addPattern(priority, token, requireWordBoundary = true)
                        }
                    }
                }.build()

        private val KNOWN_MERCHANT_KEYS = BRAND_BY_NORMALIZED.keys
    }
}
