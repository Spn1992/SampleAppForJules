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
     * Parenthesized SQL predicate excluding `extracted_offers` rows whose source SMS/MMS is
     * suppressed in `suppression_tombstone` (`VAULT_OWNED` or `TRASH_OWNED`), marked
     * non-`PROVIDER_BACKED` in `message_meta`, classified as `SPAM` in
     * `classification_audit_records`, linked to a thread or sender in `vaulted_thread_rule`, or
     * matched by an enabled `SENDER` / `HEADER` rule in `block_rules` (matching
     * [REMINDER_NOT_SUPPRESSED_SQL]).
     *
     * **Required table alias:** Callers MUST alias `extracted_offers` as `eo` (e.g.,
     * `FROM extracted_offers eo`) so all `eo.*` references resolve at Room compile time.
     */
    internal const val OFFER_NOT_SUPPRESSED_SQL =
        """
        (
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
            AND NOT EXISTS (
                SELECT 1 FROM classification_audit_records ca
                WHERE ca.messageId IN (
                    eo.source_sms_id,
                    CASE
                        WHEN eo.source_sms_id LIKE 'sms:%' THEN SUBSTR(eo.source_sms_id, 5)
                        WHEN eo.source_sms_id LIKE 'mms:%' THEN eo.source_sms_id
                        ELSE 'sms:' || eo.source_sms_id
                    END
                )
                  AND ca.category = 'SPAM'
            )
            AND (
                eo.source_thread_id IS NULL
                OR NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE vtr.thread_id = eo.source_thread_id
                )
            )
            AND (
                eo.normalized_sender_key IS NULL
                OR (
                    NOT EXISTS (
                        SELECT 1 FROM vaulted_thread_rule vtr
                        WHERE vtr.normalized_address_key = eo.normalized_sender_key
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM block_rules br
                        WHERE br.is_enabled = 1
                          AND br.rule_type IN ('SENDER', 'HEADER')
                          AND br.normalized_pattern = eo.normalized_sender_key
                    )
                )
            )
        )
        """

    /**
     * Parenthesized SQL predicate allowing `reminders` rows that:
     * 1. Have no linked source SMS (`r.source_message_id IS NULL`) or whose source SMS is neither
     *    suppressed in `suppression_tombstone` (`VAULT_OWNED` or `TRASH_OWNED`), nor marked
     *    non-`PROVIDER_BACKED` in `message_meta`, nor classified as `SPAM` in
     *    `classification_audit_records`; AND
     * 2. Have no linked conversation thread (`r.source_thread_id IS NULL`) or whose thread is not
     *    present in `vaulted_thread_rule`; AND
     * 3. Have no linked normalized sender (`r.normalized_sender_key IS NULL`) or whose sender is
     *    neither present in `vaulted_thread_rule` nor matched by an enabled `SENDER` / `HEADER`
     *    rule in `block_rules`.
     *
     * Standalone manual `ReminderType.CUSTOM` reminders whose link columns are all `NULL` continue
     * to satisfy all clauses.
     *
     * **Required table alias:** Callers MUST alias `reminders` as `r` (e.g., `FROM reminders r`) so
     * all `r.*` references resolve at Room compile time.
     */
    internal const val REMINDER_NOT_SUPPRESSED_SQL =
        """
        (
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
                    AND NOT EXISTS (
                        SELECT 1 FROM classification_audit_records ca
                        WHERE ca.messageId IN ('sms:' || r.source_message_id, CAST(r.source_message_id AS TEXT))
                          AND ca.category = 'SPAM'
                    )
                )
            )
            AND (
                r.source_thread_id IS NULL
                OR NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE vtr.thread_id = r.source_thread_id
                )
            )
            AND (
                r.normalized_sender_key IS NULL
                OR (
                    NOT EXISTS (
                        SELECT 1 FROM vaulted_thread_rule vtr
                        WHERE vtr.normalized_address_key = r.normalized_sender_key
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM block_rules br
                        WHERE br.is_enabled = 1
                          AND br.rule_type IN ('SENDER', 'HEADER')
                          AND br.normalized_pattern = r.normalized_sender_key
                    )
                )
            )
        )
        """

    /**
     * SQL predicate excluding `sms_message_meta` rows whose `smsId` (`sms:<id>` or `mms:<id>`)
     * matches a `VAULT_OWNED` or `TRASH_OWNED` row in `suppression_tombstone`.
     *
     * Uses a correlated `NOT EXISTS` probe seeking the covering index
     * `index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id` per candidate
     * row while preserving exact string equality so malformed or leading-zero IDs (e.g.,
     * `sms:0123`, `sms:abc`) do not falsely match integer `CAST` values.
     *
     * **Required table alias:** Callers MUST alias `sms_message_meta` as `m` (e.g.,
     * `FROM sms_message_meta AS m`) so all `m.smsId` references resolve at Room compile time.
     */
    internal const val SMS_MESSAGE_META_NOT_SUPPRESSED_SQL =
        """
        NOT EXISTS (
            SELECT 1 FROM suppression_tombstone st
            WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
              AND st.protocol = CASE
                  WHEN m.smsId LIKE 'sms:%' THEN 'SMS'
                  WHEN m.smsId LIKE 'mms:%' THEN 'MMS'
              END
              AND st.suppressed_provider_id = CAST(SUBSTR(m.smsId, 5) AS INTEGER)
              AND (
                  (st.protocol = 'SMS' AND m.smsId = 'sms:' || st.suppressed_provider_id)
                  OR (st.protocol = 'MMS' AND m.smsId = 'mms:' || st.suppressed_provider_id)
              )
        )
        """
}
