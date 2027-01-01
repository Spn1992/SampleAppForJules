package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WaveN1240RecurringRenewalEvaluatorTest {
    private val zoneId = PassbookManualRecurringScheduleEngine.INDIA_ZONE
    private val today = LocalDate.of(2026, 12, 10)
    private val nowMillis =
        today
            .atTime(9, 0)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `PassbookRecurringRenewalAlertKeys handles opt-out toggle and lead-time clamping`() {
        assertTrue(PassbookRecurringRenewalAlertKeys.isNotificationsEnabled(null))
        assertTrue(PassbookRecurringRenewalAlertKeys.isNotificationsEnabled("true"))
        assertFalse(PassbookRecurringRenewalAlertKeys.isNotificationsEnabled("false"))
        assertFalse(PassbookRecurringRenewalAlertKeys.isNotificationsEnabled(" FALSE "))

        assertNull(PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(null))
        assertNull(PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(-1))
        assertNull(PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(31))
        assertEquals(0, PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(0))
        assertEquals(7, PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(7))

        assertEquals(3, PassbookRecurringRenewalAlertKeys.parseDefaultLeadDays(null))
        assertEquals(7, PassbookRecurringRenewalAlertKeys.parseDefaultLeadDays("7"))
        assertEquals(3, PassbookRecurringRenewalAlertKeys.parseDefaultLeadDays("invalid"))

        assertEquals(
            1,
            PassbookRecurringRenewalAlertKeys.resolveEffectiveLeadDays(itemLeadDays = 1, globalDefaultLeadDays = 3),
        )
        assertEquals(
            7,
            PassbookRecurringRenewalAlertKeys.resolveEffectiveLeadDays(itemLeadDays = null, globalDefaultLeadDays = 7),
        )
    }

    @Test
    fun `evaluates active detected commitments inside lead window and marks inactive ones for cancellation`() {
        val detectedItems =
            listOf(
                detectedItem("netflix", 64_900L, today.plusDays(2)),
                detectedItem("spotify", 11_900L, today.plusDays(6)),
                detectedItem("jiofiber", 99_900L, today.plusDays(6)).copy(reminderLeadDays = 7),
                detectedItem("hotstar", 29_900L, today.plusDays(1))
                    .copy(lifecycleState = PassbookCommitmentLifecycleState.PAUSED),
                detectedItem("hdfc-emi", 1_250_000L, today.plusDays(1)).copy(remainingInstallments = 0),
                detectedItem("prime", 29_900L, today).copy(reminderEnabled = false),
            )

        val result =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = detectedItems,
                commitmentOverrides = emptyMap(),
                manualTemplates = emptyList(),
                processedOccurrenceKeys = emptySet(),
                nowEpochMillis = nowMillis,
                globalEnabled = true,
                globalDefaultLeadDays = 3,
                zoneId = zoneId,
            )

        assertEquals(
            listOf("detected:netflix", "detected:jiofiber"),
            result.alertsToNotify.map { it.commitmentKey },
        )
        assertEquals(2, result.alertsToNotify[0].daysUntilDue)
        assertEquals(6, result.alertsToNotify[1].daysUntilDue)

        assertTrue("detected:hotstar" in result.inactiveCommitmentKeys)
        assertTrue("detected:hdfc-emi" in result.inactiveCommitmentKeys)
        assertTrue("detected:prime" in result.inactiveCommitmentKeys)
        assertFalse("detected:netflix" in result.inactiveCommitmentKeys)
    }

    @Test
    fun `evaluates manual debit templates, skips processed occurrences, credits, and paused templates`() {
        val templates =
            listOf(
                manualTemplate("tpl-rent", "House Rent", 1_800_000L, today.plusDays(1)),
                manualTemplate("tpl-maid", "Housekeeping", 400_000L, today),
                manualTemplate("tpl-salary", "Salary", 10_000_000L, today)
                    .copy(direction = TransactionDirection.CREDIT),
                manualTemplate("tpl-gym", "Gym", 150_000L, today)
                    .copy(lifecycleState = PassbookCommitmentLifecycleState.PAUSED),
            )
        val processedKeys =
            setOf(PassbookManualRecurringScheduleEngine.occurrenceKey("tpl-maid", today))

        val result =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = emptyList(),
                commitmentOverrides = emptyMap(),
                manualTemplates = templates,
                processedOccurrenceKeys = processedKeys,
                nowEpochMillis = nowMillis,
                globalEnabled = true,
                globalDefaultLeadDays = 3,
                zoneId = zoneId,
            )

        assertEquals(1, result.alertsToNotify.size)
        assertEquals("manual:tpl-rent", result.alertsToNotify.single().commitmentKey)
        assertEquals(1, result.alertsToNotify.single().daysUntilDue)
        assertTrue(result.alertsToNotify.single().isManual)

        assertTrue("manual:tpl-maid" in result.inactiveCommitmentKeys)
        assertTrue("manual:tpl-salary" in result.inactiveCommitmentKeys)
        assertTrue("manual:tpl-gym" in result.inactiveCommitmentKeys)
    }

    @Test
    fun `global opt-out suppresses all alerts and marks every commitment inactive`() {
        val detected = detectedItem("netflix", 64_900L, today)
        val manual = manualTemplate("tpl-rent", "House Rent", 1_800_000L, today)

        val result =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = listOf(detected),
                commitmentOverrides = emptyMap(),
                manualTemplates = listOf(manual),
                processedOccurrenceKeys = emptySet(),
                nowEpochMillis = nowMillis,
                globalEnabled = false,
                zoneId = zoneId,
            )

        assertTrue(result.alertsToNotify.isEmpty())
        assertEquals(setOf("detected:netflix", "manual:tpl-rent"), result.inactiveCommitmentKeys)
    }

    @Test
    fun `hiding manual cash account suppresses manual renewal alerts and marks manual templates inactive`() {
        val detected = detectedItem("netflix", 64_900L, today.plusDays(1))
        val manualRent = manualTemplate("tpl-rent", "House Rent", 1_800_000L, today.plusDays(1))
        val manualInternet = manualTemplate("tpl-net", "Fiber Internet", 99_900L, today.plusDays(2))

        val hiddenResult =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = listOf(detected),
                commitmentOverrides = emptyMap(),
                manualTemplates = listOf(manualRent, manualInternet),
                processedOccurrenceKeys = emptySet(),
                nowEpochMillis = nowMillis,
                globalEnabled = true,
                globalDefaultLeadDays = 3,
                zoneId = zoneId,
                hiddenAccountIds = setOf(MANUAL_CASH_ACCOUNT_ID),
            )

        assertEquals(listOf("detected:netflix"), hiddenResult.alertsToNotify.map { it.commitmentKey })
        assertTrue("manual:tpl-rent" in hiddenResult.inactiveCommitmentKeys)
        assertTrue("manual:tpl-net" in hiddenResult.inactiveCommitmentKeys)
        assertFalse("detected:netflix" in hiddenResult.inactiveCommitmentKeys)

        val unrelatedHiddenResult =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = emptyList(),
                commitmentOverrides = emptyMap(),
                manualTemplates = listOf(manualRent),
                processedOccurrenceKeys = emptySet(),
                nowEpochMillis = nowMillis,
                globalEnabled = true,
                globalDefaultLeadDays = 3,
                zoneId = zoneId,
                hiddenAccountIds = setOf("acct-hdfc-4321"),
            )

        assertEquals(listOf("manual:tpl-rent"), unrelatedHiddenResult.alertsToNotify.map { it.commitmentKey })
        assertFalse("manual:tpl-rent" in unrelatedHiddenResult.inactiveCommitmentKeys)
    }

    private fun manualTemplate(
        id: String,
        merchantName: String,
        amountPaise: Long,
        startDate: LocalDate,
    ): ManualRecurringTemplate =
        ManualRecurringTemplate(
            id = id,
            direction = TransactionDirection.DEBIT,
            merchantName = merchantName,
            amountPaise = amountPaise,
            cadence = PassbookRecurringCadence.MONTHLY,
            startDate = startDate,
            reminderEnabled = true,
            reminderLeadDays = 3,
        )

    private fun detectedItem(
        merchantKey: String,
        amountPaise: Long,
        projectedDueDate: LocalDate,
    ): PassbookRecurringBillItem =
        PassbookRecurringBillItem(
            merchantKey = merchantKey,
            merchantDisplayName = merchantKey.replaceFirstChar { it.uppercase() },
            amountPaise = amountPaise,
            category = PassbookExpenseCategory.SUBSCRIPTIONS,
            status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
            dateEpochMillis =
                projectedDueDate
                    .minusMonths(1)
                    .atTime(10, 0)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli(),
            accountLast4 = "4321",
            cadence = PassbookRecurringCadence.MONTHLY,
            commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
            lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
            projectedNextDebitEpochMillis =
                projectedDueDate
                    .atTime(10, 0)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli(),
            remainingInstallments = null,
            reminderEnabled = true,
            reminderLeadDays = null,
        )
}
