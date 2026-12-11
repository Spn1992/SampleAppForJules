package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Canonical 15-SMS synthetic Indian Passbook corpus (Nov 2026) covering:
 * - SMS-01: 15,000 INR BESCOM variable e-mandate registration cap (RBI Circular 447 & S-518)
 * - SMS-02 & SMS-03: Netflix 649 INR 24h pre-debit notice + settled 12-digit RRN debit (RBI Circular 1324)
 * - SMS-04 & SMS-05: BESCOM 5,000 INR 24h pre-debit notice + settled 12-digit RRN debit
 * - SMS-06: Annual Gym Plan 1,499 INR opted-out 24h pre-debit notice (expires cleanly 48h after 15 Nov)
 * - SMS-07 & SMS-08: 2,400 INR + 3,600 INR (6,000 INR total) SBI RuPay Credit Card on UPI spends (RBI Release 334)
 * - SMS-09, SMS-10, SMS-11: SBI Card Bill Settlement (6,000 INR bank debit + paired card receipt) & Paytm Wallet Load (1,000 INR) -> INTERNAL_TRANSFER
 * - SMS-12: 350 INR Namma Metro spend via Paytm Wallet -> POSTED_EXPENSE
 * - SMS-13: Duplicate UPI app alert for DMart 500 INR sharing RRN 633311112222 -> deduplicated
 * - SMS-14: Declined UPI debit of 1,200 INR -> ignored as failed
 * - SMS-15: DMart 500 INR settled HDFC Bank UPI debit (RRN 633311112222, Avl Bal 40,851 INR on 29 Nov) -> POSTED_EXPENSE
 *
 * Ground-truth net monthly spend: 12,499 INR across 6 settled expense entries.
 * Baseline SPEC.md 4.6 naive spend: 41,647 INR (+233.2% overstatement / 29,148 INR phantom debits).
 */
object SamplePassbookCorpus {
    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    fun istEpochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, minute)
            .atZone(IST)
            .toInstant()
            .toEpochMilli()

    val NOV_15_PRE_DEBIT_WINDOW_MILLIS: Long = istEpochMillis(2026, 11, 15, 12, 0)
    val NOV_30_MONTH_END_MILLIS: Long = istEpochMillis(2026, 11, 30, 20, 0)

    fun fifteenSmsBenchmarkCorpus(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "SMS-01",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "UPI AutoPay mandate registered for BESCOM up to max amount INR 15,000.00 " +
                        "from HDFC Bank A/c XX1234. UMN: BESCOM9988@okhdfcbank. Amt not debited now.",
                timestampEpochMillis = istEpochMillis(2026, 11, 1, 10, 15),
            ),
            PassbookSmsRecord(
                smsId = "SMS-02",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notification: INR 649.00 will be debited on 05 Nov 2026 " +
                        "from HDFC Bank A/c XX1234 towards Netflix AutoPay. Mandate Ref: UMN1122@okhdfcbank.",
                timestampEpochMillis = istEpochMillis(2026, 11, 4, 9, 30),
            ),
            PassbookSmsRecord(
                smsId = "SMS-03",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 649.00 debited from HDFC Bank A/c 50100099881234 to Netflix Entertainment Pvt Ltd " +
                        "via UPI AutoPay. UPI Ref 630910004455. Avl Bal: INR 53,351.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 5, 9, 45),
            ),
            PassbookSmsRecord(
                smsId = "SMS-04",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "RBI 24h Alert: INR 5,000.00 will be debited on 10 Nov 2026 " +
                        "from HDFC Bank A/c XX1234 for BESCOM Electricity bill. UMN: BESCOM9988@okhdfcbank.",
                timestampEpochMillis = istEpochMillis(2026, 11, 9, 10, 0),
            ),
            PassbookSmsRecord(
                smsId = "SMS-05",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 5,000.00 debited from HDFC Bank A/c XX1234 to BESCOM BLR via UPI AutoPay. " +
                        "RRN: 631420008899. Avl Bal: INR 48,351.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 10, 10, 20),
            ),
            PassbookSmsRecord(
                smsId = "SMS-06",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 1,499.00 will be debited on 15 Nov 2026 from HDFC Bank A/c XX1234 " +
                        "towards Annual Gym Plan. Mandate UMN5544. Pause/cancel in UPI app if not required.",
                timestampEpochMillis = istEpochMillis(2026, 11, 14, 9, 0),
            ),
            PassbookSmsRecord(
                smsId = "SMS-07",
                senderAddress = "VM-SBICRD-T",
                body =
                    "INR 2,400.00 spent on SBI RuPay Credit Card XX9012 via UPI at Swiggy. " +
                        "UPI Ref 632233445566. Avl Limit: INR 91,600.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 18, 20, 10),
            ),
            PassbookSmsRecord(
                smsId = "SMS-08",
                senderAddress = "VM-SBICRD-T",
                body =
                    "INR 3,600.00 spent on SBI RuPay Credit Card 4321876509879012 via UPI at BigBasket. " +
                        "UPI Ref 632477889900. Avl Limit: INR 88,000.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 20, 18, 40),
            ),
            PassbookSmsRecord(
                smsId = "SMS-09",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 6,000.00 debited from HDFC Bank A/c XX1234 to VPA sbicard@sbi towards SBI RuPay Card XX9012 " +
                        "bill settlement. UPI Ref 632911223344. Avl Bal: INR 42,351.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 25, 11, 5),
            ),
            PassbookSmsRecord(
                smsId = "SMS-10",
                senderAddress = "VM-SBICRD-T",
                body =
                    "Payment of INR 6,000.00 received towards SBI RuPay Credit Card XX9012. " +
                        "UPI Ref 632911223344. Avl Limit: INR 94,000.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 25, 11, 6),
            ),
            PassbookSmsRecord(
                smsId = "SMS-11",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 1,000.00 debited from HDFC Bank A/c XX1234 to paytmaddmoney@paytm " +
                        "for Paytm Wallet Load. UPI Ref 633155667788. Avl Bal: INR 41,351.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 27, 14, 20),
            ),
            PassbookSmsRecord(
                smsId = "SMS-12",
                senderAddress = "AX-PAYTMB-T",
                body = "INR 350.00 paid from Paytm Wallet XX0001 at Namma Metro. Wallet Bal: INR 650.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 28, 9, 15),
            ),
            PassbookSmsRecord(
                smsId = "SMS-13",
                senderAddress = "QP-GPAYIN-S",
                body = "You paid INR 500.00 to DMart via UPI. UPI Ref 633311112222.",
                timestampEpochMillis = istEpochMillis(2026, 11, 29, 17, 30),
            ),
            PassbookSmsRecord(
                smsId = "SMS-14",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "UPI transaction of INR 1,200.00 from HDFC Bank A/c XX1234 to Flipkart " +
                        "failed due to bank timeout. Amount not debited.",
                timestampEpochMillis = istEpochMillis(2026, 11, 29, 17, 35),
            ),
            PassbookSmsRecord(
                smsId = "SMS-15",
                senderAddress = "AD-HDFCBK-T",
                body = "INR 500.00 debited from HDFC Bank A/c XX1234 to DMart via UPI. UPI Ref 633311112222. Avl Bal: INR 40,851.00.",
                timestampEpochMillis = istEpochMillis(2026, 11, 29, 17, 31),
            ),
        )
}
