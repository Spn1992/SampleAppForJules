package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.IncomingSms
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Canonical 15-SMS synthetic Indian Passbook corpus (Nov 2026) + follow-up Dec 2026 cycle messages
 * verifying the Settled RRN Ledger with VPA & `last4` Transfer/RuPay Tagging:
 *
 * - SMS-01, SMS-02, SMS-04, SMS-06: 15,000 INR mandate cap + three 24-hour pre-debit alerts
 *   (excluded at extraction time -> 0 Passbook debit rows, 4 pre-debit & mandate cap SMS ignored).
 * - SMS-03 (649 INR Netflix), SMS-05 (5,000 INR Zerodha Coin SIP), SMS-12 (350 INR Namma Metro via Paytm Wallet),
 *   SMS-14 (500 INR DMart): book immediately as confirmed settled expenses (past-tense verb + settled ref).
 * - SMS-07 (2,400 INR Swiggy) & SMS-08 (3,600 INR BigBasket): prompt "Link RuPay Card" on first sight,
 *   then track under `SBI RuPay Card ··9012` liability without reducing `HDFC ··1234` bank balance.
 * - SMS-09 (6,000 INR to `sbicard.9012@sbi`) & SMS-11 (1,000 INR to `paytmaddmoney@paytm`):
 *   appear in "Needs Review"; confirming "Mark as Transfer" removes 7,000 INR from spend (19,499 -> 12,499 INR).
 * - SMS-10: 6,000 INR SBI RuPay Card repayment receipt updating card Avl Limit.
 * - SMS-13: 1,200 INR failed UPI debit -> dropped.
 * - SMS-15: 500 INR duplicate GPay DMart alert sharing RRN 633311112222 -> deduplicated.
 */
object SettledRrnBenchmarkCorpus {
    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    fun istEpochMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(IST).toInstant().toEpochMilli()

