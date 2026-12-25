package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("LargeClass")
class PassbookExtractorTest {
    private val scorer = JointSmsScorer()
    private val engine = PassbookLedgerEngine(scorer = scorer)

    private fun extractSingleClassified(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): FinancialTransaction? = engine.processClassifiedBatch(listOf(sms to decision)).allTransactions.singleOrNull()

    private val twelveServiceExplicitOffers =
        listOf(
            IncomingSms(
                "offer-1",
                "AX-HDFCBK-S",
                "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
            ),
            IncomingSms(
                "offer-2",
                "VM-ICICIB-S",
                "Congrats! Pre-approved Personal Loan up to INR 7,50,000 for A/c XX4410 at 10.75% p.a. Zero processing fee. Apply: icici.co/pl",
            ),
            IncomingSms(
                "offer-3",
                "AD-SBIBNK-S",
                "Dear Customer, Top-up Personal Loan of Rs. 3,00,000 is available on your A/c XX8821. " +
                    "Disbursal in 10 mins. Visit sbi.co.in/topup",
            ),
            IncomingSms(
                "offer-4",
                "JD-AXISBK-S",
                "Special Offer: Free Credit Limit increase up to Rs. 4,50,000 on Card XX4821. Check eligibility now at axisb.in/cli T&C Apply",
            ),
            IncomingSms(
                "offer-5",
                "BK-KOTAKB-S",
                "Need urgent funds? Encash Rs. 1,50,000 from your Credit Card XX3309 into A/c XX9912 at low EMI. Click kotak.in/encash",
            ),
            IncomingSms(
                "offer-6",
                "CP-BAJAJF-S",
                "Dear Customer, Insta Cash Loan of INR 2,25,000 approved in principle for Card XX7741. Avail online: bfl.io/insta",
            ),
            IncomingSms(
                "offer-7",
                "TM-IDFCFB-S",
                "Unlock Jumbo Loan of Rs. 6,00,000 on your Card XX5518 with zero foreclosure charges. Check loan eligibility: idfc.in/jl",
            ),
            IncomingSms(
                "offer-8",
                "AX-YESBNK-S",
                "Boost your Credit Limit to INR 3,20,000 on Credit Card XX6190 at zero cost. Offer valid till 31-Dec-2026: yesb.in/limit",
            ),
            IncomingSms(
                "offer-9",
                "VM-INDUSB-S",
                "Exclusive EMI on Call offer: Get Rs. 1,80,000 on Card XX2045 repayable in 24 months. Apply at indus.in/emi",
            ),
            IncomingSms(
                "offer-10",
                "AD-PNBSMS-S",
                "Festive Home Loan of up to Rs. 25,00,000 linked to A/c XX3104. Check eligibility on pnbindia.in/hl",
            ),
            IncomingSms(
                "offer-11",
                "JD-BOBSMS-S",
                "Overdraft facility of Rs. 2,00,000 on A/c XX6623 is ready to activate. Avail instant credit line at bob.in/od",
            ),
            IncomingSms(
                "offer-12",
                "VK-RBLBNK-S",
                "Card Upgrade Offer! Upgrade Card XX8412 to Platinum with Rs. 3,50,000 limit. Apply now: rbl.io/upg",
            ),
        )

