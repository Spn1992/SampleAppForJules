package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV12FinanceLocalizationTest {
    private val resources
        get() = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun hiddenAccountsBannerPlural_formatsSingularAndPluralWithoutParentheticalS() {
        val singular = resources.getQuantityString(R.plurals.passbook_accounts_hidden_banner, 1, 1)
        val plural = resources.getQuantityString(R.plurals.passbook_accounts_hidden_banner, 3, 3)

        assertEquals("1 hidden account excluded · Manage", singular)
        assertEquals("3 hidden accounts excluded · Manage", plural)
        assertFalse(singular.contains("(s)"))
        assertFalse(plural.contains("(s)"))
    }

    @Test
    fun insightsTransactionCountPlural_formatsSingularAndPlural() {
        assertEquals("1 txn", resources.getQuantityString(R.plurals.passbook_insights_txn_count, 1, 1))
        assertEquals("4 txns", resources.getQuantityString(R.plurals.passbook_insights_txn_count, 4, 4))
    }

    @Test
    fun csvExportSuccessPlural_formatsSingularAndPlural() {
        val scopeLabel = resources.getString(PassbookCsvExportScope.ACTIVE_FILTERED.labelResId)
        assertEquals(
            "Exported 1 settled transaction to unencrypted CSV ($scopeLabel).",
            resources.getQuantityString(R.plurals.passbook_csv_export_success_plural, 1, 1, scopeLabel),
        )
        assertEquals(
            "Exported 2 settled transactions to unencrypted CSV ($scopeLabel).",
            resources.getQuantityString(R.plurals.passbook_csv_export_success_plural, 2, 2, scopeLabel),
        )
    }
}
