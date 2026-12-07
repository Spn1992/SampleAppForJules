package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.SenderAddressNormalizer

interface SmsRestoreStore {
    fun currentMessages(): List<SmsMessageRecord>
    fun replaceAllMessages(messages: List<SmsMessageRecord>)
    fun currentSenderRules(): List<SenderRuleRecord>
    fun replaceSenderRules(rules: List<SenderRuleRecord>)
    fun currentReminders(): List<ReminderRecord>
    fun replaceReminders(reminders: List<ReminderRecord>)
    fun currentFinanceTransactions(): List<FinanceTransactionRecord>
    fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>)

    fun currentVaultedSms(): List<VaultedSmsBackupRecord> = emptyList()
    fun replaceVaultedSms(vaultedSms: List<VaultedSmsBackupRecord>) {}
    fun currentVaultedMms(): List<VaultedMmsBackupRecord> = emptyList()
    fun replaceVaultedMms(vaultedMms: List<VaultedMmsBackupRecord>) {}

    /**
     * Merges vaulted SMS and MMS conversations from an E2E encrypted `.psmsbak` archive directly
     * into Private Vault custody without writing cleartext rows to `TelephonyProvider`.
     */
    fun importVaultedRecords(
        vaultedSms: List<VaultedSmsBackupRecord>,
        vaultedMms: List<VaultedMmsBackupRecord>,
    ): Int {
        if (vaultedSms.isEmpty() && vaultedMms.isEmpty()) return 0
        val existingSmsFps = currentVaultedSms().map { it.restoreFingerprint }.toSet()
        val newVaultedSms = vaultedSms.filter { it.restoreFingerprint !in existingSmsFps }
        if (newVaultedSms.isNotEmpty()) {
            replaceVaultedSms(currentVaultedSms() + newVaultedSms)
        }

        val existingMmsFps = currentVaultedMms().map { it.restoreFingerprint }.toSet()
        val newVaultedMms = vaultedMms.filter { it.restoreFingerprint !in existingMmsFps }
        if (newVaultedMms.isNotEmpty()) {
            replaceVaultedMms(currentVaultedMms() + newVaultedMms)
        }
        return newVaultedSms.size + newVaultedMms.size
    }
}

class InMemorySmsRestoreStore(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialRules: List<SenderRuleRecord> = emptyList(),
    initialReminders: List<ReminderRecord> = emptyList(),
    initialFinance: List<FinanceTransactionRecord> = emptyList(),
    initialVaultedSms: List<VaultedSmsBackupRecord> = emptyList(),
    initialVaultedMms: List<VaultedMmsBackupRecord> = emptyList(),
) : SmsRestoreStore {
    private val messages = initialMessages.toMutableList()
    private val rules = initialRules.toMutableList()
    private val reminders = initialReminders.toMutableList()
    private val finance = initialFinance.toMutableList()
    private val vaultedSms = initialVaultedSms.toMutableList()
    private val vaultedMms = initialVaultedMms.toMutableList()

    override fun currentMessages(): List<SmsMessageRecord> = messages.toList()
    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        this.messages.clear()
        this.messages.addAll(messages)
    }

    override fun currentSenderRules(): List<SenderRuleRecord> = rules.toList()
    override fun replaceSenderRules(rules: List<SenderRuleRecord>) {
        this.rules.clear()
        this.rules.addAll(rules)
    }

    override fun currentReminders(): List<ReminderRecord> = reminders.toList()
    override fun replaceReminders(reminders: List<ReminderRecord>) {
        this.reminders.clear()
        this.reminders.addAll(reminders)
    }

    override fun currentFinanceTransactions(): List<FinanceTransactionRecord> = finance.toList()
    override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        this.finance.clear()
        this.finance.addAll(transactions)
    }

    override fun currentVaultedSms(): List<VaultedSmsBackupRecord> = vaultedSms.toList()
    override fun replaceVaultedSms(vaultedSms: List<VaultedSmsBackupRecord>) {
        this.vaultedSms.clear()
        this.vaultedSms.addAll(vaultedSms)
    }

    override fun currentVaultedMms(): List<VaultedMmsBackupRecord> = vaultedMms.toList()
    override fun replaceVaultedMms(vaultedMms: List<VaultedMmsBackupRecord>) {
        this.vaultedMms.clear()
        this.vaultedMms.addAll(vaultedMms)
    }
}

