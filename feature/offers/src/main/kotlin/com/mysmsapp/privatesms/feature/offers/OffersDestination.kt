package com.mysmsapp.privatesms.feature.offers

import kotlinx.serialization.Serializable

/**
 * Typed navigation destination descriptor for `:feature:offers`.
 * Surfaces persisted offline promotional coupons mined strictly from local SMS.
 */
@Serializable
data object OffersDestination
