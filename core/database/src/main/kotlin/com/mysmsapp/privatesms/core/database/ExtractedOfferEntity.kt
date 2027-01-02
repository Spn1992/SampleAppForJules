package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.intelligence.extractors.ExtractedCoupon
import java.util.UUID

object ExtractedOfferStatus {
    const val ACTIVE = "ACTIVE"
    const val USED = "USED"
    const val DISMISSED = "DISMISSED"
}

object ExtractedOfferCategory {
    const val FOOD = "FOOD"
    const val GROCERY = "GROCERY"
    const val SHOPPING = "SHOPPING"
    const val TRAVEL = "TRAVEL"
    const val ENTERTAINMENT = "ENTERTAINMENT"
    const val HEALTH = "HEALTH"
    const val FINANCE = "FINANCE"
    const val OTHER = "OTHER"

    val KNOWN_MERCHANT_CATEGORIES: Map<String, String> =
        mapOf(
            "swiggy" to FOOD,
            "zomato" to FOOD,
            "dominos" to FOOD,
            "bigbasket" to GROCERY,
            "blinkit" to GROCERY,
            "zepto" to GROCERY,
            "myntra" to SHOPPING,
            "ajio" to SHOPPING,
            "amazon" to SHOPPING,
            "flipkart" to SHOPPING,
            "nykaa" to SHOPPING,
            "lenskart" to SHOPPING,
            "meesho" to SHOPPING,
            "uber" to TRAVEL,
            "ola" to TRAVEL,
            "makemytrip" to TRAVEL,
            "bookmyshow" to ENTERTAINMENT,
            "pharmeasy" to HEALTH,
            "tata_1mg" to HEALTH,
            "paytm" to FINANCE,
            "phonepe" to FINANCE,
            "cred" to FINANCE,
        )

    fun forMerchant(merchantNormalized: String): String =
        KNOWN_MERCHANT_CATEGORIES[merchantNormalized.trim().lowercase(java.util.Locale.ROOT)] ?: OTHER
}

/**
 * Persisted promotional coupon/offer mined strictly on-device from local promotional SMS.
 * Cascade-deleted automatically when the parent `sms_message_meta` row is pruned, vaulted,
 * or moved to Recycle Bin.
 */
@Entity(
    tableName = "extracted_offers",
    foreignKeys = [
        ForeignKey(
            entity = SmsMessageMetaEntity::class,
            parentColumns = ["smsId"],
            childColumns = ["source_sms_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["source_sms_id"]),
        Index(value = ["status", "expiry_epoch_millis"]),
        Index(
            value = ["status", "expiry_epoch_millis", "received_at_epoch_millis"],
            orders = [Index.Order.ASC, Index.Order.ASC, Index.Order.DESC],
        ),
        Index(value = ["expiry_epoch_millis"]),
        Index(value = ["merchant_normalized"]),
        Index(
            value = ["expiry_epoch_millis", "received_at_epoch_millis"],
            orders = [Index.Order.ASC, Index.Order.DESC],
        ),
        Index(value = ["received_at_epoch_millis"]),
        Index(value = ["category"]),
        Index(value = ["is_saved", "saved_at_epoch_millis"]),
        Index(value = ["source_thread_id"]),
        Index(value = ["normalized_sender_key"]),
    ],
)
data class ExtractedOfferEntity(
    @PrimaryKey
    @ColumnInfo(name = "offer_id")
    val offerId: String,
    @ColumnInfo(name = "source_sms_id")
    val sourceSmsId: String,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "merchant_normalized")
    val merchantNormalized: String,
    @ColumnInfo(name = "merchant_display_name")
    val merchantDisplayName: String,
    @ColumnInfo(name = "coupon_code")
    val couponCode: String?,
    @ColumnInfo(name = "discount_summary")
    val discountSummary: String,
    @ColumnInfo(name = "expiry_epoch_millis")
    val expiryEpochMillis: Long?,
    @ColumnInfo(name = "confidence")
    val confidence: Float,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "source_body_preview")
    val sourceBodyPreview: String,
    @ColumnInfo(name = "received_at_epoch_millis")
    val receivedAtEpochMillis: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "category", defaultValue = "'OTHER'")
    val category: String = ExtractedOfferCategory.OTHER,
    @ColumnInfo(name = "is_saved", defaultValue = "0")
    val isSaved: Boolean = false,
    @ColumnInfo(name = "saved_at_epoch_millis")
    val savedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "deal_url")
    val dealUrl: String? = null,
    @ColumnInfo(name = "source_thread_id")
    val sourceThreadId: Long? = null,
    @ColumnInfo(name = "normalized_sender_key")
    val normalizedSenderKey: String? = null,
) {
    companion object {
        fun normalizeSenderKey(senderAddress: String?): String? = SenderAddressNormalizer.DEFAULT.normalize(senderAddress).ifBlank { null }

        fun deterministicOfferId(
            sourceSmsId: String,
            couponCode: String?,
        ): String {
            val seed = "privatesms:offer:$sourceSmsId:${couponCode.orEmpty()}"
            return UUID.nameUUIDFromBytes(seed.toByteArray()).toString()
        }

        @Suppress("LongParameterList")
        fun fromExtracted(
            coupon: ExtractedCoupon,
            sourceBodyPreview: String,
            receivedAtEpochMillis: Long,
            nowEpochMillis: Long,
            dealUrl: String? = null,
            sourceThreadId: Long? = null,
        ): ExtractedOfferEntity =
            ExtractedOfferEntity(
                offerId = deterministicOfferId(coupon.sourceSmsId, coupon.couponCode),
                sourceSmsId = coupon.sourceSmsId,
                senderAddress = coupon.senderAddress,
                merchantNormalized = coupon.merchantNormalized,
                merchantDisplayName = coupon.merchantDisplayName,
                couponCode = coupon.couponCode,
                discountSummary = coupon.discountSummary,
                expiryEpochMillis = coupon.expiryEpochMillis,
                confidence = coupon.confidence,
                status = ExtractedOfferStatus.ACTIVE,
                sourceBodyPreview = sourceBodyPreview,
                receivedAtEpochMillis = receivedAtEpochMillis,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
                category = ExtractedOfferCategory.forMerchant(coupon.merchantNormalized),
                isSaved = false,
                savedAtEpochMillis = null,
                dealUrl = dealUrl,
                sourceThreadId = sourceThreadId,
                normalizedSenderKey = normalizeSenderKey(coupon.senderAddress),
            )
    }
}
