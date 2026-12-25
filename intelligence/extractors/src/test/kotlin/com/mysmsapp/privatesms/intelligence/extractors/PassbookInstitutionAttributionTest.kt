package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PassbookInstitutionAttributionTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val engine = PassbookLedgerEngine(extractor = extractor)

    @Test
    fun `non-top-5 banks and unknown senders isolate balances and suppress synthetic 0000 display suffix`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "PNB-1",
                    senderAddress = "AD-PNBSMS-T",
                    body = "INR 1,200.00 debited from PNB A/c XX6712 to Swiggy via UPI Ref 641000000001. Avl Bal: INR 25,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 10, 0),
                ),
                PassbookSmsRecord(
                    smsId = "CANARA-1",
                    senderAddress = "VM-CANBNK-T",
                    body = "Rs.800.00 debited from Canara Bank A/c XX8190 to Zomato via UPI Ref 641000000002. Avl Bal: INR 14,200.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 11, 0),
                ),
                PassbookSmsRecord(
                    smsId = "IDFC-1",
                    senderAddress = "TM-IDFCFB-T",
                    body = "INR 650.00 debited from A/c to BigBasket via UPI Ref 641000000003. Avl Bal: INR 31,500.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 12, 0),
                ),
                PassbookSmsRecord(
                    smsId = "CUSTOM-1",
                    senderAddress = "VK-COOPBK-T",
                    body = "INR 400.00 debited from A/c to Chai Point via UPI Ref 641000000004. Avl Bal: INR 9,600.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 13, 0),
                ),
                PassbookSmsRecord(
                    smsId = "NOHDR-1",
                    senderAddress = "+919876543210",
                    body = "INR 300.00 debited from A/c to Local Store via UPI Ref 641000000005. Avl Bal: INR 5,100.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 14, 0),
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 3, 12, 0),
            )

        assertEquals(5, summary.accounts.size)
        val byInst = summary.accounts.associateBy { it.institution }
        assertNull("Unrelated banks must never fall back to HDFC Bank", byInst["HDFC Bank"])
        assertEquals(2_500_000L, byInst.getValue("PNB Bank").reportedBalancePaise)
        assertEquals("PNB Bank ··6712", byInst.getValue("PNB Bank").displayName)
        assertEquals(1_420_000L, byInst.getValue("Canara Bank").reportedBalancePaise)
        assertEquals(3_150_000L, byInst.getValue("IDFC First Bank").reportedBalancePaise)
        assertEquals(IndianFinancialSmsExtractor.UNKNOWN_LAST4, byInst.getValue("IDFC First Bank").last4)
        assertEquals("IDFC First Bank", byInst.getValue("IDFC First Bank").displayName)
        assertEquals(960_000L, byInst.getValue("COOPBK").reportedBalancePaise)
        assertEquals("COOPBK", byInst.getValue("COOPBK").displayName)
        assertEquals(510_000L, byInst.getValue("Unknown Bank").reportedBalancePaise)
        assertEquals("Unknown Bank", byInst.getValue("Unknown Bank").displayName)
    }

    @Test
    fun `standard non-RuPay credit cards classify as POSTED_EXPENSE on CARD rail without inflating RuPay UPI metrics`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "VISA-1",
                    senderAddress = "AX-HDFCBK-T",
                    body = "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. Avl Limit: INR 1,95,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 4, 10, 0),
                ),
                PassbookSmsRecord(
                    smsId = "MC-1",
                    senderAddress = "BZ-ICICIB-T",
                    body = "Rs.3,200.00 spent on ICICI Mastercard Credit Card XX2290 at Croma. Available Credit Limit: INR 96,800.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 4, 11, 0),
                ),
                PassbookSmsRecord(
                    smsId = "AMEX-1",
                    senderAddress = "VM-AMEXIN-T",
                    body = "INR 8,400.00 spent on Amex Credit Card XX7701 at IndiGo. Avl Limit: INR 2,91,600.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 4, 12, 0),
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 12, 0),
            )

        assertEquals(1_660_000L, summary.netSpendPaise)
        assertEquals(3, summary.settledExpenseCount)
        summary.allTransactions.forEach { txn ->
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, txn.state)
            assertEquals(PaymentRail.CARD, txn.paymentRail)
            assertNotNull(txn.availableLimitAfterPaise)
        }
        val ruPayBucket = summary.spendChartBuckets.first { it.key == "rupay_credit_upi" }
        assertEquals(0L, ruPayBucket.amountPaise)
        summary.accounts.forEach { acc ->
            assertEquals(0L, acc.cycleUpiSpendPaise)
            assertNotNull(acc.availableCreditLimitPaise)
        }
        val institutions = summary.accounts.map { it.institution }.toSet()
        assertEquals(setOf("HDFC Credit Card", "ICICI Credit Card", "Amex Credit Card"), institutions)
    }

    @Test
    fun `dynamic transfer counterparties and display titles resolve across card issuers and wallets`() {
        val hdfcBillDebit =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "BILL-HDFC",
                    senderAddress = "BZ-ICICIB-T",
                    body =
                        "INR 14,000.00 debited from ICICI Bank A/c XX5678 to hdfccard@hdfcbank " +
                            "towards HDFC Credit Card XX4821 bill payment. UPI Ref 642000000001.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 10, 0),
                ),
            )!!
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, hdfcBillDebit.state)
        assertEquals("ICICI Bank", hdfcBillDebit.institution)
        assertEquals("credit_card_hdfc_credit_card_4821", hdfcBillDebit.counterpartyAccountId)
        assertEquals("HDFC Card Bill Settlement", hdfcBillDebit.merchantDisplayName)

        val credBillDebit =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "BILL-CRED",
                    senderAddress = "BZ-ICICIB-T",
                    body = "Rs.8,000.00 debited from ICICI A/c XX5678 to cred.club@axisb for Credit Card Bill payment. RRN 642000000002.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 11, 0),
                ),
            )!!
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, credBillDebit.state)
        assertEquals("ICICI Bank", credBillDebit.institution)
        assertEquals("Credit Card Bill Settlement", credBillDebit.merchantDisplayName)

        val amazonLoad =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "WL-AMZ",
                    senderAddress = "VK-AXISBK-T",
                    body = "INR 1,500.00 debited from Axis Bank A/c XX4321 to Amazon Pay Wallet top-up. UPI Ref 642000000003.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 12, 0),
                ),
            )!!
        assertEquals("wallet_amazon_pay_wallet_0000", amazonLoad.counterpartyAccountId)
        assertEquals("Amazon Pay Wallet Load", amazonLoad.merchantDisplayName)

        val phonePeLoad =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "WL-PP",
                    senderAddress = "JM-KOTAKB-T",
                    body = "Rs.750.00 sent from Kotak A/c XX7788 for PhonePe Wallet load. RRN: 642000000004.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 13, 0),
                ),
            )!!
        assertEquals("wallet_phonepe_wallet_0000", phonePeLoad.counterpartyAccountId)
        assertEquals("PhonePe Wallet Load", phonePeLoad.merchantDisplayName)
    }

    @Test
    fun `bank text fallback resolves all 37 banks and preserves principal prefix and priority order`() {
        val noHeader = TraiSenderHeader(dltPrefix = null, principalCode = "", categorySuffix = null)
        for ((token, expected) in allBankTextCases) {
            val body = "inr 500.00 debited from $token a/c xx1234 via upi"
            assertEquals(
                "Bank text mismatch for '$token'",
                expected,
                IndianInstitutionResolver.resolveInstitution(noHeader, body, AccountKind.BANK_ACCOUNT, isRuPay = false),
            )
        }
        assertEquals(
            "HDFC Bank",
            IndianInstitutionResolver.resolveInstitution(noHeader, "₹500 from ippb to hdfc 🎉", AccountKind.BANK_ACCOUNT, isRuPay = false),
        )
        assertEquals(
            "Kotak Bank",
            IndianInstitutionResolver.resolveInstitution(noHeader, "from sbi to kotak a/c", AccountKind.BANK_ACCOUNT, isRuPay = false),
        )
        assertEquals(
            "Bank of Baroda",
            IndianInstitutionResolver.resolveInstitution(noHeader, "from canara to bob a/c", AccountKind.BANK_ACCOUNT, isRuPay = false),
        )
        for ((code, expected) in bankPrefixCases) {
            val hdr = TraiSenderHeader(dltPrefix = "AX", principalCode = code, categorySuffix = 'T')
            assertEquals(
                "Bank prefix mismatch for '$code'",
                expected,
                IndianInstitutionResolver.resolveInstitution(hdr, "debited rs 100", AccountKind.BANK_ACCOUNT, isRuPay = false),
            )
        }
        val conflictHdr = TraiSenderHeader(dltPrefix = "AX", principalCode = "CITIHDFC", categorySuffix = 'T')
        assertEquals(
            "HDFC Bank",
            IndianInstitutionResolver.resolveInstitution(conflictHdr, "debited rs 100", AccountKind.BANK_ACCOUNT, isRuPay = false),
        )
        val sibHdr = TraiSenderHeader(dltPrefix = "AX", principalCode = "SIBSMS", categorySuffix = 'T')
        assertEquals(
            "South Indian Bank",
            IndianInstitutionResolver.resolveInstitution(sibHdr, "debited rs 100", AccountKind.BANK_ACCOUNT, isRuPay = false),
        )
        val cubHdr = TraiSenderHeader(dltPrefix = "AX", principalCode = "CUBANK", categorySuffix = 'T')
        assertEquals(
            "City Union Bank",
            IndianInstitutionResolver.resolveInstitution(cubHdr, "debited rs 100", AccountKind.BANK_ACCOUNT, isRuPay = false),
        )
    }

    @Test
    fun `bank text fallback enforces word boundaries and single-pass exclusion rules`() {
        val noHeader = TraiSenderHeader(dltPrefix = null, principalCode = "", categorySuffix = null)
        val rejectedPartials = listOf("bobbin", "abob", "bob_1", "bob2", "pnbx", "xpnb", "iob2", "biob", "kvb_2", "mkvb")
        for (word in rejectedPartials) {
            assertEquals(
                "Partial word '$word' must not match a bank",
                IndianInstitutionResolver.UNKNOWN_BANK_LABEL,
                IndianInstitutionResolver.resolveInstitution(noHeader, "paid to $word store", AccountKind.BANK_ACCOUNT, isRuPay = false),
            )
        }
        val acceptedWords =
            listOf(
                "pnb" to "PNB Bank",
                "from (bob)-bank" to "Bank of Baroda",
                "bobbin and bob" to "Bank of Baroda",
                "via iob." to "Indian Overseas Bank",
                "kvb/upi" to "Karur Vysya Bank",
            )
        for ((text, expected) in acceptedWords) {
            assertEquals(
                expected,
                IndianInstitutionResolver.resolveInstitution(noHeader, text, AccountKind.BANK_ACCOUNT, isRuPay = false),
            )
        }
        val exclusionCases =
            listOf(
                "paid to cred.club@axis" to IndianInstitutionResolver.UNKNOWN_BANK_LABEL,
                "axis bank payment to cred.club@axis" to IndianInstitutionResolver.UNKNOWN_BANK_LABEL,
                "from sbi to axis via cred.club@axis" to "SBI Bank",
                "from pnb to cred.club@axis via axis" to "PNB Bank",
                "paid to sbicard@upi" to IndianInstitutionResolver.UNKNOWN_BANK_LABEL,
                "paid to sbi card bill" to IndianInstitutionResolver.UNKNOWN_BANK_LABEL,
                "from canara to sbicard@upi" to "Canara Bank",
                "from pnb for sbi card bill" to "PNB Bank",
                "state bank alert for sbi card" to "SBI Bank",
            )
        for ((text, expected) in exclusionCases) {
            assertEquals(
                "Exclusion mismatch for '$text'",
                expected,
                IndianInstitutionResolver.resolveInstitution(noHeader, text, AccountKind.BANK_ACCOUNT, isRuPay = false),
            )
        }
    }

    @Test
    fun `card issuer resolution covers all 21 issuers, VPAs, prefixes, word boundaries, and exclusions`() {
        val noHeader = TraiSenderHeader(dltPrefix = null, principalCode = "", categorySuffix = null)
        for ((token, expected) in allCardIssuerTextCases) {
            val body = "inr 1000 spent on $token credit card"
            assertEquals(
                "Card issuer text mismatch for '$token'",
                expected,
                IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, body),
            )
        }
        for ((vpa, expected) in cardVpaCases) {
            assertEquals("VPA mismatch for '$vpa'", expected, IndianInstitutionResolver.resolveCounterpartyCardIssuer("paid to ${vpa}upi"))
        }
        for ((code, expected) in cardPrefixCases) {
            val hdr = TraiSenderHeader(dltPrefix = "VM", principalCode = code, categorySuffix = 'T')
            assertEquals(
                "Card prefix mismatch for '$code'",
                expected,
                IndianInstitutionResolver.resolveCardReceiptIssuer(hdr, "spent rs 100"),
            )
        }
        assertEquals("SBI", IndianInstitutionResolver.resolveCounterpartyCardIssuer("paid pnbcard@upi and sbicard@upi"))
        assertEquals("SBI", IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "bajaj finserv and sbi"))
        assertEquals("HDFC", IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "onecard and hdfc"))
        assertEquals("PNB", IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "spent on pnbx card"))
        assertNull(IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "spent on bobbin card"))
        assertNull(IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "spent on citicard"))
        assertNull(IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "paid to cred.club@axis"))
        assertNull(IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "axis and cred.club@axis"))
        assertEquals("Kotak", IndianInstitutionResolver.resolveCardReceiptIssuer(noHeader, "kotak and axis via cred.club@axis"))
    }

    @Test
    fun `wallet resolution covers all text and principal tokens in exact priority order`() {
        val noHeader = TraiSenderHeader(dltPrefix = null, principalCode = "", categorySuffix = null)
        for ((token, expected) in walletTextCases) {
            assertEquals(
                "Wallet text mismatch for '$token'",
                expected,
                IndianInstitutionResolver.resolveWalletInstitution(noHeader, "loaded $token"),
            )
        }
        for ((code, expected) in walletPrincipalCases) {
            val hdr = TraiSenderHeader(dltPrefix = "AX", principalCode = code, categorySuffix = 'S')
            assertEquals(
                "Wallet principal mismatch for '$code'",
                expected,
                IndianInstitutionResolver.resolveWalletInstitution(hdr, "wallet topup"),
            )
        }
        assertEquals("Amazon Pay Wallet", IndianInstitutionResolver.resolveWalletInstitution(noHeader, "olamoney and amazon"))
        val conflictHdr = TraiSenderHeader(dltPrefix = "AX", principalCode = "OLAMNYAMZPAY", categorySuffix = 'S')
        assertEquals("Amazon Pay Wallet", IndianInstitutionResolver.resolveWalletInstitution(conflictHdr, "wallet topup"))
        val paytmHdr = TraiSenderHeader(dltPrefix = "AX", principalCode = "PAYTM", categorySuffix = 'S')
        assertEquals("Amazon Pay Wallet", IndianInstitutionResolver.resolveWalletInstitution(paytmHdr, "amazon wallet"))
        assertNull(IndianInstitutionResolver.resolveWalletInstitution(noHeader, "generic transfer"))
    }

    private val allBankTextCases =
        listOf(
            "hdfc" to "HDFC Bank",
            "icici" to "ICICI Bank",
            "kotak" to "Kotak Bank",
            "axis" to "Axis Bank",
            "state bank" to "SBI Bank",
            "sbi" to "SBI Bank",
            "punjab national" to "PNB Bank",
            "pnb" to "PNB Bank",
            "bank of baroda" to "Bank of Baroda",
            "bob" to "Bank of Baroda",
            "canara" to "Canara Bank",
            "union bank" to "Union Bank of India",
            "bank of india" to "Bank of India",
            "indian bank" to "Indian Bank",
            "central bank" to "Central Bank of India",
            "indian overseas" to "Indian Overseas Bank",
            "iob" to "Indian Overseas Bank",
            "uco bank" to "UCO Bank",
            "bank of maharashtra" to "Bank of Maharashtra",
            "indusind" to "IndusInd Bank",
            "yes bank" to "Yes Bank",
            "idfc" to "IDFC First Bank",
            "federal bank" to "Federal Bank",
            "rbl bank" to "RBL Bank",
            "bandhan" to "Bandhan Bank",
            "south indian bank" to "Indian Bank",
            "karnataka bank" to "Karnataka Bank",
            "karur vysya" to "Karur Vysya Bank",
            "kvb" to "Karur Vysya Bank",
            "city union bank" to "Union Bank of India",
            "idbi" to "IDBI Bank",
            "au small finance" to "AU Small Finance Bank",
            "au bank" to "AU Small Finance Bank",
            "equitas" to "Equitas Small Finance Bank",
            "ujjivan" to "Ujjivan Small Finance Bank",
            "standard chartered" to "Standard Chartered",
            "stanchart" to "Standard Chartered",
            "hsbc" to "HSBC",
            "citibank" to "Citibank",
            "citi bank" to "Citibank",
            "dbs bank" to "DBS Bank",
            "digibank" to "DBS Bank",
            "airtel payments bank" to "Airtel Payments Bank",
            "jio payments bank" to "Jio Payments Bank",
            "paytm payments bank" to "Paytm Payments Bank",
            "india post payments" to "India Post Payments Bank",
            "ippb" to "India Post Payments Bank",
        )

    private val bankPrefixCases =
        listOf(
            "HDFC99" to "HDFC Bank",
            "ICICI9" to "ICICI Bank",
            "KOTAK9" to "Kotak Bank",
            "AXIS99" to "Axis Bank",
            "PNB999" to "PNB Bank",
            "CANARA9" to "Canara Bank",
            "IDFC99" to "IDFC First Bank",
            "INDUS9" to "IndusInd Bank",
            "YESB99" to "Yes Bank",
            "FEDB99" to "Federal Bank",
            "RBL999" to "RBL Bank",
            "IDBI99" to "IDBI Bank",
            "HSBC99" to "HSBC",
            "CITI99" to "Citibank",
        )

    private val allCardIssuerTextCases =
        listOf(
            "sbi" to "SBI",
            "state bank" to "SBI",
            "hdfc" to "HDFC",
            "icici" to "ICICI",
            "axis" to "Axis",
            "kotak" to "Kotak",
            "amex" to "Amex",
            "american express" to "Amex",
            "idfc" to "IDFC First",
            "indusind" to "IndusInd",
            "yes bank" to "Yes Bank",
            "rbl" to "RBL",
            "federal" to "Federal Bank",
            "pnb" to "PNB",
            "punjab national" to "PNB",
            "bank of baroda" to "Bank of Baroda",
            "bob" to "Bank of Baroda",
            "canara" to "Canara Bank",
            "union bank" to "Union Bank",
            "au bank" to "AU Bank",
            "au small finance" to "AU Bank",
            "standard chartered" to "Standard Chartered",
            "stanchart" to "Standard Chartered",
            "hsbc" to "HSBC",
            "citibank" to "Citibank",
            "citi " to "Citibank",
            "onecard" to "OneCard",
            "one card" to "OneCard",
            "bajaj finserv" to "Bajaj Finserv",
        )

    private val cardVpaCases =
        listOf(
            "sbicard@" to "SBI",
            "hdfccard@" to "HDFC",
            "icicicard@" to "ICICI",
            "axiscard@" to "Axis",
            "kotakcard@" to "Kotak",
            "amex@" to "Amex",
            "amexcard@" to "Amex",
            "idfccard@" to "IDFC First",
            "rblcard@" to "RBL",
            "induscard@" to "IndusInd",
            "yescard@" to "Yes Bank",
            "bobcard@" to "Bank of Baroda",
            "pnbcard@" to "PNB",
        )

    private val cardPrefixCases =
        listOf(
            "SBI99" to "SBI",
            "HDFC99" to "HDFC",
            "ICICI9" to "ICICI",
            "AXIS99" to "Axis",
            "KOTAK9" to "Kotak",
            "AMEX99" to "Amex",
            "IDFC99" to "IDFC First",
            "INDUS9" to "IndusInd",
            "YESB99" to "Yes Bank",
            "RBL99" to "RBL",
            "PNB99" to "PNB",
            "BOB99" to "Bank of Baroda",
            "CANARA9" to "Canara Bank",
            "HSBC99" to "HSBC",
            "CITI99" to "Citibank",
        )

    private val walletTextCases =
        listOf(
            "amazon" to "Amazon Pay Wallet",
            "phonepe" to "PhonePe Wallet",
            "paytm" to "Paytm Wallet",
            "mobikwik" to "MobiKwik Wallet",
            "freecharge" to "Freecharge Wallet",
            "airtel money" to "Airtel Money Wallet",
            "jiomoney" to "JioMoney Wallet",
            "jio money" to "JioMoney Wallet",
            "ola money" to "Ola Money Wallet",
            "olamoney" to "Ola Money Wallet",
        )

    private val walletPrincipalCases =
        listOf(
            "AMZPAY" to "Amazon Pay Wallet",
            "AMAZON" to "Amazon Pay Wallet",
            "PHONPE" to "PhonePe Wallet",
            "PHONEPE" to "PhonePe Wallet",
            "PAYTM" to "Paytm Wallet",
            "MOBIKW" to "MobiKwik Wallet",
            "MBKWIK" to "MobiKwik Wallet",
            "FREECH" to "Freecharge Wallet",
            "FRCHRG" to "Freecharge Wallet",
            "AIRMNY" to "Airtel Money Wallet",
            "JIOMNY" to "JioMoney Wallet",
            "OLAMNY" to "Ola Money Wallet",
        )
}
