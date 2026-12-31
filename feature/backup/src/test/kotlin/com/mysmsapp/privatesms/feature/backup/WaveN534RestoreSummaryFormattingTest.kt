package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.feature.backup.ui.formatOrganizationCountsDetail
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN534RestoreSummaryFormattingTest {
    private val resources
        get() = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun allRestoredOrganizationCountsFields_formatNonNullLabelInResourcesAndJvmFallback() {
        val declaredIntFields =
            RestoredOrganizationCounts::class.java.declaredFields
                .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }

        assertEquals(
            "Every Int field in RestoredOrganizationCounts must be covered by SINGLE_FIELD_CASES",
            declaredIntFields.map { it.name }.toSet(),
            SINGLE_FIELD_CASES.map { it.first }.toSet(),
        )

        SINGLE_FIELD_CASES.forEach { (fieldName, builder) ->
            val singularWithResources = formatOrganizationCountsDetail(builder(1), resources)
            val pluralWithResources = formatOrganizationCountsDetail(builder(2), resources)
            val singularFallback = formatOrganizationCountsDetail(builder(1), resources = null)
            val pluralFallback = formatOrganizationCountsDetail(builder(2), resources = null)

            assertNotNull("Expected non-null label for $fieldName (1, resources)", singularWithResources)
            assertNotNull("Expected non-null label for $fieldName (2, resources)", pluralWithResources)
            assertNotNull("Expected non-null label for $fieldName (1, fallback)", singularFallback)
            assertNotNull("Expected non-null label for $fieldName (2, fallback)", pluralFallback)

            assertTrue("Expected singular resource label for $fieldName to start with '1 '", singularWithResources!!.startsWith("1 "))
            assertTrue("Expected plural resource label for $fieldName to start with '2 '", pluralWithResources!!.startsWith("2 "))
            assertTrue("Expected singular fallback label for $fieldName to start with '1 '", singularFallback!!.startsWith("1 "))
            assertTrue("Expected plural fallback label for $fieldName to start with '2 '", pluralFallback!!.startsWith("2 "))
            assertFalse("Resource label should not contain '(s)': $singularWithResources", singularWithResources.contains("(s)"))
            assertFalse("Resource label should not contain '(s)': $pluralWithResources", pluralWithResources.contains("(s)"))
        }
    }

    @Test
    fun newRestoreSummaryPlurals_renderDistinctSingularAndPluralForms() {
        val pluralIds =
            listOf(
                R.plurals.backup_restore_summary_items,
                R.plurals.backup_restore_status_items_restored,
                R.plurals.backup_restore_org_keyword_rules,
                R.plurals.backup_restore_org_pinned_messages,
                R.plurals.backup_restore_org_notification_prefs,
                R.plurals.backup_restore_org_scheduled_messages,
                R.plurals.backup_restore_org_trusted_senders,
                R.plurals.backup_restore_org_monthly_budgets,
                R.plurals.backup_restore_org_saved_offers,
                R.plurals.backup_restore_org_thread_customizations,
                R.plurals.backup_restore_org_trai_1909_reports,
                R.plurals.backup_restore_org_refund_links,
                R.plurals.backup_restore_org_merged_duplicate_links,
                R.plurals.backup_restore_org_dismissed_duplicate_pairs,
                R.plurals.backup_restore_org_recurring_commitments,
                R.plurals.backup_restore_org_manual_recurring_templates,
                R.plurals.backup_restore_org_manual_recurring_occurrences,
                R.plurals.backup_restore_org_smart_reminders,
                R.plurals.backup_restore_org_savings_goals,
                R.plurals.backup_restore_org_savings_goal_contributions,
                R.plurals.backup_restore_org_iou_entries,
                R.plurals.backup_restore_org_iou_settlements,
                R.plurals.backup_restore_org_manual_accounts,
                R.plurals.backup_restore_org_net_worth_snapshots,
                R.plurals.backup_restore_org_csv_import_batches,
                R.plurals.backup_restore_org_csv_imported_transactions,
                R.plurals.backup_restore_org_receipt_attachments,
                R.plurals.backup_restore_org_custom_sms_parser_rules,
                R.plurals.backup_restore_summary_sorting_rules,
                R.plurals.backup_restore_summary_reminders,
                R.plurals.backup_restore_summary_finance_records,
            )

        pluralIds.forEach { pluralId ->
            val one = resources.getQuantityString(pluralId, 1, 1)
            val two = resources.getQuantityString(pluralId, 2, 2)
            assertFalse("Singular form should not contain '(s)': $one", one.contains("(s)"))
            assertFalse("Plural form should not contain '(s)': $two", two.contains("(s)"))
            assertTrue("Expected distinct singular/plural forms: '$one' vs '$two'", one != two)
        }
    }

    @Test
    fun formatRestoreCompletedStatus_selectiveNonMessageRestore_usesAdaptiveHeadlineWithoutZeroClauses() {
        val summary = buildSummary(messagesInserted = 0, duplicatesSkipped = 0)
        val orgCounts = RestoredOrganizationCounts(passbookSmartRemindersRestored = 3)

        val localized = formatRestoreCompletedStatus(summary, orgCounts, resources)
        assertEquals("Restored 3 items · 3 smart reminders", localized)
        assertFalse(localized.contains("0 message"))
        assertFalse(localized.contains("duplicate"))

        val fallback = formatRestoreCompletedStatus(summary, orgCounts, resources = null)
        assertEquals("Restored 3 items · 3 smart reminders", fallback)

        val singular =
            formatRestoreCompletedStatus(
                summary,
                RestoredOrganizationCounts(passbookSmartRemindersRestored = 1),
                resources,
            )
        assertEquals("Restored 1 item · 1 smart reminder", singular)
    }

    @Test
    fun formatRestoreCompletedStatus_mergedSummaryCounters_includedInBothHeadlineAndDetails() {
        val summary =
            buildSummary(
                messagesInserted = 0,
                duplicatesSkipped = 0,
                rulesMerged = 2,
                remindersMerged = 1,
                financeRecordsMerged = 4,
            )

        val localized = formatRestoreCompletedStatus(summary, RestoredOrganizationCounts(), resources)
        assertEquals("Restored 7 items · 2 sorting rules, 1 reminder, 4 finance records", localized)

        val fallback = formatRestoreCompletedStatus(summary, RestoredOrganizationCounts(), resources = null)
        assertEquals("Restored 7 items · 2 sorting rules, 1 reminder, 4 finance records", fallback)
    }

    @Test
    fun formatRestoreCompletedStatus_duplicateOnlyAndMixedDuplicateNonMessageRestores() {
        val duplicateOnlySummary = buildSummary(messagesInserted = 0, duplicatesSkipped = 4)
        assertEquals(
            "Restored 0 messages (4 duplicates skipped)",
            formatRestoreCompletedStatus(duplicateOnlySummary, RestoredOrganizationCounts(), resources),
        )

        val mixedSummary = buildSummary(messagesInserted = 0, duplicatesSkipped = 4)
        val orgCounts = RestoredOrganizationCounts(passbookSmartRemindersRestored = 3)
        assertEquals(
            "Restored 3 items (4 duplicates skipped) · 3 smart reminders",
            formatRestoreCompletedStatus(mixedSummary, orgCounts, resources),
        )
        assertEquals(
            "Restored 3 items (4 duplicates skipped) · 3 smart reminders",
            formatRestoreCompletedStatus(mixedSummary, orgCounts, resources = null),
        )
    }

    @Test
    fun formatRestoreCompletedStatus_fullRestore_preservesMessageLedPhrasing() {
        val summary =
            buildSummary(
                messagesInserted = 18,
                duplicatesSkipped = 2,
                rulesMerged = 1,
            ).copy(mmsMessagesInserted = 1)
        val orgCounts = RestoredOrganizationCounts(passbookSmartRemindersRestored = 3)

        val status = formatRestoreCompletedStatus(summary, orgCounts, resources)
        assertEquals(
            "Restored 18 messages (2 duplicates skipped) · 1 MMS · 1 sorting rule, 3 smart reminders",
            status,
        )
    }

    @Test
    fun formatOrganizationCountsDetail_passbookIouCounts_formatsSingularAndPluralInResourcesAndFallback() {
        val singularEntries = RestoredOrganizationCounts(passbookIouEntriesRestored = 1)
        val pluralEntries = RestoredOrganizationCounts(passbookIouEntriesRestored = 2)
        val singularLinks = RestoredOrganizationCounts(passbookIouSettlementLinksRestored = 1)
        val pluralLinks = RestoredOrganizationCounts(passbookIouSettlementLinksRestored = 3)

        assertEquals("1 IOU entry", formatOrganizationCountsDetail(singularEntries, resources))
        assertEquals("1 IOU entry", formatOrganizationCountsDetail(singularEntries, resources = null))
        assertEquals("2 IOU entries", formatOrganizationCountsDetail(pluralEntries, resources))
        assertEquals("2 IOU entries", formatOrganizationCountsDetail(pluralEntries, resources = null))
        assertEquals("1 IOU settlement", formatOrganizationCountsDetail(singularLinks, resources))
        assertEquals("1 IOU settlement", formatOrganizationCountsDetail(singularLinks, resources = null))
        assertEquals("3 IOU settlements", formatOrganizationCountsDetail(pluralLinks, resources))
        assertEquals("3 IOU settlements", formatOrganizationCountsDetail(pluralLinks, resources = null))
    }

    @Test
    fun formatRestoreCompletedStatus_trai1909ReportsRestored_rendersSingularAndPluralLabels() {
        val summary = buildSummary(messagesInserted = 0, duplicatesSkipped = 0)
        val singularCounts = RestoredOrganizationCounts(trai1909ReportsRestored = 1)
        val pluralCounts = RestoredOrganizationCounts(trai1909ReportsRestored = 3)

        assertEquals("Restored 1 item · 1 1909 report", formatRestoreCompletedStatus(summary, singularCounts, resources))
        assertEquals("Restored 1 item · 1 1909 report", formatRestoreCompletedStatus(summary, singularCounts, resources = null))
        assertEquals("Restored 3 items · 3 1909 reports", formatRestoreCompletedStatus(summary, pluralCounts, resources))
        assertEquals("Restored 3 items · 3 1909 reports", formatRestoreCompletedStatus(summary, pluralCounts, resources = null))
    }

    private fun buildSummary(
        messagesInserted: Int = 0,
        duplicatesSkipped: Int = 0,
        rulesMerged: Int = 0,
        remindersMerged: Int = 0,
        financeRecordsMerged: Int = 0,
    ): RestoreSummary =
        RestoreSummary(
            totalInArchive = messagesInserted + duplicatesSkipped,
            messagesInserted = messagesInserted,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = 0,
            conflictsOverwritten = 0,
            rulesMerged = rulesMerged,
            remindersMerged = remindersMerged,
            financeRecordsMerged = financeRecordsMerged,
            verifiedPayloadSha256 = "sha256-test",
        )

    private companion object {
        val SINGLE_FIELD_CASES: List<Pair<String, (Int) -> RestoredOrganizationCounts>> =
            listOf(
                "blockRulesRestored" to { n -> RestoredOrganizationCounts(blockRulesRestored = n) },
                "keywordSortingRulesRestored" to { n -> RestoredOrganizationCounts(keywordSortingRulesRestored = n) },
                "customFoldersRestored" to { n -> RestoredOrganizationCounts(customFoldersRestored = n) },
                "starredMessagesRestored" to { n -> RestoredOrganizationCounts(starredMessagesRestored = n) },
                "pinnedMessagesRestored" to { n -> RestoredOrganizationCounts(pinnedMessagesRestored = n) },
                "singleMessageOverridesRestored" to { n -> RestoredOrganizationCounts(singleMessageOverridesRestored = n) },
                "threadTriageStatesRestored" to { n -> RestoredOrganizationCounts(threadTriageStatesRestored = n) },
                "conversationNotificationPreferencesRestored" to { n ->
                    RestoredOrganizationCounts(conversationNotificationPreferencesRestored = n)
                },
                "pendingScheduledSmsRestored" to { n -> RestoredOrganizationCounts(pendingScheduledSmsRestored = n) },
                "settingsRestored" to { n -> RestoredOrganizationCounts(settingsRestored = n) },
                "passbookTransactionOverridesRestored" to { n ->
                    RestoredOrganizationCounts(passbookTransactionOverridesRestored = n)
                },
                "passbookCategoryOverridesRestored" to { n ->
                    RestoredOrganizationCounts(passbookCategoryOverridesRestored = n)
                },
                "trustedSendersRestored" to { n -> RestoredOrganizationCounts(trustedSendersRestored = n) },
                "passbookMonthlyBudgetsRestored" to { n -> RestoredOrganizationCounts(passbookMonthlyBudgetsRestored = n) },
                "passbookManualCashExpensesRestored" to { n ->
                    RestoredOrganizationCounts(passbookManualCashExpensesRestored = n)
                },
                "passbookTransactionAnnotationsRestored" to { n ->
                    RestoredOrganizationCounts(passbookTransactionAnnotationsRestored = n)
                },
                "passbookHiddenAccountsRestored" to { n -> RestoredOrganizationCounts(passbookHiddenAccountsRestored = n) },
                "passbookAccountNicknamesRestored" to { n -> RestoredOrganizationCounts(passbookAccountNicknamesRestored = n) },
                "savedOfferBookmarksRestored" to { n -> RestoredOrganizationCounts(savedOfferBookmarksRestored = n) },
                "threadCustomizationsRestored" to { n -> RestoredOrganizationCounts(threadCustomizationsRestored = n) },
                "passbookRefundLinksRestored" to { n -> RestoredOrganizationCounts(passbookRefundLinksRestored = n) },
                "passbookMergedDuplicateLinksRestored" to { n ->
                    RestoredOrganizationCounts(passbookMergedDuplicateLinksRestored = n)
                },
                "passbookDismissedDuplicatePairsRestored" to { n ->
                    RestoredOrganizationCounts(passbookDismissedDuplicatePairsRestored = n)
                },
                "passbookRecurringCommitmentsRestored" to { n ->
                    RestoredOrganizationCounts(passbookRecurringCommitmentsRestored = n)
                },
                "passbookManualRecurringTemplatesRestored" to { n ->
                    RestoredOrganizationCounts(passbookManualRecurringTemplatesRestored = n)
                },
                "passbookManualRecurringOccurrencesRestored" to { n ->
                    RestoredOrganizationCounts(passbookManualRecurringOccurrencesRestored = n)
                },
                "passbookSmartRemindersRestored" to { n -> RestoredOrganizationCounts(passbookSmartRemindersRestored = n) },
                "passbookSavingsGoalsRestored" to { n -> RestoredOrganizationCounts(passbookSavingsGoalsRestored = n) },
                "passbookSavingsGoalContributionsRestored" to { n ->
                    RestoredOrganizationCounts(passbookSavingsGoalContributionsRestored = n)
                },
                "passbookIouEntriesRestored" to { n -> RestoredOrganizationCounts(passbookIouEntriesRestored = n) },
                "passbookIouSettlementLinksRestored" to { n ->
                    RestoredOrganizationCounts(passbookIouSettlementLinksRestored = n)
                },
                "passbookManualAccountsRestored" to { n ->
                    RestoredOrganizationCounts(passbookManualAccountsRestored = n)
                },
                "passbookNetWorthSnapshotsRestored" to { n ->
                    RestoredOrganizationCounts(passbookNetWorthSnapshotsRestored = n)
                },
                "passbookCsvImportBatchesRestored" to { n ->
                    RestoredOrganizationCounts(passbookCsvImportBatchesRestored = n)
                },
                "passbookCsvImportedTransactionsRestored" to { n ->
                    RestoredOrganizationCounts(passbookCsvImportedTransactionsRestored = n)
                },
                "passbookReceiptAttachmentsRestored" to { n ->
                    RestoredOrganizationCounts(passbookReceiptAttachmentsRestored = n)
                },
                "customSmsParserRulesRestored" to { n ->
                    RestoredOrganizationCounts(customSmsParserRulesRestored = n)
                },
                "trai1909ReportsRestored" to { n -> RestoredOrganizationCounts(trai1909ReportsRestored = n) },
            )
    }
}
