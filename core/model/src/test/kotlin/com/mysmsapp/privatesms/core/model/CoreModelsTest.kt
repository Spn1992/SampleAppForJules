package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoreModelsTest {
    @Test
    fun `offline flavor disables backup network capability`() {
        assertTrue(DistributionFlavor.STANDARD.supportsBackupNetwork)
        assertFalse(DistributionFlavor.OFFLINE.supportsBackupNetwork)
    }

    @Test
    fun `legacy v1 SmsMessageRecord and FinanceTransactionRecord JSON deserialize with backward-compatible defaults`() {
        val json = Json { ignoreUnknownKeys = true }
        val legacySmsJson =
            """
            {
              "address": "+919876543210",
              "timestampEpochMs": 1764900001000,
              "body": "Legacy v1 SMS",
              "isIncoming": false,
              "simSlot": 2,
              "isStarred": true,
              "category": "Transactions",
              "labels": ["Banking"],
              "providerMessageId": 42
            }
            """.trimIndent()
        val sms = json.decodeFromString<SmsMessageRecord>(legacySmsJson)
        assertNull(sms.smsType)
        assertTrue(sms.isRead)
        assertTrue(sms.isSeen)
        assertFalse(sms.isIncoming)
        assertEquals(42L, sms.providerMessageId)

        val legacyFinanceJson =
            """
            {
              "id": "tx-v1",
              "institution": "AX-HDFCBK-S",
              "isCredit": false,
              "amountMinorUnits": 150000,
              "currency": "INR",
              "maskedAccountLast4": "4821",
              "timestampEpochMs": 1764900001000,
              "sourceMessageFingerprint": "fp-1"
            }
            """.trimIndent()
        val finance = json.decodeFromString<FinanceTransactionRecord>(legacyFinanceJson)
        assertNull(finance.merchantOrPayee)
        assertNull(finance.availableBalancePaise)
        assertNull(finance.referenceId)
        assertNull(finance.parsedAmountPaise)
        assertEquals(150_000L, finance.amountMinorUnits)
    }

    @Test
    fun `ComposeDraftPayload defaults attachmentUris to empty list and preserves populated media URIs`() {
        val defaultDraft = ComposeDraftPayload(recipients = "+919876543210", body = "Hello")
        assertEquals("+919876543210", defaultDraft.recipients)
        assertEquals("Hello", defaultDraft.body)
        assertTrue(defaultDraft.attachmentUris.isEmpty())

        val sharedUris = listOf("content://media/external/images/media/101", "content://media/external/images/media/102")
        val mmsDraft =
            ComposeDraftPayload(
                recipients = "+919876543210",
                body = "Photos attached",
                attachmentUris = sharedUris,
            )
        assertEquals(sharedUris, mmsDraft.attachmentUris)
    }

    @Test
    fun `ScheduleFrequency MONTHLY formats summary and round-trips through JSON`() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals("Monthly", ScheduleFrequency.MONTHLY.label)

        val monthlyWifi =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.MONTHLY,
                hourOfDay = 2,
                minute = 0,
                wifiOnlyForDriveMirror = true,
            )
        assertEquals("Monthly at 02:00 AM · Wi-Fi only", monthlyWifi.formatSummary())

        val monthlyAnyNetwork =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.MONTHLY,
                hourOfDay = 14,
                minute = 30,
                wifiOnlyForDriveMirror = false,
            )
        assertEquals("Monthly at 02:30 PM", monthlyAnyNetwork.formatSummary())

        val encoded = json.encodeToString(BackupScheduleConfig.serializer(), monthlyWifi)
        val decoded = json.decodeFromString<BackupScheduleConfig>(encoded)
        assertEquals(monthlyWifi, decoded)
    }

    @Test
    fun `InboxThreadSummary draft fields default safely and derive hasDraft from draftPreview`() {
        val baseThread =
            InboxThreadSummary(
                threadKey = "thread:1",
                threadId = 1L,
                senderAddress = "+919876543210",
                displayTitle = "Asha",
                avatarInitials = "A",
                snippet = "See you tomorrow",
                isMms = false,
                timestampEpochMs = 1_764_900_000_000L,
                formattedTimestamp = "10:00 AM",
                unreadCount = 0,
            )
        assertNull(baseThread.draftPreview)
        assertFalse(baseThread.hasDraft)

        val textDraftThread =
            baseThread.copy(
                draftPreview = "On my way in 10 mins",
                hasDraft = true,
            )
        assertEquals("On my way in 10 mins", textDraftThread.draftPreview)
        assertTrue(textDraftThread.hasDraft)

        val derivedDraftThread =
            InboxThreadSummary(
                threadKey = "thread:2",
                threadId = 2L,
                senderAddress = "+919876543210",
                displayTitle = "Asha",
                avatarInitials = "A",
                snippet = "Last sent",
                isMms = false,
                timestampEpochMs = 1_764_900_000_000L,
                formattedTimestamp = "10:05 AM",
                unreadCount = 0,
                draftPreview = "Draft reply",
            )
        assertTrue(derivedDraftThread.hasDraft)

        val attachmentOnlyDraftThread =
            InboxThreadSummary(
                threadKey = "thread:3",
                threadId = 3L,
                senderAddress = "+919876543210",
                displayTitle = "Asha",
                avatarInitials = "A",
                snippet = "Last sent",
                isMms = false,
                timestampEpochMs = 1_764_900_000_000L,
                formattedTimestamp = "10:06 AM",
                unreadCount = 0,
                draftPreview = null,
                hasDraft = true,
            )
        assertNull(attachmentOnlyDraftThread.draftPreview)
        assertTrue(attachmentOnlyDraftThread.hasDraft)
    }

    @Test
    fun `InboxThreadSummary failedMessageCount defaults to 0 and derives hasFailedMessage`() {
        val cleanThread =
            InboxThreadSummary(
                threadKey = "thread:4",
                threadId = 4L,
                senderAddress = "+919876543210",
                displayTitle = "Asha",
                avatarInitials = "A",
                snippet = "Last sent",
                isMms = false,
                timestampEpochMs = 1_764_900_000_000L,
                formattedTimestamp = "10:07 AM",
                unreadCount = 0,
            )
        assertEquals(0, cleanThread.failedMessageCount)
        assertFalse(cleanThread.hasFailedMessage)

        val failedThread = cleanThread.copy(failedMessageCount = 2)
        assertEquals(2, failedThread.failedMessageCount)
        assertTrue(failedThread.hasFailedMessage)
    }

    @Test
    fun `InboxSwipeAction supports OFF, PIN, MUTE, and SNOOZE storage round-trips and role requirements`() {
        assertFalse(InboxSwipeAction.OFF.requiresDefaultSmsRole)
        assertFalse(InboxSwipeAction.PIN.requiresDefaultSmsRole)
        assertFalse(InboxSwipeAction.MUTE.requiresDefaultSmsRole)
        assertFalse(InboxSwipeAction.SNOOZE.requiresDefaultSmsRole)
        assertTrue(InboxSwipeAction.MARK_READ_UNREAD.requiresDefaultSmsRole)
        assertTrue(InboxSwipeAction.MOVE_TO_TRASH.requiresDefaultSmsRole)
        assertEquals(InboxSwipeAction.MARK_READ_UNREAD, InboxSwipeAction.DEFAULT_LEFT)
        assertEquals(InboxSwipeAction.MOVE_TO, InboxSwipeAction.DEFAULT_RIGHT)

        assertEquals(
            InboxSwipeAction.OFF,
            InboxSwipeAction.fromStorageName("off", InboxSwipeAction.DEFAULT_LEFT),
        )
        assertEquals(
            InboxSwipeAction.PIN,
            InboxSwipeAction.fromStorageName("PIN", InboxSwipeAction.DEFAULT_RIGHT),
        )
        assertEquals(
            InboxSwipeAction.MUTE,
            InboxSwipeAction.fromStorageName("mute", InboxSwipeAction.DEFAULT_LEFT),
        )
        assertEquals(
            InboxSwipeAction.SNOOZE,
            InboxSwipeAction.fromStorageName("SNOOZE", InboxSwipeAction.DEFAULT_RIGHT),
        )
        assertEquals(
            InboxSwipeAction.DEFAULT_LEFT,
            InboxSwipeAction.fromStorageName("unknown_value", InboxSwipeAction.DEFAULT_LEFT),
        )
    }

    @Test
    fun `ReminderType DELIVERY and EVENT map to PII-free CUSTOM_REMINDER in Direct Boot`() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(DirectBootItemType.CUSTOM_REMINDER, ReminderType.DELIVERY.toDirectBootItemType())
        assertEquals(DirectBootItemType.CUSTOM_REMINDER, ReminderType.EVENT.toDirectBootItemType())

        assertEquals(
            ReminderType.DELIVERY,
            json.decodeFromString<ReminderType>(json.encodeToString(ReminderType.serializer(), ReminderType.DELIVERY)),
        )
        assertEquals(
            ReminderType.EVENT,
            json.decodeFromString<ReminderType>(json.encodeToString(ReminderType.serializer(), ReminderType.EVENT)),
        )
    }
}
