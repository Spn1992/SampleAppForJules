package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookFormattersTest {
    @Test
    fun `areNormalizedEquivalent matches exact strings and 5-char substrings without re-normalizing`() {
        assertTrue(MerchantNormalizer.areNormalizedEquivalent("netflix", "netflix"))
        assertTrue(MerchantNormalizer.areNormalizedEquivalent("clouddriveplus", "clouddrive"))
        assertTrue(MerchantNormalizer.areNormalizedEquivalent("clouddrive", "clouddriveplus"))
        assertFalse(MerchantNormalizer.areNormalizedEquivalent("uber", "ubereats"))
        assertFalse(MerchantNormalizer.areNormalizedEquivalent("swiggy", "zomato"))
    }

    @Test
    fun `areEquivalent delegates to normalize and areNormalizedEquivalent`() {
        assertTrue(MerchantNormalizer.areEquivalent("Netflix Entertainment Pvt Ltd", "netflix.com"))
        assertTrue(MerchantNormalizer.areEquivalent("CloudDrive Plus Pvt Ltd", "CloudDrive Services"))
        assertFalse(MerchantNormalizer.areEquivalent("Uber India", "UberEats India"))
    }
}
