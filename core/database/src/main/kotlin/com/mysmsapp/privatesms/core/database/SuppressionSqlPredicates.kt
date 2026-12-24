package com.mysmsapp.privatesms.core.database

/**
 * Shared compile-time SQL suppression predicates for vault/trash privacy filtering in Room `@Query`
 * annotations across `:core:database`.
 *
 * Each constant is a raw string literal evaluated at compile time so KSP/Room validates the full
 * interpolated SQL query without runtime overhead.
 */
internal object SuppressionSqlPredicates {
    /**
     * SQL predicate excluding `extracted_offers` rows whose source SMS/MMS is suppressed in
     * `suppression_tombstone` (`VAULT_OWNED` or `TRASH_OWNED`) or marked non-`PROVIDER_BACKED` in
     * `message_meta`, handling `sms:`, `mms:`, and bare integer `source_sms_id` formats.
     *
     * **Required table alias:** Callers MUST alias `extracted_offers` as `eo` (e.g.,
     * `FROM extracted_offers eo`) so all `eo.source_sms_id` references resolve at Room compile time.
     */
    internal const val OFFER_NOT_SUPPRESSED_SQL =
        """
              NOT EXISTS (
                  SELECT 1 FROM suppression_tombstone st
                  WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                    AND st.protocol = CASE
                        WHEN eo.source_sms_id LIKE 'mms:%' THEN 'MMS'
                        ELSE 'SMS'
                    END
                    AND st.suppressed_provider_id = CASE
                        WHEN eo.source_sms_id LIKE 'sms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                        WHEN eo.source_sms_id LIKE 'mms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                        ELSE CAST(eo.source_sms_id AS INTEGER)
                    END
                    AND (
                        (st.protocol = 'SMS' AND (eo.source_sms_id = 'sms:' || st.suppressed_provider_id OR eo.source_sms_id = CAST(st.suppressed_provider_id AS TEXT)))
                        OR (st.protocol = 'MMS' AND eo.source_sms_id = 'mms:' || st.suppressed_provider_id)
                    )
              )
              AND NOT EXISTS (
                  SELECT 1 FROM message_meta mm
                  WHERE mm.protocol = CASE
                        WHEN eo.source_sms_id LIKE 'mms:%' THEN 'MMS'
                        ELSE 'SMS'
                    END
                    AND mm.provider_message_id = CASE
                        WHEN eo.source_sms_id LIKE 'sms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                        WHEN eo.source_sms_id LIKE 'mms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                        ELSE CAST(eo.source_sms_id AS INTEGER)
                    END
                    AND mm.storage_state != 'PROVIDER_BACKED'
                    AND (
                        (mm.protocol = 'SMS' AND (eo.source_sms_id = 'sms:' || mm.provider_message_id OR eo.source_sms_id = CAST(mm.provider_message_id AS TEXT)))
                        OR (mm.protocol = 'MMS' AND eo.source_sms_id = 'mms:' || mm.provider_message_id)
                    )
              )
        """

    /**
     * Parenthesized SQL predicate allowing `reminders` rows that have no linked source SMS
     * (`r.source_message_id IS NULL`) or whose source SMS is neither suppressed in
     * `suppression_tombstone` (`VAULT_OWNED` or `TRASH_OWNED`) nor marked non-`PROVIDER_BACKED` in
     * `message_meta`.
     *
     * **Required table alias:** Callers MUST alias `reminders` as `r` (e.g., `FROM reminders r`) so
     * all `r.source_message_id` references resolve at Room compile time.
     */
    internal const val REMINDER_NOT_SUPPRESSED_SQL =
        """
        (
            r.source_message_id IS NULL
            OR (
                NOT EXISTS (
                    SELECT 1 FROM suppression_tombstone st
                    WHERE st.protocol = 'SMS'
                      AND st.suppressed_provider_id = r.source_message_id
                      AND st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                )
                AND NOT EXISTS (
                    SELECT 1 FROM message_meta mm
                    WHERE mm.protocol = 'SMS'
                      AND mm.provider_message_id = r.source_message_id
                      AND mm.storage_state != 'PROVIDER_BACKED'
                )
            )
        )
        """
}