sealed interface RestoreOutcome {
    data class Completed(val summary: RestoreSummary) : RestoreOutcome
    data class ConfirmationRequired(
        val conflictingMessageCount: Int,
        val totalArchiveMessages: Int,
        val verifiedPayloadSha256: String,
    ) : RestoreOutcome
}

object MessageDeduplicator {
    private val addressNormalizer = SenderAddressNormalizer()
    private val fingerprinter = RestoreFingerprinter(addressNormalizer)

    /**
     * Computes deterministic canonical SMS restore fingerprint (`restore-fingerprint:v2:sms`)
     * from normalized address, millisecond EpochMillis timestamp, SMS direction/type, and Unicode NFC body text.
     */
    fun messageFingerprint(record: SmsMessageRecord): String {
        val messageType = if (record.isIncoming) {
            Telephony.Sms.MESSAGE_TYPE_INBOX
        } else {
            Telephony.Sms.MESSAGE_TYPE_SENT
        }
        return messageFingerprint(
            address = record.address,
            timestampEpochMs = record.timestampEpochMs,
            body = record.body,
            messageType = messageType,
        )
    }

    fun messageFingerprint(
        address: String,
        timestampEpochMs: Long,
        body: String,
        messageType: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): String {
        return fingerprinter.fingerprintSms(
            address = address,
            timestamp = EpochMillis(timestampEpochMs),
            body = body,
            messageType = messageType,
        ).value
    }

    fun slotIdentityKey(record: SmsMessageRecord): String {
        val providerId = record.providerMessageId
        return if (providerId != null) {
            "provider:$providerId"
        } else {
            val messageType = if (record.isIncoming) {
                Telephony.Sms.MESSAGE_TYPE_INBOX
            } else {
                Telephony.Sms.MESSAGE_TYPE_SENT
            }
            "slot:${normalizeAddress(record.address)}|${record.timestampEpochMs}|$messageType"
        }
    }

    fun normalizeAddress(rawAddress: String): String = addressNormalizer.normalize(rawAddress)
}

