package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1319OfferSuppressionAndOrderingTest {
    private lateinit var db: PrivateSmsDatabase
    private val nowMillis = 1_800_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `observeVisibleOffers prioritizes active unexpired and active no-expiry before used and expired under limit`() =
        runTest {
            val smsIds = mutableListOf<String>()
            val offers = mutableListOf<ExtractedOfferEntity>()
            for (i in 1..300) {
                val usedSmsId = "sms:used-$i"
                smsIds += usedSmsId
                offers +=
                    sampleOffer(
                        offerId = "off-used-$i",
                        sourceSmsId = usedSmsId,
                        expiry = nowMillis + 50_000L + i,
                    ).copy(status = ExtractedOfferStatus.USED)

                val expiredSmsId = "sms:exp-$i"
                smsIds += expiredSmsId
                offers +=
                    sampleOffer(
                        offerId = "off-exp-$i",
                        sourceSmsId = expiredSmsId,
                        expiry = nowMillis - 50_000L - i,
                    ).copy(status = ExtractedOfferStatus.ACTIVE)
            }
            for (i in 1..5) {
                val id = "sms:act-exp-$i"
                smsIds += id
                offers +=
                    sampleOffer(
                        offerId = "off-act-exp-$i",
                        sourceSmsId = id,
                        expiry = nowMillis + 10_000L * i,
                    )
            }
            for (i in 1..10) {
                val id = "sms:act-noexp-$i"
                smsIds += id
                offers +=
                    sampleOffer(
                        offerId = "off-act-noexp-$i",
                        sourceSmsId = id,
                        expiry = null,
                    ).copy(receivedAtEpochMillis = nowMillis + i * 1_000L)
            }

            seedPromoSmsRows(smsIds)
            db.extractedOfferDao().upsertAll(offers)

            val visible = db.extractedOfferDao().observeVisibleOffers(nowMillis = nowMillis, limit = 500).first()
            assertEquals(500, visible.size)

            val firstFive = visible.take(5).map { it.offerId }
            assertEquals(
                listOf("off-act-exp-1", "off-act-exp-2", "off-act-exp-3", "off-act-exp-4", "off-act-exp-5"),
                firstFive,
            )
            val nextTen = visible.drop(5).take(10).map { it.offerId }
            assertEquals(
                (10 downTo 1).map { "off-act-noexp-$it" },
                nextTen,
            )
            assertTrue(visible.drop(15).take(300).all { it.status == ExtractedOfferStatus.USED })
        }

    @Test
    @Suppress("LongMethod")
    fun `OFFER_NOT_SUPPRESSED_SQL excludes spam audits, vaulted threads or senders, and enabled SENDER or HEADER block rules`() =
        runTest {
            val smsIds = listOf("sms:201", "sms:202", "sms:203", "sms:204", "sms:205", "sms:206", "sms:207")
            seedPromoSmsRows(smsIds)

            val offers =
                listOf(
                    sampleOffer("off-clean", "sms:201", expiry = nowMillis + 10_000L, isSaved = true)
                        .copy(
                            senderAddress = "VM-CLEAN-P",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("VM-CLEAN-P"),
                            sourceThreadId = 10L,
                        ),
                    sampleOffer("off-spam-audit", "sms:202", expiry = nowMillis + 20_000L, isSaved = true)
                        .copy(
                            senderAddress = "VM-SPAM-P",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("VM-SPAM-P"),
                            sourceThreadId = 11L,
                        ),
                    sampleOffer("off-vault-thread", "sms:203", expiry = nowMillis + 30_000L, isSaved = true)
                        .copy(
                            senderAddress = "VM-VTHREAD-P",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("VM-VTHREAD-P"),
                            sourceThreadId = 99L,
                        ),
                    sampleOffer("off-vault-sender", "sms:204", expiry = nowMillis + 40_000L, isSaved = true)
                        .copy(
                            senderAddress = "VM-VSENDER-P",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("VM-VSENDER-P"),
                            sourceThreadId = 12L,
                        ),
                    sampleOffer("off-block-sender", "sms:205", expiry = nowMillis + 50_000L, isSaved = true)
                        .copy(
                            senderAddress = "+919999888877",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("+919999888877"),
                            sourceThreadId = 13L,
                        ),
                    sampleOffer("off-block-header", "sms:206", expiry = nowMillis + 60_000L, isSaved = true)
                        .copy(
                            senderAddress = "AX-BLKME-P",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("AX-BLKME-P"),
                            sourceThreadId = 14L,
                        ),
                    sampleOffer("off-disabled-rule", "sms:207", expiry = nowMillis + 70_000L, isSaved = true)
                        .copy(
                            senderAddress = "AX-PAUSED-P",
                            normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey("AX-PAUSED-P"),
                            sourceThreadId = 15L,
                        ),
                )
            db.extractedOfferDao().upsertAll(offers)

            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO classification_audit_records (" +
                    "messageId, category, customFolderName, labelsCsv, transactionScore, promotionScore, " +
                    "confidence, traiSuffix, traiPriorWeight, winningRuleId, rulePackVersion, normalizedTemplateHash, " +
                    "visibleInAllMessages, passbookEligible, phishingFlagged, evaluatedAtEpochMs" +
                    ") VALUES ('sms:202', 'SPAM', NULL, 'SPAM', 0.0, 0.9, 0.95, 'P', 0.5, 'rule-1', 'v1', 'hash', 0, 0, 0, $nowMillis)",
            )

            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 99L,
                    normalizedAddressKey = "other-sender",
                    lockedAtMillis = nowMillis,
                ),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 500L,
                    normalizedAddressKey = ExtractedOfferEntity.normalizeSenderKey("VM-VSENDER-P")!!,
                    lockedAtMillis = nowMillis,
                ),
            )

            val blockedSenderKey = ExtractedOfferEntity.normalizeSenderKey("+919999888877")!!
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "blk-sender",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = blockedSenderKey,
                    normalizedPattern = blockedSenderKey,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                    isEnabled = true,
                ),
            )
            val blockedHeaderKey = ExtractedOfferEntity.normalizeSenderKey("AX-BLKME-P")!!
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "blk-header",
                    ruleType = BlockRuleType.HEADER.name,
                    pattern = "AX-BLKME-P",
                    normalizedPattern = blockedHeaderKey,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                    isEnabled = true,
                ),
            )
            val pausedHeaderKey = ExtractedOfferEntity.normalizeSenderKey("AX-PAUSED-P")!!
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "blk-paused",
                    ruleType = BlockRuleType.HEADER.name,
                    pattern = "AX-PAUSED-P",
                    normalizedPattern = pausedHeaderKey,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                    isEnabled = false,
                ),
            )

            val expected = listOf("off-clean", "off-disabled-rule")
            val dao = db.extractedOfferDao()
            assertEquals(expected, dao.observeVisibleOffers(nowMillis = nowMillis, limit = 50).first().map { it.offerId })
            assertEquals(expected, dao.observeOffers(limit = 50).first().map { it.offerId })
            assertEquals(expected, dao.getAllOffersSnapshot().map { it.offerId })
            assertEquals(expected, dao.getSavedOffersSnapshot().map { it.offerId })
            assertEquals(expected, dao.getByIds(offers.map { it.offerId }).map { it.offerId })
            assertNotNull(dao.getById("off-clean"))
            assertNotNull(dao.getById("off-disabled-rule"))
            assertNull(dao.getById("off-spam-audit"))
            assertNull(dao.getById("off-vault-thread"))
            assertNull(dao.getById("off-vault-sender"))
            assertNull(dao.getById("off-block-sender"))
            assertNull(dao.getById("off-block-header"))
        }

    @Test
    fun `getOfferMatchCandidates returns ACTIVE, USED, DISMISSED, and expired offers for redemption reconciliation`() =
        runTest {
            val smsIds = listOf("sms:m1", "sms:m2", "sms:m3", "sms:m4")
            seedPromoSmsRows(smsIds)
            val offers =
                listOf(
                    sampleOffer("off-m-active", "sms:m1", expiry = nowMillis + 10_000L).copy(status = ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-m-used", "sms:m2", expiry = nowMillis + 20_000L).copy(status = ExtractedOfferStatus.USED),
                    sampleOffer("off-m-dismissed", "sms:m3", expiry = nowMillis + 30_000L).copy(status = ExtractedOfferStatus.DISMISSED),
                    sampleOffer("off-m-expired", "sms:m4", expiry = nowMillis - 10_000L).copy(status = ExtractedOfferStatus.ACTIVE),
                )
            db.extractedOfferDao().upsertAll(offers)

            val candidates =
                db
                    .extractedOfferDao()
                    .getOfferMatchCandidates()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(
                setOf("sms:m1", "sms:m2", "sms:m3", "sms:m4"),
                candidates,
            )
        }

    private suspend fun seedPromoSmsRows(smsIds: List<String>) {
        db.passbookDao().upsertSmsMessages(
            smsIds.mapIndexed { idx, id ->
                SmsMessageMetaEntity(
                    smsId = id,
                    senderAddress = "VM-SWIGGY-P",
                    previewBody = "Promo SMS #$idx with code SAVE50",
                    timestampEpochMillis = nowMillis + idx,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                )
            },
        )
    }

    private fun sampleOffer(
        offerId: String,
        sourceSmsId: String,
        expiry: Long?,
        isSaved: Boolean = false,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            couponCode = "SAVE50",
            discountSummary = "Flat Rs.50 off",
            expiryEpochMillis = expiry,
            confidence = 0.95f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Secret promo body for $sourceSmsId",
            receivedAtEpochMillis = nowMillis,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
            category = ExtractedOfferCategory.FOOD,
            isSaved = isSaved,
            savedAtEpochMillis = if (isSaved) nowMillis else null,
            dealUrl = "https://swiggy.com/deal/$offerId",
        )
}
