# Database Schema

`MySMSApp` follows a strict split-storage model (Spec Section 6):
1. **Canonical Message Source of Truth:** Android's system `Telephony.Mms` / `Telephony.Sms` ContentProvider (`content://mms`, `content://mms/#/part`, `content://mms/#/addr`). Plaintext message bodies and media blobs live in the OS provider so switching default SMS apps never loses user history.
2. **Encrypted Application Database (`PrivateSmsDatabase`):** Room + SQLCipher 4 (`mysmsapp_encrypted.db`) stores derived metadata, transfer retry states, SIM subscription mappings, and part MIME/size summaries—**without** duplicating raw media blobs or plaintext bodies in the MMS metadata tables.

## Entity-Relationship Diagram

```mermaid
erDiagram
    MMS_MESSAGE_META ||--o{ MMS_ATTACHMENT_META : "has parts"

    MMS_MESSAGE_META {
        long id PK
        long provider_mms_id UK "References Telephony.Mms._ID"
        long thread_id "Indexed"
        int subscription_id "SIM subId"
        string direction "INBOUND | OUTBOUND"
        string transfer_state "QUEUED | STAGED_IN_FLIGHT | SENT | DELIVERED | DOWNLOADED | FAILED_RETRYABLE | FAILED_PERMANENT"
        string failure_reason "Mapped from SmsManager.MMS_ERROR_*"
        int raw_error_code
        long message_size_bytes
        int part_count
        boolean is_group_mms
        string transaction_id "Indexed"
        long created_at_millis
        long updated_at_millis
    }

    MMS_ATTACHMENT_META {
        long id PK
        long provider_mms_id FK "ON DELETE CASCADE"
        long provider_part_id UK "References Telephony.Mms.Part._ID"
        string mime_type "e.g., image/jpeg, text/x-vCard, audio/amr"
        long size_bytes
    }
```

## Migration & Retention Policy

- Explicit Room migrations are mandatory for every schema increment; `fallbackToDestructiveMigration` is prohibited.
- Deleting or superseding an MMS (such as replacing an inbound `M-Notification.ind` row with the downloaded `M-Retrieve.conf` row) cascades cleanly to `mms_attachment_meta`.
