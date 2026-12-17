package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mysmsapp.privatesms.intelligence.extractors.ExtractedCoupon
import java.util.UUID

object ExtractedOfferStatus {
    const val ACTIVE = "ACTIVE"
    const val USED = "USED"
    const val DISMISSED = "DISMISSED"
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
        Index(value = ["expiry_epoch_millis"]),
        Index(value = ["merchant_normalized"]),
        Index(
            value = ["expiry_epoch_millis", "received_at_epoch_millis"],
            orders = [Index.Order.ASC, Index.Order.DESC],
        ),
        Index(value = ["received_at_epoch_millis"]),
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
) {
    companion object {
        fun deterministicOfferId(
            sourceSmsId: String,
            couponCode: String?,
        ): String {
            val seed = "privatesms:offer:$sourceSmsId:${couponCode.orEmpty()}"
            return UUID.nameUUIDFromBytes(seed.toByteArray()).toString()
        }

        fun fromExtracted(
            coupon: ExtractedCoupon,
            sourceBodyPreview: String,
            receivedAtEpochMillis: Long,
            nowEpochMillis: Long,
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
            )
    }
}