    @Test
    fun `acceptance criterion 2 - rejects all 12 Service Explicit loan and limit offers with rupee amounts and 4-digit accounts`() {
        assertEquals(12, twelveServiceExplicitOffers.size)

        for (offer in twelveServiceExplicitOffers) {
            val decision = scorer.classify(offer)
            assertEquals(
                "Offer ${offer.messageId} should route to PROMOTIONS",
                SmsCategory.PROMOTIONS,
                decision.category,
            )
            val entry = extractSingleClassified(offer, decision)
            assertNull(
                "Offer ${offer.messageId} must be rejected by PassbookLedgerEngine",
                entry,
            )

            // Even if user manually moved the message into Transactions, Passbook requires a verified financial anchor!
            val forcedTxDecision = decision.copy(category = SmsCategory.TRANSACTIONS)
            assertNull(
                "Offer ${offer.messageId} without verified financial anchor must still be rejected",
                extractSingleClassified(offer, forcedTxDecision),
            )
        }
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `acceptance criterion 3 - card spend alerts ending with EMI conversion links and T&C Apply remain in Transactions and create single Passbook debit entries`() {
        val cardSpendSmsList =
            listOf(
                IncomingSms(
                    messageId = "card-emi-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. " +
                            "To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                    timestampEpochMs = 1_764_920_040_000L,
                ),
                IncomingSms(
                    messageId = "card-emi-2",
                    sender = "VM-HDFCBK-T",
                    body =
                        "INR 42,999.00 spent on Credit Card XX4821 at CROMA on 05-12-2026. " +
                            "Avl Limit: INR 1,57,001.00. Convert to EMI @ Rs 3,850/m hdfcbk.io/emi *T&C",
                    timestampEpochMs = 1_764_923_600_000L,
                ),
            )

        val evaluatedPairs =
            cardSpendSmsList.map { sms ->
                val decision = scorer.classify(sms)
                assertEquals(SmsCategory.TRANSACTIONS, decision.category)
                sms to decision
            }

        val summary = engine.processClassifiedBatch(evaluatedPairs)
        val entries = summary.allTransactions.sortedBy { it.occurredAtEpochMillis }
        assertEquals(2, entries.size)

        val first = entries[0]
        assertEquals(TransactionDirection.DEBIT, first.direction)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, first.state)
        assertEquals(PaymentRail.CARD, first.paymentRail)
        assertEquals("HDFC Credit Card", first.institution)
        assertEquals(1_845_000L, first.amountPaise)
        assertEquals("4821", first.last4)
        assertEquals("Amazon", first.merchantDisplayName)

        val second = entries[1]
        assertEquals(TransactionDirection.DEBIT, second.direction)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, second.state)
        assertEquals(PaymentRail.CARD, second.paymentRail)
        assertEquals("HDFC Credit Card", second.institution)
        assertEquals(4_299_900L, second.amountPaise)
        assertEquals(15_700_100L, second.availableLimitAfterPaise)
        assertEquals("4821", second.last4)
        assertEquals("Croma", second.merchantDisplayName)
        assertEquals(0L, summary.accounts.single().cycleUpiSpendPaise)
    }

    @Test
    fun `extracts credits and refunds while rejecting declined transactions and masking full card numbers to last 4`() {
        val creditSms =
            IncomingSms(
                messageId = "cr-1",
                sender = "AX-HDFCBK-T",
                body = "INR 15,000.50 credited to A/c 0011223344559901 on 05-Dec-2026 by IMPS Ref 634099887766. Avl Bal: INR 55,000.50",
                timestampEpochMs = 1_764_930_000_000L,
            )
        val creditEntry = extractSingleClassified(creditSms, scorer.classify(creditSms, includeTemplateHash = false))
        assertNotNull(creditEntry)
        assertEquals(TransactionDirection.CREDIT, creditEntry!!.direction)
        assertEquals(1_500_050L, creditEntry.amountPaise)
        assertEquals("9901", creditEntry.last4)
        assertEquals(5_500_050L, creditEntry.reportedBalanceAfterPaise)

        val declinedSms =
            IncomingSms(
                messageId = "declined-1",
                sender = "VM-HDFCBK-T",
                body = "Txn of INR 4,500.00 on Card XX4821 at SWIGGY declined due to wrong PIN.",
                timestampEpochMs = 1_764_931_000_000L,
            )
        assertNull(extractSingleClassified(declinedSms, scorer.classify(declinedSms, includeTemplateHash = false)))
    }

    @Test
    fun `extracts non-top-5 banks, non-RuPay cards, and multiple wallets with accurate attribution`() {
        val pnbSms =
            IncomingSms(
                messageId = "pnb-1",
                sender = "AD-PNBSMS-T",
                body = "INR 1,250.00 debited from PNB A/c XX6712 to Swiggy via UPI Ref 643000000001. Avl Bal: INR 18,750.00.",
                timestampEpochMs = 1_764_940_000_000L,
            )
        val pnbTxn = extractSingleClassified(pnbSms, scorer.classify(pnbSms, includeTemplateHash = false))
        assertNotNull(pnbTxn)
        assertEquals("PNB Bank", pnbTxn!!.institution)
        assertEquals("6712", pnbTxn.last4)
        assertEquals("Swiggy", pnbTxn.merchantDisplayName)
        assertEquals(PaymentRail.UPI, pnbTxn.paymentRail)

        val amexSms =
            IncomingSms(
                messageId = "amex-1",
                sender = "VM-AMEXIN-T",
                body = "INR 6,500.00 spent on Amex Credit Card XX7701 at Taj Hotels. Avl Limit: INR 2,93,500.00.",
                timestampEpochMs = 1_764_941_000_000L,
            )
        val amexTxn = extractSingleClassified(amexSms, scorer.classify(amexSms, includeTemplateHash = false))
        assertNotNull(amexTxn)
        assertEquals("Amex Credit Card", amexTxn!!.institution)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, amexTxn.state)
        assertEquals(PaymentRail.CARD, amexTxn.paymentRail)
        assertEquals(29_350_000L, amexTxn.availableLimitAfterPaise)

        val amazonWalletSms =
            IncomingSms(
                messageId = "amz-wl-1",
                sender = "AX-AMZPAY-T",
                body = "INR 320.00 debited from Amazon Pay Wallet at Uber India. Ref 643000000009. Avl Bal: INR 1,180.00.",
                timestampEpochMs = 1_764_942_000_000L,
            )
        val amazonTxn = extractSingleClassified(amazonWalletSms, scorer.classify(amazonWalletSms, includeTemplateHash = false))
        assertNotNull(amazonTxn)
        assertEquals("Amazon Pay Wallet", amazonTxn!!.institution)
        assertEquals(IndianFinancialSmsExtractor.UNKNOWN_LAST4, amazonTxn.last4)
        assertEquals(PaymentRail.WALLET, amazonTxn.paymentRail)
    }

    @Test
    fun `ignores inline-quoted bank debit alerts from personal numbers while preserving non-quote greater-than lines`() {
        val quotedDebitRecord =
            PassbookSmsRecord(
                smsId = "peer-quoted-debit-1",
                senderAddress = "+919876543210",
                body =
                    "> \"Rs.1,250.00 debited from HDFC Bank A/c XX1234 on 12-04-26 to Swiggy (UPI Ref No 610293847561).\"\n" +
                        "Did you split this dinner bill?",
                timestampEpochMillis = 1_764_950_000_000L,
            )
        val summary = engine.processCorpus(listOf(quotedDebitRecord))
        assertEquals(0, summary.allTransactions.size)

        val directExtractor = IndianFinancialSmsExtractor()
        assertNull(directExtractor.extract(quotedDebitRecord))

        val curlyQuotedDebitRecord =
            PassbookSmsRecord(
                smsId = "peer-quoted-debit-2",
                senderAddress = "+919876543210",
                body =
                    "> \u201CINR 2,400.00 debited from SBI A/c XX4821 to Amazon via UPI Ref 610293847562.\u201D\n" +
                        "Was this your order?",
                timestampEpochMillis = 1_764_950_060_000L,
            )
        assertEquals(0, engine.processCorpus(listOf(curlyQuotedDebitRecord)).allTransactions.size)
        assertNull(directExtractor.extract(curlyQuotedDebitRecord))

        // Genuine SMS starting with '>' without inline quote syntax must remain intact.
        val nonQuoteGreaterThanRecord =
            PassbookSmsRecord(
                smsId = "bank-gt-1",
                senderAddress = "AD-HDFCBK-T",
                body = "> INR 100.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI Ref 610293847563.",
                timestampEpochMillis = 1_764_950_120_000L,
            )
        val extracted = directExtractor.extract(nonQuoteGreaterThanRecord)
        assertNotNull(extracted)
        assertEquals(10_000L, extracted!!.amountPaise)
        assertEquals(1, engine.processCorpus(listOf(nonQuoteGreaterThanRecord)).allTransactions.size)
    }

    @Test
    @Suppress("LongMethod")
    fun `extracts financial transactions with OTP disclaimers while rejecting pure OTP messages`() {
        val directExtractor = IndianFinancialSmsExtractor()
        val financialWithOtpDisclaimer =
            listOf(
                Triple(
                    "otp-disc-credited",
                    "Rs. 5,000.00 credited to A/c XX1234 via UPI Ref 634011223344. Never share OTP with anyone.",
                    TransactionDirection.CREDIT,
                ),
                Triple(
                    "otp-disc-spent",
                    "INR 2,499.00 spent on Credit Card XX4821 at SWIGGY. Never share OTP with anyone.",
                    TransactionDirection.DEBIT,
                ),
                Triple(
                    "otp-disc-paid",
                    "Paid Rs. 750.00 to ZOMATO from A/c XX1234 via UPI Ref 634011223345. Do not share OTP.",
                    TransactionDirection.DEBIT,
                ),
                Triple(
                    "otp-disc-sent",
                    "Sent Rs. 1,200.00 from Bank A/c XX4421 to merchant@okaxis. UPI Ref 634011223346. Never share OTP.",
                    TransactionDirection.DEBIT,
                ),
                Triple(
                    "otp-disc-withdrawn",
                    "INR 4,000.00 withdrawn from A/c XX7712 at ATM BLR09. Never share OTP with anyone.",
                    TransactionDirection.DEBIT,
                ),
                Triple(
                    "otp-disc-deducted",
                    "Rs. 999.00 deducted from A/c XX1234 for broadband bill. Never share OTP with anyone.",
                    TransactionDirection.DEBIT,
                ),
                Triple(
                    "otp-disc-refund",
                    "Refund of INR 1,499.00 from MYNTRA credited to A/c XX4821. Never share OTP with anyone.",
                    TransactionDirection.CREDIT,
                ),
            )

        for ((id, body, expectedDirection) in financialWithOtpDisclaimer) {
            val record =
                PassbookSmsRecord(
                    smsId = id,
                    senderAddress = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMillis = 1_764_960_000_000L,
                )
            val txn = directExtractor.extract(record)
            assertNotNull("Expected extracted transaction for $id", txn)
            assertEquals("Wrong direction for $id", expectedDirection, txn!!.direction)
        }

        val pureOtpWithAmount =
            PassbookSmsRecord(
                smsId = "pure-otp-amount",
                senderAddress = "AD-HDFCBK-T",
                body = "849201 is your OTP for HDFC Bank txn of INR 3,400.00 on Card XX1234. Do not share OTP with anyone.",
                timestampEpochMillis = 1_764_960_060_000L,
            )
        assertNull("Pure OTP must not be extracted as a transaction", directExtractor.extract(pureOtpWithAmount))
    }

    @Test
    @Suppress("LongMethod")
    fun `extracts completed refund and reversal credits after failed payments as CREDIT and preserves rules-extractor parity`() {
        val directExtractor = IndianFinancialSmsExtractor()
        val validReversalCases =
            listOf(
                Triple(
                    "rev-failed-upi",
                    "Rs. 500.00 credited to HDFC Bank A/c XX1234 as reversal for failed UPI txn Ref 634011223344.",
                    50_000L,
                ),
                Triple(
                    "rev-declined-paid",
                    "Rs. 2,000.00 paid for order #123 was declined and has been refunded to HDFC Credit Card XX4821.",
                    200_000L,
                ),
                Triple(
                    "rev-debited-reversed",
                    "Amount of INR 750.00 debited for failed UPI txn has been reversed to HDFC Bank A/c XX1234.",
                    75_000L,
                ),
                Triple(
                    "rev-rejected-purchase",
                    "INR 499.00 for rejected UPI purchase has been credited back to your HDFC Bank A/c XX1234.",
                    49_900L,
                ),
                Triple(
                    "rev-timed-out",
                    "Rs. 650.00 reversed to SBI A/c XX5678 against timed out UPI payment to Zomato. UPI Ref 634011223346.",
                    65_000L,
                ),
                Triple(
                    "rev-unsuccessful-debited",
                    "Rs. 1,100.00 debited from ICICI Bank A/c XX4410 for unsuccessful UPI payment is credited back to your account.",
                    110_000L,
                ),
                Triple(
                    "rev-not-processed",
                    "UPI txn of Rs. 500.00 was not processed; Rs. 500.00 refunded to Axis Bank A/c XX4321.",
                    50_000L,
                ),
                Triple(
                    "rev-purchase-refund-no-fail",
                    "Refund of Rs. 1,499.00 for your MYNTRA purchase has been credited to HDFC Credit Card XX4821.",
                    149_900L,
                ),
            )

        for ((id, body, expectedPaise) in validReversalCases) {
            val sms =
                IncomingSms(
                    messageId = id,
                    sender = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMs = 1_764_970_000_000L,
                )
            val decision = scorer.classify(sms, includeTemplateHash = false)
            assertEquals("Expected TRANSACTIONS for $id", SmsCategory.TRANSACTIONS, decision.category)
            assertEquals("Expected passbookEligible=true for $id", true, decision.passbookEligible)

            val gated = extractSingleClassified(sms, decision)
            assertNotNull("Expected processClassifiedBatch to recover $id", gated)
            assertEquals("Expected CREDIT direction for $id", TransactionDirection.CREDIT, gated!!.direction)
            assertEquals("Expected amount $expectedPaise for $id", expectedPaise, gated.amountPaise)

            val direct =
                directExtractor.extract(
                    PassbookSmsRecord(
                        smsId = id,
                        senderAddress = sms.sender,
                        body = sms.body,
                        timestampEpochMillis = sms.timestampEpochMs,
                    ),
                )
            assertNotNull("Expected direct extract parity for $id", direct)
            assertEquals(TransactionDirection.CREDIT, direct!!.direction)
        }

        val rejectedCases =
            listOf(
                "rej-declined-card" to
                    "Txn of INR 4,500.00 on Card XX4821 at SWIGGY declined due to incorrect PIN.",
                "rej-timed-out-upi" to
                    "UPI payment of INR 650.00 from Axis A/c XX4321 could not be processed and timed out.",
                "rej-rejected-debit" to
                    "Card XX4821 used for INR 3,000.00 at AMAZON was rejected due to expired card.",
                "rej-future-refund" to
                    "INR 500.00 debited from HDFC Bank A/c XX1234 for UPI txn failed. Amount will be refunded in 3 working days.",
                "rej-failed-refund" to
                    "Refund of Rs. 1,499.00 from MYNTRA to Credit Card XX4821 has failed.",
                "rej-unsuccessful-reversal" to
                    "Reversal of Rs. 750.00 to HDFC Bank A/c XX1234 was unsuccessful.",
                "rej-refund-not-processed" to
                    "Your refund of INR 500.00 to A/c XX1234 could not be processed.",
                "rej-credit-rejected" to
                    "Credit of Rs. 2,000.00 to HDFC Bank A/c XX1234 was rejected.",
            )

        for ((id, body) in rejectedCases) {
            val sms =
                IncomingSms(
                    messageId = id,
                    sender = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMs = 1_764_971_000_000L,
                )
            val decision = scorer.classify(sms, includeTemplateHash = false)
            assertEquals("Expected passbookEligible=false for $id", false, decision.passbookEligible)
            assertNull("Expected processClassifiedBatch to reject $id", extractSingleClassified(sms, decision))
            assertNull(
                "Expected direct extractor parity rejection for $id",
                directExtractor.extract(
                    PassbookSmsRecord(
                        smsId = id,
                        senderAddress = sms.sender,
                        body = sms.body,
                        timestampEpochMillis = sms.timestampEpochMs,
                    ),
                ),
            )
        }

        // Normal UPI debit mentioning recipient being credited must stay DEBIT
        val normalDebitWithCreditedRecipient =
            PassbookSmsRecord(
                smsId = "normal-debit-recipient-credited",
                senderAddress = "AD-HDFCBK-T",
                body = "INR 500.00 debited from HDFC Bank A/c XX1234 and credited to swiggy@okaxis via UPI Ref 634011223399.",
                timestampEpochMillis = 1_764_972_000_000L,
            )
        val debitTxn = directExtractor.extract(normalDebitWithCreditedRecipient)
        assertNotNull(debitTxn)
        assertEquals(TransactionDirection.DEBIT, debitTxn!!.direction)
    }

    @Test
    fun `classifies credit card refund and reversal SMS as POSTED_EXPENSE CREDIT on CARD preserving merchant`() {
        val directExtractor = IndianFinancialSmsExtractor()
        val amazonRefund =
            PassbookSmsRecord(
                smsId = "cc-refund-amazon",
                senderAddress = "AX-HDFCBK-T",
                body = "Refund of Rs. 2,500.00 has been credited to your Credit Card XX1234 from Amazon.",
                timestampEpochMillis = 1_764_980_000_000L,
            )
        val amazonTxn = directExtractor.extract(amazonRefund)
        assertNotNull(amazonTxn)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, amazonTxn!!.state)
        assertEquals(TransactionDirection.CREDIT, amazonTxn.direction)
        assertEquals(PaymentRail.CARD, amazonTxn.paymentRail)
        assertEquals(AccountKind.CREDIT_CARD, amazonTxn.accountKind)
        assertEquals("1234", amazonTxn.last4)
        assertEquals(250_000L, amazonTxn.amountPaise)
        assertEquals("Amazon", amazonTxn.merchantDisplayName)
        assertTrue(amazonTxn.state.countsTowardNetSpend)

        val sbiReversal =
            PassbookSmsRecord(
                smsId = "cc-reversal-sbi",
                senderAddress = "VM-SBICRD-T",
                body = "Payment reversal of Rs. 1,800.00 received on your SBI Card XX9012 from Flipkart.",
                timestampEpochMillis = 1_764_980_060_000L,
            )
        val sbiTxn = directExtractor.extract(sbiReversal)
        assertNotNull(sbiTxn)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, sbiTxn!!.state)
        assertEquals(TransactionDirection.CREDIT, sbiTxn.direction)
        assertEquals(PaymentRail.CARD, sbiTxn.paymentRail)
        assertEquals(AccountKind.CREDIT_CARD, sbiTxn.accountKind)
        assertEquals("SBI Credit Card", sbiTxn.institution)
        assertEquals("Flipkart", sbiTxn.merchantDisplayName)

        val ruPayRefund =
            PassbookSmsRecord(
                smsId = "cc-refund-rupay",
                senderAddress = "VM-SBICRD-T",
                body = "Refund of INR 650.00 credited to your RuPay Card XX9012 from Swiggy.",
                timestampEpochMillis = 1_764_980_120_000L,
            )
        val ruPayTxn = directExtractor.extract(ruPayRefund)
        assertNotNull(ruPayTxn)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, ruPayTxn!!.state)
        assertEquals(TransactionDirection.CREDIT, ruPayTxn.direction)
        assertEquals(PaymentRail.CARD, ruPayTxn.paymentRail)
        assertEquals(AccountKind.RUPAY_CREDIT_CARD, ruPayTxn.accountKind)
        assertEquals("Swiggy", ruPayTxn.merchantDisplayName)
    }

    @Test
    fun `keeps genuine card bill receipts as INTERNAL_TRANSFER while blocking failed and future card refunds`() {
        val directExtractor = IndianFinancialSmsExtractor()
        val genuineReceipt =
            PassbookSmsRecord(
                smsId = "cc-bill-receipt-genuine",
                senderAddress = "AX-HDFCBK-T",
                body = "Payment of INR 11,500.00 received towards HDFC Credit Card XX4821. Avl Limit: INR 1,56,501.00.",
                timestampEpochMillis = 1_764_981_000_000L,
            )
        val receiptTxn = directExtractor.extract(genuineReceipt)
        assertNotNull(receiptTxn)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, receiptTxn!!.state)
        assertEquals(TransactionDirection.CREDIT, receiptTxn.direction)
        assertEquals("HDFC Card Bill Settlement", receiptTxn.merchantDisplayName)
        assertFalse(receiptTxn.state.countsTowardNetSpend)

        val futureRefund =
            PassbookSmsRecord(
                smsId = "cc-future-refund",
                senderAddress = "AX-HDFCBK-T",
                body = "Txn of Rs. 2,500.00 on Credit Card XX1234 failed. Amount will be refunded to your Credit Card XX1234.",
                timestampEpochMillis = 1_764_981_060_000L,
            )
        assertNull(directExtractor.extract(futureRefund))

        val failedRefund =
            PassbookSmsRecord(
                smsId = "cc-failed-refund",
                senderAddress = "AX-HDFCBK-T",
                body = "Refund of Rs. 2,500.00 to Credit Card XX1234 from Amazon has failed.",
                timestampEpochMillis = 1_764_981_120_000L,
            )
        assertNull(directExtractor.extract(failedRefund))
    }

    @Test
    @Suppress("LongMethod")
    fun `rejects bank and 3DS OTP challenges with debit or credit verbs while preserving alerts with OTP disclaimers`() {
        val directExtractor = IndianFinancialSmsExtractor()
        val otpChallengesWithLedgerVerbs =
            listOf(
                "otp-debited-from" to
                    "492817 is your OTP for Rs. 5,000.00 debited from HDFC Bank A/c XX1234. Valid for 5 mins.",
                "otp-3ds-card-used-for" to
                    "849201 is your OTP for HDFC Bank Credit Card XX4821 used for INR 3,400.00 at AMAZON. " +
                    "Do not share OTP.",
                "otp-security-code-purchase" to
                    "Use security code 738291 to authorize purchase of Rs. 1,250.00 on your Axis Card XX4821.",
                "otp-auth-code-spent" to
                    "Auth code 559201 for INR 2,000.00 spent on Credit Card XX4821 at FLIPKART.",
                "otp-authentication-code-credited" to
                    "Authentication code 612345 for Rs. 1,500.00 credited to beneficiary A/c XX9912.",
                "otp-one-time-password-withdrawn" to
                    "One-time password 318294 to confirm INR 4,000.00 withdrawn from A/c XX7712.",
            )

        for ((id, body) in otpChallengesWithLedgerVerbs) {
            val record =
                PassbookSmsRecord(
                    smsId = id,
                    senderAddress = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMillis = 1_764_982_000_000L,
                )
            assertNull("Expected direct extractor to reject OTP challenge $id", directExtractor.extract(record))

            val sms =
                IncomingSms(
                    messageId = id,
                    sender = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMs = 1_764_982_000_000L,
                )
            val decision = scorer.classify(sms, includeTemplateHash = false)
            assertFalse("Expected passbookEligible=false for OTP challenge $id", decision.passbookEligible)
            assertNull(
                "Expected PassbookLedgerEngine to reject OTP challenge $id",
                extractSingleClassified(sms, decision),
            )
        }

        val completedAlertsWithDisclaimer =
            listOf(
                Triple(
                    "disclaimer-debit-complete",
                    "Rs. 5,000.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI Ref 634011223344. " +
                        "Never share OTP with anyone.",
                    TransactionDirection.DEBIT,
                ),
                Triple(
                    "disclaimer-credit-complete",
                    "INR 1,500.00 credited to HDFC Bank A/c XX9912 via IMPS Ref 634011223345. " +
                        "Never share OTP with anyone.",
                    TransactionDirection.CREDIT,
                ),
            )

        for ((id, body, expectedDirection) in completedAlertsWithDisclaimer) {
            val record =
                PassbookSmsRecord(
                    smsId = id,
                    senderAddress = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMillis = 1_764_982_060_000L,
                )
            val directTxn = directExtractor.extract(record)
            assertNotNull("Expected direct extractor to keep completed alert $id", directTxn)
            assertEquals("Wrong direction for $id", expectedDirection, directTxn!!.direction)

            val sms =
                IncomingSms(
                    messageId = id,
                    sender = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMs = 1_764_982_060_000L,
                )
            val decision = scorer.classify(sms, includeTemplateHash = false)
            assertTrue("Expected passbookEligible=true for $id", decision.passbookEligible)
            val gatedTxn = extractSingleClassified(sms, decision)
            assertNotNull("Expected PassbookLedgerEngine to keep completed alert $id", gatedTxn)
            assertEquals("Wrong gated direction for $id", expectedDirection, gatedTxn!!.direction)
        }
    }
}