    fun novemberFifteenSmsCorpus(): List<IncomingSms> = listOf(
        IncomingSms(
            messageId = "SMS-01",
            sender = "AD-HDFCBK-T",
            body = "UPI AutoPay mandate registered for BESCOM up to max amount INR 15,000.00 from HDFC Bank A/c XX1234. UMN: BESCOM9988@okhdfcbank. Amt not debited now.",
            timestampEpochMs = istEpochMillis(2026, 11, 1, 10, 15),
        ),
        IncomingSms(
            messageId = "SMS-02",
            sender = "AD-HDFCBK-T",
            body = "Pre-debit notification: INR 649.00 will be debited on 05 Nov 2026 from HDFC Bank A/c XX1234 towards Netflix AutoPay. Mandate Ref: UMN1122@okhdfcbank.",
            timestampEpochMs = istEpochMillis(2026, 11, 4, 9, 30),
        ),
        IncomingSms(
            messageId = "SMS-03",
            sender = "AD-HDFCBK-T",
            body = "INR 649.00 debited from HDFC Bank A/c 50100099881234 to Netflix via UPI AutoPay. UPI Ref No 630910004455. Avl Bal: INR 53,351.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 5, 9, 45),
        ),
        IncomingSms(
            messageId = "SMS-04",
            sender = "AD-HDFCBK-T",
            body = "RBI 24h Alert: INR 5,000.00 will be debited on 10 Nov 2026 from HDFC Bank A/c XX1234 towards Zerodha Coin SIP. UMN: ZERODHA99@okhdfcbank.",
            timestampEpochMs = istEpochMillis(2026, 11, 9, 10, 0),
        ),
        IncomingSms(
            messageId = "SMS-05",
            sender = "AD-HDFCBK-T",
            body = "INR 5,000.00 debited from HDFC Bank A/c XX1234 to Zerodha Coin SIP via UPI AutoPay. RRN 631499887766. Avl Bal: INR 48,351.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 10, 10, 20),
        ),
        IncomingSms(
            messageId = "SMS-06",
            sender = "AD-HDFCBK-T",
            body = "Pre-debit notice: INR 1,499.00 will be debited on 15 Nov 2026 from HDFC Bank A/c XX1234 towards Annual Gym Plan. Mandate UMN5544. Pause/cancel in UPI app if not required.",
            timestampEpochMs = istEpochMillis(2026, 11, 14, 9, 0),
        ),
        IncomingSms(
            messageId = "SMS-07",
            sender = "VM-SBICRD-T",
            body = "INR 2,400.00 spent on SBI RuPay Credit Card XX9012 via UPI at Swiggy. RRN 632244556677. Avl Limit: INR 97,600.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 18, 20, 10),
        ),
        IncomingSms(
            messageId = "SMS-08",
            sender = "VM-SBICRD-T",
            body = "INR 3,600.00 spent on SBI RuPay Credit Card 4321876509879012 via UPI at BigBasket. UPI Ref No 632477889900. Avl Limit: INR 94,000.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 20, 18, 40),
        ),
        IncomingSms(
            messageId = "SMS-09",
            sender = "AD-HDFCBK-T",
            body = "INR 6,000.00 debited from HDFC Bank A/c XX1234 to VPA sbicard.9012@sbi towards SBI RuPay Card XX9012 bill settlement. RRN 632911002233. Avl Bal: INR 42,351.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 25, 11, 5),
        ),
        IncomingSms(
            messageId = "SMS-10",
            sender = "VM-SBICRD-T",
            body = "Payment of INR 6,000.00 received towards SBI RuPay Credit Card XX9012. UPI Ref No 632911002233. Avl Limit: INR 1,00,000.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 25, 11, 6),
        ),
        IncomingSms(
            messageId = "SMS-11",
            sender = "AD-HDFCBK-T",
            body = "INR 1,000.00 debited from HDFC Bank A/c XX1234 to VPA paytmaddmoney@paytm for Paytm Wallet Top-up. UPI Ref No 633155667788. Avl Bal: INR 41,351.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 27, 14, 20),
        ),
        IncomingSms(
            messageId = "SMS-12",
            sender = "AX-PAYTMB-T",
            body = "INR 350.00 paid from Paytm Wallet XX4411 at Namma Metro. Txn ID 9900112233. Wallet Bal: INR 650.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 28, 9, 15),
        ),
        IncomingSms(
            messageId = "SMS-13",
            sender = "AD-HDFCBK-T",
            body = "UPI transaction of INR 1,200.00 from HDFC Bank A/c XX1234 to Flipkart failed due to bank timeout. Amount not debited.",
            timestampEpochMs = istEpochMillis(2026, 11, 29, 17, 25),
        ),
        IncomingSms(
            messageId = "SMS-14",
            sender = "AD-HDFCBK-T",
            body = "INR 500.00 debited from HDFC Bank A/c XX1234 to DMart via UPI. RRN 633311112222. Avl Bal: INR 40,851.00.",
            timestampEpochMs = istEpochMillis(2026, 11, 29, 17, 30),
        ),
        IncomingSms(
            messageId = "SMS-15",
            sender = "QP-GPAYIN-S",
            body = "You paid INR 500.00 to DMart via UPI. UPI Ref No 633311112222.",
            timestampEpochMs = istEpochMillis(2026, 11, 29, 17, 31),
        ),
    )

    /**
     * Subsequent December 2026 alerts verifying saved VPA & `last4` rules auto-classify without prompts.
     */
    fun decemberFollowUpCorpus(): List<IncomingSms> = listOf(
        IncomingSms(
            messageId = "DEC-01",
            sender = "VM-SBICRD-T",
            body = "INR 1,800.00 spent on SBI RuPay Credit Card XX9012 via UPI at Zomato. RRN 635011223344. Avl Limit: INR 98,200.00.",
            timestampEpochMs = istEpochMillis(2026, 12, 12, 20, 5),
        ),
        IncomingSms(
            messageId = "DEC-02",
            sender = "AD-HDFCBK-T",
            body = "INR 1,800.00 debited from HDFC Bank A/c XX1234 to VPA sbicard.9012@sbi towards SBI RuPay Card XX9012 bill settlement. RRN 635599887766. Avl Bal: INR 39,051.00.",
            timestampEpochMs = istEpochMillis(2026, 12, 25, 11, 0),
        ),
        IncomingSms(
            messageId = "DEC-03",
            sender = "AD-HDFCBK-T",
            body = "INR 500.00 debited from HDFC Bank A/c XX1234 to VPA paytmaddmoney@paytm for Paytm Wallet Top-up. UPI Ref No 635611223344. Avl Bal: INR 38,551.00.",
            timestampEpochMs = istEpochMillis(2026, 12, 26, 15, 10),
        ),
    )

    fun fifteenSmsNovember2026(): List<IncomingSms> = novemberFifteenSmsCorpus()

    fun decemberFollowUpSettlements(): List<IncomingSms> = decemberFollowUpCorpus()
}
