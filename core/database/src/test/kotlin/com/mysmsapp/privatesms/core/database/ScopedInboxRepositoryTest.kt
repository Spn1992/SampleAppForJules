package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class ScopedInboxRepositoryTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `persisted Move to Promotions rules protect OTPs, security, balance, debits, and mandates while keeping all messages in All Messages`() =
        runTest {
            val seedLoanOffer =
                IncomingSms(
                    messageId = "msg-loan-seed",
                    sender = "AX-HDFCBK-S",
                    body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
                    timestampEpochMs = 1_764_925_320_000L,
                )

            // Create All non-OTP rule (broadest allowed user scope) to verify even the broadest scope never mutes bank alerts
            val savedRule =
                repository.applyMoveDecision(
                    anchorSms = seedLoanOffer,
                    targetCategory = SmsCategory.PROMOTIONS,
                    scope = RuleScope.ALL_NON_OTP,
                )
            assertNotNull(savedRule)

            val subsequentStream =
                listOf(
                    seedLoanOffer,
                    IncomingSms(
                        "msg-otp",
                        "AX-HDFCBK-S",
                        "671209 is your OTP for NetBanking login on 05-Dec-2026. Do not share.",
                        1_764_926_000_000L,
                    ),
                    IncomingSms(
                        "msg-sec",
                        "AX-HDFCBK-S",
                        "Security Alert: New device login detected on NetBanking on 05-Dec-2026.",
                        1_764_926_100_000L,
                    ),
                    IncomingSms(
                        "msg-bal",
                        "AX-HDFCBK-S",
                        "Available balance in your A/c XX1902 as on 05-Dec-2026 is INR 84,300.00.",
                        1_764_926_200_000L,
                    ),
                    IncomingSms(
                        "msg-mandate",
                        "AX-HDFCBK-S",
                        "Auto-debit mandate of Rs. 499.00 for YOUTUBE on A/c XX1902 will be executed on 09-Dec-2026.",
                        1_764_926_300_000L,
                    ),
                    IncomingSms(
                        "msg-debit",
                        "AX-HDFCBK-S",
                        "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                        1_764_926_400_000L,
                    ),
                    IncomingSms(
                        "msg-general-update",
                        "AX-HDFCBK-S",
                        "Your e-statement email preference has been updated.",
                        1_764_926_500_000L,
                    ),
                )

            val evaluated =
                repository.evaluateAndPersistBatch(
                    messages = subsequentStream,
                    persistDerivedLedger = true,
                )
            val byId = evaluated.associateBy { it.sms.messageId }

            assertEquals(SmsCategory.PROMOTIONS, byId.getValue("msg-loan-seed").decision.category)
            assertEquals(SmsCategory.PROMOTIONS, byId.getValue("msg-general-update").decision.category)

            assertEquals(SmsCategory.TRANSACTIONS, byId.getValue("msg-otp").decision.category)
            assertEquals(SmsCategory.TRANSACTIONS, byId.getValue("msg-sec").decision.category)
            assertEquals(SmsCategory.TRANSACTIONS, byId.getValue("msg-bal").decision.category)
            assertEquals(SmsCategory.TRANSACTIONS, byId.getValue("msg-mandate").decision.category)
            assertEquals(SmsCategory.TRANSACTIONS, byId.getValue("msg-debit").decision.category)

            // Constraint 3: Every message stays reachable in All Messages
            assertEquals(7, filterAllMessagesView(evaluated).size)
            assertEquals(7, db.classificationAuditDao().getAllReachableInAllMessages().size)

            // Passbook contains ONLY the single verified card debit
            val passbookTransactions = db.getAllPassbookTransactions()
            assertEquals(1, passbookTransactions.size)
            assertEquals("msg-debit", passbookTransactions.single().sourceSmsId)
            assertEquals(1_845_000L, passbookTransactions.single().amountPaise)

            // Constraint 4: Audit & rule rows and diagnostic logs never contain raw SMS bodies, OTPs, or rupee amounts
            val rawRuleEntities = db.scopedMoveRuleDao().getAllRules()
            for (ruleEntity in rawRuleEntities) {
                val serialized = ruleEntity.toString()
                assertFalse(serialized.contains("5,00,000"))
                assertFalse(serialized.contains("Pre-approved"))
                assertEquals(64, ruleEntity.normalizedTemplateHash.length)
            }

            val logDump = repository.diagnosticLogger.formattedLines().joinToString("\n")
            assertFalse(logDump.contains("671209"))
            assertFalse(logDump.contains("18,450.00"))
            assertFalse(logDump.contains("5,00,000"))
            assertTrue(logDump.contains("tplHash="))
        }

    @Test
    fun `evaluateAndPersistBatch cleans non-transaction rows with chunked batch deletion while preserving valid transactions`() =
        runTest {
            val debitMsg =
                IncomingSms(
                    messageId = "sms:debit-1",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 used for INR 2,500.00 at SWIGGY on 05-Dec-2026.",
                    timestampEpochMs = 1_764_926_000_000L,
                )
            val staleTxnMsg =
                IncomingSms(
                    messageId = "sms:stale-1",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 used for INR 1,200.00 at ZOMATO on 05-Dec-2026.",
                    timestampEpochMs = 1_764_926_100_000L,
                )

            // First persist both transactions
            repository.evaluateAndPersistBatch(
                messages = listOf(debitMsg, staleTxnMsg),
                persistDerivedLedger = true,
            )
            assertEquals(2, db.getAllPassbookTransactions().size)

            // Now build a large batch (> 200 non-transaction messages so chunking executes multiple chunks)
            // where stale-1 has a non-transactional body and debit-1 remains valid
            val largeBatch =
                buildList {
                    add(debitMsg)
                    add(staleTxnMsg.copy(body = "Thank you for visiting our website."))
                    for (i in 1..450) {
                        add(
                            IncomingSms(
                                messageId = "sms:chat-$i",
                                sender = "+919876543210",
                                body = "Regular personal chat message #$i",
                                timestampEpochMs = 1_764_927_000_000L + i * 1_000L,
                            ),
                        )
                    }
                }

            val evaluated =
                repository.evaluateAndPersistBatch(
                    messages = largeBatch,
                    persistDerivedLedger = true,
                )
            assertEquals(452, evaluated.size)

            val remainingTxns = db.getAllPassbookTransactions()
            assertEquals(1, remainingTxns.size)
            assertEquals("sms:debit-1", remainingTxns.single().sourceSmsId)
            assertEquals(250_000L, remainingTxns.single().amountPaise)
        }

    @Test
    fun `evaluateAndPersistBatch preserves paired and merged Passbook transactions in full and delta batches`() =
        runTest {
            val primaryDebitSms =
                IncomingSms(
                    messageId = "sms:dup-debit-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 2,500.00 debited from HDFC Bank A/c XX1234 to VPA swiggy@axis on 05-Dec-2026. " +
                            "UPI Ref 632911223344. Avl Bal: INR 42,351.00.",
                    timestampEpochMs = 1_764_926_000_000L,
                )
            val duplicateDebitSms =
                IncomingSms(
                    messageId = "sms:dup-debit-2",
                    sender = "AX-HDFCBK-S",
                    body =
                        "Alert: Rs. 2,500.00 debited from HDFC Bank A/c XX1234 via UPI to swiggy@axis on 05-Dec-2026. " +
                            "UPI Ref 632911223344.",
                    timestampEpochMs = 1_764_926_030_000L,
                )

            // Both messages in one batch: PassbookLedgerEngine merges them with sourceSmsId=dup-debit-1, pairedSourceSmsId=dup-debit-2
            repository.evaluateAndPersistBatch(
                messages = listOf(primaryDebitSms, duplicateDebitSms),
                persistDerivedLedger = true,
            )

            val persistedAfterMerge = db.getAllPassbookTransactions()
            assertEquals(1, persistedAfterMerge.size)
            assertEquals("sms:dup-debit-1", persistedAfterMerge.single().sourceSmsId)
            assertEquals("sms:dup-debit-2", persistedAfterMerge.single().pairedSourceSmsId)

            // Delta batch re-evaluating only the secondary paired SMS as a non-transaction must NOT delete the primary transaction
            repository.evaluateAndPersistBatch(
                listOf(
                    duplicateDebitSms.copy(body = "Thank you for banking with HDFC Bank."),
                ),
            )

            val persistedAfterDelta = db.getAllPassbookTransactions()
            assertEquals(1, persistedAfterDelta.size)
            assertEquals("sms:dup-debit-1", persistedAfterDelta.single().sourceSmsId)
            assertEquals("sms:dup-debit-2", persistedAfterDelta.single().pairedSourceSmsId)
        }

    @Test
    @Suppress("LongMethod")
    fun `personal-number phishing SMS is enriched with phishingBanner and excluded from Passbook and Offers across re-evaluation`() =
        runTest {
            val nowMs = 1_764_930_000_000L
            val personalFinancialPhish =
                IncomingSms(
                    messageId = "sms:phish-fin-1",
                    sender = "+919876543210",
                    body =
                        "INR 4,999.00 debited from HDFC Bank A/c XX4821 via UPI Ref 634011223344. " +
                            "Your bank account will be blocked today. Update KYC immediately at http://bit.ly/hdfc-kyc-fix",
                    timestampEpochMs = nowMs - 10_000L,
                )
            val personalOfferPhish =
                IncomingSms(
                    messageId = "sms:phish-offer-1",
                    sender = "+919811122233",
                    body =
                        "HDFC Bank reward: Flat Rs.500 off! Use code CLAIM500. " +
                            "Verify your PAN immediately at http://bit.ly/claim-now or account will be suspended.",
                    timestampEpochMs = nowMs - 5_000L,
                )
            val promoOtpPhish =
                IncomingSms(
                    messageId = "sms:phish-promo-otp-1",
                    sender = "VK-FAKEBK-P",
                    body =
                        "URGENT: 492817 is your OTP to reactivate suspended account. " +
                            "Rs. 49,999 debited from A/c XX1234. Verify at bit.ly/kyc-fix",
                    timestampEpochMs = nowMs - 2_000L,
                )

            // 1. Rule evaluation must attach phishingBanner, set passbookEligible = false,
            //    and persist enriched audit records for downstream retention/Passbook/Offer queries
            val readOnlyDecisions =
                repository.evaluateBatchWithPersistedRules(
                    listOf(personalFinancialPhish, personalOfferPhish, promoOtpPhish),
                )
            val readOnlyFin = readOnlyDecisions.getValue("sms:phish-fin-1")
            assertNotNull(readOnlyFin.phishingBanner)
            assertFalse(readOnlyFin.passbookEligible)
            assertEquals("Blocked from Passbook (phishing guard)", readOnlyFin.whyIsThisHere.passbookNote)
            assertTrue(readOnlyFin.visibleInAllMessages)
            val preFinAudit = db.classificationAuditDao().getByMessageId("sms:phish-fin-1")!!
            assertTrue(preFinAudit.phishingFlagged)
            assertFalse(preFinAudit.passbookEligible)

            val readOnlyOffer = readOnlyDecisions.getValue("sms:phish-offer-1")
            assertNotNull(readOnlyOffer.phishingBanner)
            assertFalse(readOnlyOffer.passbookEligible)
            assertTrue(readOnlyOffer.visibleInAllMessages)
            val preOfferAudit = db.classificationAuditDao().getByMessageId("sms:phish-offer-1")!!
            assertTrue(preOfferAudit.phishingFlagged)
            assertFalse(preOfferAudit.passbookEligible)

            val readOnlyPromoOtpPhish = readOnlyDecisions.getValue("sms:phish-promo-otp-1")
            assertNotNull(readOnlyPromoOtpPhish.phishingBanner)
            assertFalse(readOnlyPromoOtpPhish.passbookEligible)
            assertFalse(MessageLabel.OTP in readOnlyPromoOtpPhish.labels)

            // 2. Persisted evaluation must persist phishingFlagged = true, passbookEligible = false,
            //    keep messages visible in All Messages, and exclude them from Passbook and Offers
            val evaluated =
                repository.evaluateAndPersistBatch(
                    messages = listOf(personalFinancialPhish, personalOfferPhish),
                    nowEpochMs = nowMs,
                )
            val byId = evaluated.associateBy { it.sms.messageId }
            assertNotNull(byId.getValue("sms:phish-fin-1").decision.phishingBanner)
            assertFalse(byId.getValue("sms:phish-fin-1").decision.passbookEligible)
            assertEquals(
                "Blocked from Passbook (phishing guard)",
                byId
                    .getValue("sms:phish-fin-1")
                    .decision.whyIsThisHere.passbookNote,
            )
            assertNull(byId.getValue("sms:phish-fin-1").financialTransaction)

            assertNotNull(byId.getValue("sms:phish-offer-1").decision.phishingBanner)
            assertFalse(byId.getValue("sms:phish-offer-1").decision.passbookEligible)
            assertEquals(2, filterAllMessagesView(evaluated).size)

            val finAudit = db.classificationAuditDao().getByMessageId("sms:phish-fin-1")!!
            assertTrue(finAudit.phishingFlagged)
            assertFalse(finAudit.passbookEligible)
            assertTrue(finAudit.visibleInAllMessages)

            val offerAudit = db.classificationAuditDao().getByMessageId("sms:phish-offer-1")!!
            assertTrue(offerAudit.phishingFlagged)
            assertFalse(offerAudit.passbookEligible)
            assertTrue(offerAudit.visibleInAllMessages)

            assertTrue(db.getAllPassbookTransactions().isEmpty())
            assertTrue(db.passbookDao().getFinancialEligibleMessagesSnapshot().isEmpty())
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().isEmpty())

            // 3. Re-evaluating after a move rule change must NOT strip phishingBanner or re-admit to Passbook/Offers
            repository.applyMoveDecision(
                anchorSms = personalOfferPhish,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = nowMs + 1_000L,
            )
            val reEvaluated =
                repository.evaluateAndPersistBatch(
                    messages = listOf(personalFinancialPhish, personalOfferPhish),
                    nowEpochMs = nowMs + 2_000L,
                )
            val reById = reEvaluated.associateBy { it.sms.messageId }
            assertNotNull(reById.getValue("sms:phish-fin-1").decision.phishingBanner)
            assertFalse(reById.getValue("sms:phish-fin-1").decision.passbookEligible)
            assertNotNull(reById.getValue("sms:phish-offer-1").decision.phishingBanner)
            assertFalse(reById.getValue("sms:phish-offer-1").decision.passbookEligible)
            assertTrue(db.classificationAuditDao().getByMessageId("sms:phish-offer-1")!!.phishingFlagged)
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().isEmpty())
            assertTrue(db.passbookDao().getFinancialEligibleMessagesSnapshot().isEmpty())
        }

    @Test
    fun `OTP enrichment adds and preserves MessageLabel OTP across re-evaluation and move-rule updates`() =
        runTest {
            val nowMs = 1_764_931_000_000L
            val personalOtpSms =
                IncomingSms(
                    messageId = "sms:otp-personal-1",
                    sender = "+919876543210",
                    body = "Use 482910 as your one-time verification code.",
                    timestampEpochMs = nowMs - 2_000L,
                )

            // Rule evaluation adds MessageLabel.OTP and persists enriched audit record for retention cleanup
            val readOnly = repository.evaluateBatchWithPersistedRules(listOf(personalOtpSms))
            assertTrue(MessageLabel.OTP in readOnly.getValue("sms:otp-personal-1").labels)
            val preOtpAudit = db.classificationAuditDao().getByMessageId("sms:otp-personal-1")!!
            assertTrue(preOtpAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))

            // Initial persisted evaluation stores OTP in labelsCsv
            val initial = repository.evaluateAndPersistBatch(listOf(personalOtpSms), nowEpochMs = nowMs)
            assertTrue(MessageLabel.OTP in initial.single().decision.labels)
            val initialAudit = db.classificationAuditDao().getByMessageId("sms:otp-personal-1")!!
            assertTrue(initialAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))

            // Move-rule update + re-evaluation must preserve MessageLabel.OTP in decision and Room audit row
            repository.applyMoveDecision(
                anchorSms = personalOtpSms,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = nowMs + 1_000L,
            )
            val afterMove = repository.evaluateAndPersistBatch(listOf(personalOtpSms), nowEpochMs = nowMs + 2_000L)
            assertTrue(MessageLabel.OTP in afterMove.single().decision.labels)
            val updatedAudit = db.classificationAuditDao().getByMessageId("sms:otp-personal-1")!!
            assertTrue(updatedAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))
            assertTrue(updatedAudit.visibleInAllMessages)
        }

    @Test
    fun `benign financial, offer, and outbound-style personal messages preserve existing behavior`() =
        runTest {
            val nowMs = 1_764_932_000_000L
            val benignDebit =
                IncomingSms(
                    messageId = "sms:benign-debit-1",
                    sender = "AX-HDFCBK-T",
                    body = "INR 1,250.00 debited from HDFC Bank A/c XX4821 at SWIGGY via UPI Ref 634512345678.",
                    timestampEpochMs = nowMs - 3_000L,
                )
            val benignOffer =
                IncomingSms(
                    messageId = "sms:benign-offer-1",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMs = nowMs - 2_000L,
                )
            val outboundStylePersonal =
                IncomingSms(
                    messageId = "sms:outbound-chat-1",
                    sender = "+919876501234",
                    body = "Hey, I sent you the dinner split for Rs. 500 just now.",
                    timestampEpochMs = nowMs - 1_000L,
                )

            val evaluated =
                repository.evaluateAndPersistBatch(
                    messages = listOf(benignDebit, benignOffer, outboundStylePersonal),
                    nowEpochMs = nowMs,
                    extractInMemoryTransactions = true,
                )
            val byId = evaluated.associateBy { it.sms.messageId }

            // Benign financial debit remains eligible for Passbook and not flagged as phishing
            val debitDecision = byId.getValue("sms:benign-debit-1").decision
            assertNull(debitDecision.phishingBanner)
            assertTrue(debitDecision.passbookEligible)
            assertNotNull(byId.getValue("sms:benign-debit-1").financialTransaction)
            val debitAudit = db.classificationAuditDao().getByMessageId("sms:benign-debit-1")!!
            assertFalse(debitAudit.phishingFlagged)
            assertTrue(debitAudit.passbookEligible)
            assertEquals(listOf("sms:benign-debit-1"), db.passbookDao().getFinancialEligibleMessagesSnapshot().map { it.smsId })

            // Benign promotional offer remains extracted and not flagged as phishing
            val offerDecision = byId.getValue("sms:benign-offer-1").decision
            assertNull(offerDecision.phishingBanner)
            val offers = db.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(1, offers.size)
            assertEquals("sms:benign-offer-1", offers.single().sourceSmsId)
            assertEquals("SWIGGY150", offers.single().couponCode)

            // Outbound-style personal chat is not falsely flagged as phishing or OTP and stays in All Messages
            val chatDecision = byId.getValue("sms:outbound-chat-1").decision
            assertNull(chatDecision.phishingBanner)
            assertFalse(MessageLabel.OTP in chatDecision.labels)
            assertFalse(chatDecision.passbookEligible)
            assertTrue(chatDecision.visibleInAllMessages)
            assertEquals(3, filterAllMessagesView(evaluated).size)
        }

    @Test
    fun `outboundMessageIds skip local scam and OTP enrichment in batch evaluation`() =
        runTest {
            val nowMs = 1_764_933_000_000L
            val outboundKycReply =
                IncomingSms(
                    messageId = "sms:outbound-kyc-reply",
                    sender = "+919876543210",
                    body = "Please update your KYC at the bank branch, not by SMS.",
                    timestampEpochMs = nowMs - 3_000L,
                )
            val outboundOtpReply =
                IncomingSms(
                    messageId = "sms:outbound-otp-reply",
                    sender = "+919876543210",
                    body = "Use verification code B4N8Q2 to sign in. Valid for 5 minutes.",
                    timestampEpochMs = nowMs - 2_000L,
                )
            val inboundPhishing =
                IncomingSms(
                    messageId = "sms:inbound-phish-1",
                    sender = "+919876543210",
                    body =
                        "Urgent: Your SBI bank account KYC will be blocked today. " +
                            "Update your KYC now at http://bit.ly/fake-sbi-kyc",
                    timestampEpochMs = nowMs - 1_000L,
                )
            val outboundIds = setOf(outboundKycReply.messageId, outboundOtpReply.messageId)
            val batch = listOf(outboundKycReply, outboundOtpReply, inboundPhishing)

            val ruleEval =
                repository.evaluateBatchWithPersistedRules(
                    messages = batch,
                    outboundMessageIds = outboundIds,
                )
            assertNull(ruleEval.getValue(outboundKycReply.messageId).phishingBanner)
            assertFalse(MessageLabel.OTP in ruleEval.getValue(outboundKycReply.messageId).labels)
            assertNull(ruleEval.getValue(outboundOtpReply.messageId).phishingBanner)
            assertFalse(MessageLabel.OTP in ruleEval.getValue(outboundOtpReply.messageId).labels)
            assertNotNull(ruleEval.getValue(inboundPhishing.messageId).phishingBanner)

            val persisted =
                repository.evaluateAndPersistBatch(
                    messages = batch,
                    nowEpochMs = nowMs,
                    outboundMessageIds = outboundIds,
                )
            val byId = persisted.associateBy { it.sms.messageId }
            assertNull(byId.getValue(outboundKycReply.messageId).decision.phishingBanner)
            assertFalse(MessageLabel.OTP in byId.getValue(outboundKycReply.messageId).decision.labels)
            assertNull(byId.getValue(outboundOtpReply.messageId).decision.phishingBanner)
            assertFalse(MessageLabel.OTP in byId.getValue(outboundOtpReply.messageId).decision.labels)
            assertNotNull(byId.getValue(inboundPhishing.messageId).decision.phishingBanner)

            val outboundKycAudit = db.classificationAuditDao().getByMessageId(outboundKycReply.messageId)!!
            assertFalse(outboundKycAudit.phishingFlagged)
            assertFalse(outboundKycAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))

            val outboundOtpAudit = db.classificationAuditDao().getByMessageId(outboundOtpReply.messageId)!!
            assertFalse(outboundOtpAudit.phishingFlagged)
            assertFalse(outboundOtpAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))
        }

    @Test
    fun `applyMoveDecision SIMILAR_MESSAGES matches personal OTP messages using un-enriched intent labels`() =
        runTest {
            val nowMs = 1_764_934_000_000L
            val anchorOtp =
                IncomingSms(
                    messageId = "sms:sim-otp-1",
                    sender = "+919876543210",
                    body = "Use 482910 as your one-time verification code.",
                    timestampEpochMs = nowMs - 2_000L,
                )
            val similarOtp =
                IncomingSms(
                    messageId = "sms:sim-otp-2",
                    sender = "+919876543210",
                    body = "Use 913405 as your one-time verification code.",
                    timestampEpochMs = nowMs - 1_000L,
                )

            val savedRule =
                repository.applyMoveDecision(
                    anchorSms = anchorOtp,
                    targetCategory = SmsCategory.TRANSACTIONS,
                    scope = RuleScope.SIMILAR_MESSAGES,
                    nowEpochMs = nowMs,
                )
            assertNotNull(savedRule)
            assertFalse(MessageLabel.OTP in savedRule!!.intentLabels)

            val evaluated = repository.evaluateBatchWithPersistedRules(listOf(anchorOtp, similarOtp))
            val similarDecision = evaluated.getValue(similarOtp.messageId)
            assertEquals(SmsCategory.TRANSACTIONS, similarDecision.category)
            assertTrue(MessageLabel.OTP in similarDecision.labels)
        }

    @Test
    @Suppress("LongMethod")
    fun `evaluateAndPersistBatch does not overwrite existing reconciled account timestamps or balances`() =
        runTest {
            val baseTime = 1_764_935_000_000L
            val hourMs = 60L * 60L * 1000L
            val newerDebit =
                IncomingSms(
                    messageId = "sms:acct-newer",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 1,500.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                            "UPI Ref 634011229901. Avl Bal: INR 48,500.00.",
                    timestampEpochMs = baseTime + 2 * hourMs,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(newerDebit),
                nowEpochMs = baseTime + 2 * hourMs,
                persistDerivedLedger = true,
            )
            val initialAccount = db.passbookDao().getAccountsSnapshot().single()
            assertEquals(4_850_000L, initialAccount.reportedBalancePaise)
            assertEquals(baseTime + 2 * hourMs, initialAccount.lastSmsTimestampMillis)

            // Re-evaluating an older SMS without balance must NOT regress lastSmsTimestampMillis or wipe balance
            val olderDebitNoBalance =
                IncomingSms(
                    messageId = "sms:acct-older",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 250.00 debited from HDFC Bank A/c XX4821 to Zomato via UPI. " +
                            "UPI Ref 634011229902.",
                    timestampEpochMs = baseTime,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(olderDebitNoBalance),
                nowEpochMs = baseTime + 3 * hourMs,
                persistDerivedLedger = true,
            )

            val persistedAccount = db.passbookDao().getAccountsSnapshot().single()
            assertEquals(4_850_000L, persistedAccount.reportedBalancePaise)
            assertEquals(baseTime + 2 * hourMs, persistedAccount.lastSmsTimestampMillis)
            assertEquals("sms:acct-newer", persistedAccount.lastSmsId)

            // Opt-in persistDerivedLedger = false persists sms_message_meta & audit without writing derived tables
            val thirdSms =
                IncomingSms(
                    messageId = "sms:acct-meta-only",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 500.00 debited from ICICI Bank A/c XX7788 to Uber via UPI. " +
                            "UPI Ref 634011229903. Avl Bal: INR 12,000.00.",
                    timestampEpochMs = baseTime + 4 * hourMs,
                )
            val evalMetaOnly =
                repository.evaluateAndPersistBatch(
                    messages = listOf(thirdSms),
                    nowEpochMs = baseTime + 4 * hourMs,
                    persistDerivedLedger = false,
                )
            assertNull(evalMetaOnly.single().financialTransaction)
            assertNotNull(db.passbookDao().getSmsById("sms:acct-meta-only"))
            assertNotNull(db.classificationAuditDao().getByMessageId("sms:acct-meta-only"))
            assertTrue(
                "persistDerivedLedger=false must not write unreconciled accounts",
                db.passbookDao().getAccountsSnapshot().none { it.last4 == "7788" },
            )
            assertTrue(
                "persistDerivedLedger=false must not write derived transactions",
                db.passbookDao().getTransactionsSnapshot().none { it.sourceSmsId == "sms:acct-meta-only" },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `non-transaction demotions prune smart_reminders and delete orphaned or recompute surviving accounts`() =
        runTest {
            val baseTime = 1_764_936_000_000L
            val hourMs = 60L * 60L * 1000L
            val mandateSms =
                IncomingSms(
                    messageId = "sms:demote-mandate",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 will be debited from HDFC Bank A/c XX9101 on 10-Dec-2026 " +
                            "for Netflix AutoPay mandate. UMN: nf9101@hdfcbank.",
                    timestampEpochMs = baseTime,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(mandateSms),
                nowEpochMs = baseTime,
                persistDerivedLedger = true,
            )
            assertEquals(1, db.passbookDao().getTransactionsSnapshot().size)
            assertEquals(1, db.passbookDao().getAccountsSnapshot().size)
            assertEquals(1, db.passbookDao().getRemindersSnapshot().size)

            // Demote the mandate SMS to a non-transaction -> transaction, smart_reminder, AND orphaned account must be pruned
            repository.evaluateAndPersistBatch(
                listOf(mandateSms.copy(body = "Thank you for contacting HDFC Bank support.")),
                nowEpochMs = baseTime + hourMs,
                persistDerivedLedger = true,
            )
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(db.passbookDao().getRemindersSnapshot().isEmpty())
            assertTrue(db.passbookDao().getAccountsSnapshot().isEmpty())

            // Now test surviving account recomputation: two transactions on the same account, demote the newer one
            val olderDebit =
                IncomingSms(
                    messageId = "sms:survive-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 1,000.00 debited from HDFC Bank A/c XX9102 to Swiggy via UPI. " +
                            "UPI Ref 634011229911. Avl Bal: INR 50,000.00.",
                    timestampEpochMs = baseTime,
                )
            val newerDebit =
                IncomingSms(
                    messageId = "sms:survive-2",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 2,000.00 debited from HDFC Bank A/c XX9102 to Zomato via UPI. " +
                            "UPI Ref 634011229912. Avl Bal: INR 48,000.00.",
                    timestampEpochMs = baseTime + hourMs,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(olderDebit, newerDebit),
                nowEpochMs = baseTime + hourMs,
                persistDerivedLedger = true,
            )
            val accountBeforeDemotion = db.passbookDao().getAccountsSnapshot().single()
            assertEquals(4_800_000L, accountBeforeDemotion.reportedBalancePaise)
            assertEquals("sms:survive-2", accountBeforeDemotion.lastSmsId)

            // Demote newerDebit -> account must survive and be recomputed back to olderDebit's balance & timestamp
            repository.evaluateAndPersistBatch(
                listOf(newerDebit.copy(body = "Regular informational message without transaction.")),
                nowEpochMs = baseTime + 2 * hourMs,
                persistDerivedLedger = true,
            )
            val accountAfterDemotion = db.passbookDao().getAccountsSnapshot().single()
            assertEquals(5_000_000L, accountAfterDemotion.reportedBalancePaise)
            assertEquals(baseTime, accountAfterDemotion.lastSmsTimestampMillis)
            assertEquals("sms:survive-1", accountAfterDemotion.lastSmsId)
        }

    @Test
    @Suppress("LongMethod")
    fun `targeted rematerialization preserves parity across moves, deletes, and folder edits for DLT, 140-series, and passbook`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val fullScanDb = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val now = 1_796_000_000_000L
                val scopedRepo = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
                val fullRepo = ScopedInboxRepository(fullScanDb, ioDispatcher = Dispatchers.Unconfined)

                val passbookSeed =
                    listOf(
                        IncomingSms("sms:1", "AX-SHOP-S", "Order dispatch update #1", now - 10_000L),
                        IncomingSms("sms:2", "ax shop-s", "Order dispatch update #2", now - 9_000L),
                        IncomingSms("sms:3", "1401234567", "Special weekend promo #1", now - 8_000L),
                        IncomingSms("sms:4", "+911401234567", "Special weekend promo #2", now - 7_000L),
                        IncomingSms("sms:5", "+919876543210", "Hey, are we meeting at 6pm?", now - 6_000L),
                        IncomingSms("sms:6", "AX-UNRELATED-S", "Unrelated brand newsletter", now - 5_000L),
                    )
                scopedRepo.evaluateAndPersistBatch(passbookSeed, nowEpochMs = now)
                fullRepo.evaluateAndPersistBatch(passbookSeed, nowEpochMs = now)

                val providerOnlySeed =
                    listOf(
                        Triple(101L, "AXSHOP-S", "Provider DLT no-separator order update"),
                        Triple(102L, "AX SHOP-S", "Provider DLT spaced order update"),
                        Triple(103L, "911401234567", "Provider 140-series promo offer"),
                        Triple(104L, "9876543210", "Provider personal follow-up message"),
                        Triple(105L, "AX-OTHER-S", "Provider unrelated status update"),
                    )
                for ((providerId, sender, body) in providerOnlySeed) {
                    seedProviderSmsForParity(db, providerId, sender, body, now - providerId * 100L)
                    seedProviderSmsForParity(fullScanDb, providerId, sender, body, now - providerId * 100L)
                }
                scopedRepo.rematerializeEffectiveCategories(nowEpochMs = now)
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now)
                assertAuditParityWithFullScan(db, fullScanDb)

                val dealsFolder =
                    CustomFolderEntity(
                        folderId = "folder_deals",
                        displayName = "Deals",
                        normalizedName = "deals",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                db.customFolderDao().upsertFolder(dealsFolder)
                fullScanDb.customFolderDao().upsertFolder(dealsFolder)

                // 1. applyMoveDecision on DLT sender ("AX-SHOP-S") -> must match spaced & unseparated variants
                val shopRule =
                    scopedRepo.applyMoveDecision(
                        anchorSms = passbookSeed[0],
                        targetCategory = SmsCategory.PROMOTIONS,
                        scope = RuleScope.ALL_NON_OTP,
                        customFolderName = "Deals",
                        existingRuleIdToUpdate = "rule_shop_parity",
                        nowEpochMs = now + 1_000L,
                    )!!
                fullRepo.applyMoveDecision(
                    anchorSms = passbookSeed[0],
                    targetCategory = SmsCategory.PROMOTIONS,
                    scope = RuleScope.ALL_NON_OTP,
                    customFolderName = "Deals",
                    existingRuleIdToUpdate = "rule_shop_parity",
                    nowEpochMs = now + 1_000L,
                )
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 1_000L)
                assertAuditParityWithFullScan(db, fullScanDb)
                assertEquals("Deals", db.classificationAuditDao().getByMessageId("sms:2")?.customFolderName)
                assertEquals("Deals", db.classificationAuditDao().getByMessageId("sms:101")?.customFolderName)
                assertEquals("Deals", db.classificationAuditDao().getByMessageId("sms:102")?.customFolderName)

                // 2. applyMoveDecisions across 140-series + personal number into custom folder
                val bulkRules =
                    scopedRepo.applyMoveDecisions(
                        anchorMessages = listOf(passbookSeed[2], passbookSeed[4]),
                        targetCategory = SmsCategory.PERSONAL,
                        scope = RuleScope.ALL_NON_OTP,
                        customFolderName = "Deals",
                        nowEpochMs = now + 2_000L,
                    )
                fullRepo.applyMoveDecisions(
                    anchorMessages = listOf(passbookSeed[2], passbookSeed[4]),
                    targetCategory = SmsCategory.PERSONAL,
                    scope = RuleScope.ALL_NON_OTP,
                    customFolderName = "Deals",
                    nowEpochMs = now + 2_000L,
                )
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 2_000L)
                assertAuditParityWithFullScan(db, fullScanDb)
                // 140-series promotional numbers remain hard-capped in PROMOTIONS by JointSmsScorer (parity with full scan).
                assertEquals(SmsCategory.PROMOTIONS.name, db.classificationAuditDao().getByMessageId("sms:4")?.category)
                assertEquals(SmsCategory.PROMOTIONS.name, db.classificationAuditDao().getByMessageId("sms:103")?.category)
                assertNull(db.classificationAuditDao().getByMessageId("sms:4")?.customFolderName)
                assertNull(db.classificationAuditDao().getByMessageId("sms:103")?.customFolderName)
                assertEquals("Deals", db.classificationAuditDao().getByMessageId("sms:104")?.customFolderName)

                // 3. renameCustomFolderAndRules ("Deals" -> "Saved Offers")
                val renamedFolder = scopedRepo.renameCustomFolderAndRules(dealsFolder, "Saved Offers", nowEpochMs = now + 3_000L)
                fullRepo.renameCustomFolderAndRules(dealsFolder, "Saved Offers", nowEpochMs = now + 3_000L)
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 3_000L)
                assertAuditParityWithFullScan(db, fullScanDb)
                assertEquals("Saved Offers", db.classificationAuditDao().getByMessageId("sms:101")?.customFolderName)
                assertEquals("Saved Offers", db.classificationAuditDao().getByMessageId("sms:104")?.customFolderName)

                // 4. deleteScopedRule on shopRule -> only shop messages revert
                scopedRepo.deleteScopedRule(shopRule.ruleId, nowEpochMs = now + 4_000L)
                fullRepo.deleteScopedRule(shopRule.ruleId, nowEpochMs = now + 4_000L)
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 4_000L)
                assertAuditParityWithFullScan(db, fullScanDb)
                assertNull(db.classificationAuditDao().getByMessageId("sms:101")?.customFolderName)
                assertEquals("Saved Offers", db.classificationAuditDao().getByMessageId("sms:104")?.customFolderName)

                // 5. deleteCustomFolderAndRules -> remaining "Saved Offers" rules & overrides cleared
                scopedRepo.deleteCustomFolderAndRules(renamedFolder.folderId, renamedFolder.displayName, nowEpochMs = now + 5_000L)
                fullRepo.deleteCustomFolderAndRules(renamedFolder.folderId, renamedFolder.displayName, nowEpochMs = now + 5_000L)
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 5_000L)
                assertAuditParityWithFullScan(db, fullScanDb)
                assertTrue(bulkRules.size == 2)
                assertNull(db.classificationAuditDao().getByMessageId("sms:104")?.customFolderName)
            } finally {
                fullScanDb.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `rebuildPassbookDerivedLedger preserves saved credit card config while dropping excluded accounts`() =
        runTest {
            val march18 =
                java.time.ZonedDateTime
                    .of(2026, 3, 18, 12, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata"))
                    .toInstant()
                    .toEpochMilli()
            val april05 =
                java.time.ZonedDateTime
                    .of(2026, 4, 5, 16, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata"))
                    .toInstant()
                    .toEpochMilli()
            val cardSmsMarch =
                IncomingSms(
                    messageId = "sms:cc-rule-march",
                    sender = "AX-HDFCBK-T",
                    body =
                        "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. " +
                            "Avl Limit: INR 1,45,000.00.",
                    timestampEpochMs = march18,
                )
            val cardSmsApril =
                IncomingSms(
                    messageId = "sms:cc-rule-april",
                    sender = "AX-HDFCBK-T",
                    body =
                        "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart. " +
                            "Avl Limit: INR 1,42,000.00.",
                    timestampEpochMs = april05,
                )
            val secondCardSms =
                IncomingSms(
                    messageId = "sms:cc-rule-remove",
                    sender = "BZ-ICICIB-T",
                    body =
                        "Rs.1,200.00 spent on ICICI Mastercard Credit Card XX2290 at Croma. " +
                            "Available Credit Limit: INR 88,800.00.",
                    timestampEpochMs = april05 - 3_600_000L,
                )

            repository.evaluateAndPersistBatch(
                messages = listOf(cardSmsMarch, cardSmsApril, secondCardSms),
                nowEpochMs = april05,
                persistDerivedLedger = true,
            )

            val hdfcCard = db.passbookDao().getAccountsSnapshot().single { it.last4 == "4821" }
            val iciciCard = db.passbookDao().getAccountsSnapshot().single { it.last4 == "2290" }

            // User configures manual credit limit and billing cycle day 15 on HDFC card
            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            passbookRepo.updateAccountCreditCardConfig(
                accountId = hdfcCard.accountId,
                totalCreditLimitPaise = 20_000_000L,
                billingCycleDay = 15,
                nowMillis = april05 + 1_000L,
            )

            // Move the ICICI card message to PROMOTIONS so rebuildPassbookDerivedLedger runs with clearExistingDerived = true
            repository.applyMoveDecision(
                anchorSms = secondCardSms,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = april05 + 2_000L,
            )

            val accountsAfterRebuild = db.passbookDao().getAccountsSnapshot()
            assertEquals(1, accountsAfterRebuild.size)
            assertTrue(accountsAfterRebuild.none { it.accountId == iciciCard.accountId })

            val survivingHdfc = accountsAfterRebuild.single()
            assertEquals(hdfcCard.accountId, survivingHdfc.accountId)
            assertEquals(20_000_000L, survivingHdfc.totalCreditLimitPaise)
            assertEquals(15, survivingHdfc.billingCycleDay)
            // Custom cycle 15 Mar – 14 Apr includes both March (5,000) and April (3,000) = 8,000
            assertEquals(800_000L, survivingHdfc.cycleTotalSpendPaise)
            assertEquals(14_200_000L, survivingHdfc.availableCreditLimitPaise)

            // A subsequent no-op rebuild keeps the surviving account row unchanged (idempotent updatedAt)
            val updatedAtBeforeNoOp = survivingHdfc.updatedAt
            repository.rematerializeEffectiveCategories(nowEpochMs = april05 + 5_000L)
            val afterNoOp = db.passbookDao().getAccountsSnapshot().single()
            assertEquals(updatedAtBeforeNoOp, afterNoOp.updatedAt)
            assertEquals(20_000_000L, afterNoOp.totalCreditLimitPaise)
            assertEquals(15, afterNoOp.billingCycleDay)
        }

    @Test
    fun `pruning latest credit card message preserves card config, recalculates custom cycle spend, and rolls back anchors`() =
        runTest {
            val april05 = 1_775_374_200_000L // 2026-04-05 13:00 IST
            val april06 = 1_775_460_600_000L // 2026-04-06 13:00 IST
            val (hdfcCard, messages) = seedConfiguredHdfcCardMessages(prefix = "cc-prune", april05 = april05, april06 = april06)
            val cardSmsAprilEarly = messages[1]
            val cardSmsAprilLatest = messages[2]

            pruneMessageViaPromotionsOverride(cardSmsAprilLatest, nowEpochMs = april06 + 2_000L)

            val survivingHdfc = db.passbookDao().getAccountsSnapshot().single { it.accountId == hdfcCard.accountId }
            assertEquals(20_000_000L, survivingHdfc.totalCreditLimitPaise)
            assertEquals(15, survivingHdfc.billingCycleDay)
            // Custom cycle 15 Mar - 14 Apr includes March (5,000) + April early (3,000) = 8,000, excluding pruned 2,000
            assertEquals(800_000L, survivingHdfc.cycleTotalSpendPaise)
            // Latest anchor rolls back from april-latest to april-early
            assertEquals(cardSmsAprilEarly.messageId, survivingHdfc.lastSmsId)
            assertEquals(april05, survivingHdfc.lastSmsTimestampMillis)
            assertEquals(14_200_000L, survivingHdfc.availableCreditLimitPaise)
        }

    @Test
    fun `post-prune account recomputation respects user transaction overrides alongside persisted card config`() =
        runTest {
            val april05 = 1_775_374_200_000L // 2026-04-05 13:00 IST
            val april06 = 1_775_460_600_000L // 2026-04-06 13:00 IST
            val (hdfcCard, messages) = seedConfiguredHdfcCardMessages(prefix = "cc-override", april05 = april05, april06 = april06)
            val cardSmsMarch = messages[0]
            val cardSmsAprilEarly = messages[1]
            val cardSmsAprilLatest = messages[2]

            val txns = db.passbookDao().getTransactionsSnapshot()
            val marchTxn = txns.single { it.sourceSmsId == cardSmsMarch.messageId }
            val aprilEarlyTxn = txns.single { it.sourceSmsId == cardSmsAprilEarly.messageId }
            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            // Override March amount to 4,500 INR and reclassify April early as INTERNAL_TRANSFER
            passbookRepo.saveUserOverride(
                transactionId = marchTxn.id,
                newState = null,
                newMerchantName = null,
                nowMillis = april06 + 1_500L,
                overriddenAmountPaise = 450_000L,
            )
            passbookRepo.saveUserOverride(
                transactionId = aprilEarlyTxn.id,
                newState = FinancialTransactionState.INTERNAL_TRANSFER,
                newMerchantName = null,
                nowMillis = april06 + 1_600L,
            )

            pruneMessageViaPromotionsOverride(cardSmsAprilLatest, nowEpochMs = april06 + 2_000L)

            val survivingHdfc = db.passbookDao().getAccountsSnapshot().single { it.accountId == hdfcCard.accountId }
            assertEquals(20_000_000L, survivingHdfc.totalCreditLimitPaise)
            assertEquals(15, survivingHdfc.billingCycleDay)
            // Only overridden March amount (4,500) counts; April early is INTERNAL_TRANSFER and latest is pruned
            assertEquals(450_000L, survivingHdfc.cycleTotalSpendPaise)
            assertEquals(cardSmsAprilEarly.messageId, survivingHdfc.lastSmsId)
            assertEquals(april05, survivingHdfc.lastSmsTimestampMillis)
            assertEquals(14_200_000L, survivingHdfc.availableCreditLimitPaise)
        }

    private suspend fun seedConfiguredHdfcCardMessages(
        prefix: String,
        april05: Long,
        april06: Long,
    ): Pair<FinancialAccountEntity, List<IncomingSms>> {
        val march18 = 1_773_819_000_000L // 2026-03-18 13:00 IST
        val messages =
            listOf(
                IncomingSms(
                    messageId = "sms:$prefix-march",
                    sender = "AX-HDFCBK-T",
                    body = "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. Avl Limit: INR 1,45,000.00.",
                    timestampEpochMs = march18,
                ),
                IncomingSms(
                    messageId = "sms:$prefix-april-early",
                    sender = "AX-HDFCBK-T",
                    body = "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart. Avl Limit: INR 1,42,000.00.",
                    timestampEpochMs = april05,
                ),
                IncomingSms(
                    messageId = "sms:$prefix-april-latest",
                    sender = "AX-HDFCBK-T",
                    body = "INR 2,000.00 spent on HDFC Visa Credit Card XX4821 at Swiggy. Avl Limit: INR 1,40,000.00.",
                    timestampEpochMs = april06,
                ),
            )
        repository.evaluateAndPersistBatch(
            messages = messages,
            nowEpochMs = april06,
            persistDerivedLedger = true,
        )
        val hdfcCard = db.passbookDao().getAccountsSnapshot().single { it.last4 == "4821" }
        OfflinePassbookRepository(db.passbookDao()).updateAccountCreditCardConfig(
            accountId = hdfcCard.accountId,
            totalCreditLimitPaise = 20_000_000L,
            billingCycleDay = 15,
            nowMillis = april06 + 1_000L,
        )
        return hdfcCard to messages
    }

    private suspend fun pruneMessageViaPromotionsOverride(
        sms: IncomingSms,
        nowEpochMs: Long,
    ) {
        db.singleMessageOverrideDao().upsertOverride(
            SingleMessageOverrideEntity(
                messageId = sms.messageId,
                targetCategory = SmsCategory.PROMOTIONS.name,
                customFolderName = null,
                updatedAtEpochMs = nowEpochMs,
            ),
        )
        repository.evaluateAndPersistBatch(
            messages = listOf(sms),
            nowEpochMs = nowEpochMs + 1_000L,
            persistDerivedLedger = true,
        )
    }
}

private suspend fun seedProviderSmsForParity(
    db: PrivateSmsDatabase,
    providerId: Long,
    sender: String,
    body: String,
    timestampMillis: Long,
) {
    val metaId =
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = providerId,
                address = sender,
                protocol = MessageProtocol.SMS,
                providerMessageId = providerId,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = timestampMillis,
                isRead = true,
                displayTitle = sender,
                previewSummary = body.take(80),
                createdAtMillis = timestampMillis,
                updatedAtMillis = timestampMillis,
            ),
        )
    db.vaultTrashDao().upsertFtsEntry(
        MessageSearchFtsEntity(
            rowId = metaId,
            senderAddress = sender,
            displayTitle = sender,
            searchableBody = body,
        ),
    )
}

private suspend fun assertAuditParityWithFullScan(
    scopedDb: PrivateSmsDatabase,
    fullScanDb: PrivateSmsDatabase,
) {
    val scopedAudits =
        scopedDb
            .classificationAuditDao()
            .getAllReachableInAllMessages()
            .associate { it.messageId to listOf(it.category, it.customFolderName, it.phishingFlagged, it.passbookEligible) }
    val fullAudits =
        fullScanDb
            .classificationAuditDao()
            .getAllReachableInAllMessages()
            .associate { it.messageId to listOf(it.category, it.customFolderName, it.phishingFlagged, it.passbookEligible) }
    assertEquals(fullAudits, scopedAudits)
}

private suspend fun PrivateSmsDatabase.getAllPassbookTransactions(): List<FinancialTransaction> =
    passbookDao().getTransactionsSnapshot().map { it.toDomain() }

private fun filterAllMessagesView(evaluated: List<EvaluatedSmsMessage>): List<EvaluatedSmsMessage> =
    evaluated.filter { it.decision.visibleInAllMessages }