class BackupRestoreManager(
    private val store: SmsRestoreStore,
    private val logger: PrivacySafeLogger,
) {
    /**
     * Verifies and restores a `.psmsbak` archive (from SAF or browser download) on any device
     * regardless of APK keystore, enforcing deduplication by `(address, timestamp, bodyHash)` and
     * never overwriting existing SMS messages without explicit user confirmation.
     */
    fun restoreFromArchiveBytes(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
    ): RestoreOutcome {
        val verified = PsmsbakArchiveCodec.decryptAndVerify(archiveBytes, credential)
        val payload: BackupPayload = verified.payload

        val existingMessages = store.currentMessages()
        val existingByFingerprint = existingMessages.associateBy { MessageDeduplicator.messageFingerprint(it) }
            .toMutableMap()
        val existingBySlot = existingMessages.associateBy { MessageDeduplicator.slotIdentityKey(it) }
            .toMutableMap()

        // Detect conflicts where an existing message occupies the same slot/providerId with a different body hash.
        val conflictingIncoming = payload.messages.filter { incoming ->
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            if (fp in existingByFingerprint) {
                false
            } else {
                val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
                slotKey in existingBySlot
            }
        }

        if (conflictingIncoming.isNotEmpty() &&
            conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION
        ) {
            logger.warn(
                event = "restore_confirmation_required",
                attributes = mapOf("archiveCount" to payload.messages.size.toString()),
            )
            return RestoreOutcome.ConfirmationRequired(
                conflictingMessageCount = conflictingIncoming.size,
                totalArchiveMessages = payload.messages.size,
                verifiedPayloadSha256 = verified.header.payloadSha256Hex,
            )
        }

        val mergedMessages = existingMessages.toMutableList()
        var insertedCount = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0

        for (incoming in payload.messages) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            val exactExisting = existingByFingerprint[fp]
            if (exactExisting != null) {
                duplicatesSkipped++
                // Non-destructively enrich metadata (starred, labels, non-default category) without overwriting SMS body.
                val enriched = exactExisting.copy(
                    isStarred = exactExisting.isStarred || incoming.isStarred,
                    category = if (exactExisting.category == "Personal" && incoming.category != "Personal") {
                        incoming.category
                    } else {
                        exactExisting.category
                    },
                    labels = (exactExisting.labels + incoming.labels).distinct(),
                )
                if (enriched != exactExisting) {
                    val idx = mergedMessages.indexOfFirst { MessageDeduplicator.messageFingerprint(it) == fp }
                    if (idx >= 0) mergedMessages[idx] = enriched
                    existingByFingerprint[fp] = enriched
                }
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            val conflictingExisting = existingBySlot[slotKey]
            if (conflictingExisting != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val idx = mergedMessages.indexOfFirst { MessageDeduplicator.slotIdentityKey(it) == slotKey }
                    if (idx >= 0) {
                        mergedMessages[idx] = incoming
                    } else {
                        mergedMessages.add(incoming)
                    }
                    existingBySlot[slotKey] = incoming
                    existingByFingerprint[fp] = incoming
                    conflictsOverwritten++
                } else {
                    conflictsPreserved++
                }
                continue
            }

            mergedMessages.add(incoming)
            existingByFingerprint[fp] = incoming
            existingBySlot[slotKey] = incoming
            insertedCount++
        }

        mergedMessages.sortBy { it.timestampEpochMs }
        store.replaceAllMessages(mergedMessages)

        // Merge sender rules, reminders, and finance transactions idempotently.
        val mergedRules = (store.currentSenderRules() + payload.senderRules)
            .groupBy { it.senderPattern }
            .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
        val rulesAdded = mergedRules.size - store.currentSenderRules().size
        store.replaceSenderRules(mergedRules)

        val existingReminderIds = store.currentReminders().map { it.id }.toSet()
        val newReminders = payload.reminders.filter { it.id !in existingReminderIds }
        store.replaceReminders(store.currentReminders() + newReminders)

        val existingFinanceIds = store.currentFinanceTransactions().map { it.id }.toSet()
        val newFinance = payload.financeTransactions.filter { it.id !in existingFinanceIds }
        store.replaceFinanceTransactions(store.currentFinanceTransactions() + newFinance)

        val vaultedRestoredCount = store.importVaultedRecords(
            vaultedSms = payload.vaultedSmsMessages,
            vaultedMms = payload.vaultedMmsMessages,
        )

        logger.info(
            event = "restore_completed",
            attributes = mapOf(
                "insertedCount" to insertedCount.toString(),
                "duplicatesSkipped" to duplicatesSkipped.toString(),
                "vaultedRestoredCount" to vaultedRestoredCount.toString(),
                "schemaVersion" to payload.schemaVersion.toString(),
            ),
        )

        return RestoreOutcome.Completed(
            RestoreSummary(
                totalInArchive = payload.messages.size,
                messagesInserted = insertedCount,
                duplicatesSkipped = duplicatesSkipped,
                conflictsPreserved = conflictsPreserved,
                conflictsOverwritten = conflictsOverwritten,
                rulesMerged = rulesAdded.coerceAtLeast(0),
                remindersMerged = newReminders.size,
                financeRecordsMerged = newFinance.size,
                verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                vaultedChatsRestored = vaultedRestoredCount,
            ),
        )
    }
}
