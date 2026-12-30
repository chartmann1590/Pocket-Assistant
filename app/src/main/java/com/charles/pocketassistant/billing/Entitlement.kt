package com.charles.pocketassistant.billing

/**
 * Pure entitlement domain for Play Billing. No Android deps — unit-testable.
 *
 * Round-6 architecture (see _progress/round-6.md Part 1):
 * precedence LIFETIME > SUBSCRIBER > CREDITS > NONE, plus two honest states:
 * EXPIRED_GRACE (recently expired sub keeps ad-free for a grace window) and
 * HELD (Play reports the subscription payment is pending/held — ads stay ON).
 *
 * IMPORTANT: Purchase records carry no subscription-expiry getter in the
 * Play Billing API. The manager derives subExpiryMillis from purchaseTime +
 * billing period (PricingPhase.billingPeriod, in ISO-8601 seconds) and marks
 * needsReverify whenever the cached view is stale, so the app re-queries the
 * source of truth (queryPurchasesAsync) instead of trusting a local guess.
 */
enum class EntitlementKind { NONE, CREDITS, SUBSCRIBER, LIFETIME, EXPIRED_GRACE, HELD }

/** Cached snapshot of everything the entitlement decision needs. */
data class EntitlementInput(
    val lifetimeOwned: Boolean = false,
    /** Derived subscription expiry (millis). 0 when no subscription is cached. */
    val subExpiryMillis: Long = 0L,
    /** Ad-free window bought with rewarded credits (millis). */
    val adFreeUntilMillis: Long = 0L,
    /** Play reports a held/pending subscription: do NOT grant ad-free. */
    val held: Boolean = false,
    /** When the entitlement state was last verified against Play. */
    val lastVerifyMillis: Long = 0L,
)

/** Pure decision output. */
data class EntitlementDecision(
    val kind: EntitlementKind,
    /** True => never load or show any ad. */
    val adFree: Boolean,
    /** True => the cached state is stale; re-query Play purchases. */
    val needsReverify: Boolean,
)

object EntitlementRules {
    const val GRACE_MILLIS: Long = 3L * 24 * 60 * 60 * 1000
    const val REVERIFY_INTERVAL_MILLIS: Long = 24L * 60 * 60 * 1000

    fun evaluate(
        input: EntitlementInput,
        nowMillis: Long,
        graceMillis: Long = GRACE_MILLIS,
        reverifyIntervalMillis: Long = REVERIFY_INTERVAL_MILLIS,
    ): EntitlementDecision {
        // Never verified yet (or never cached): stale by definition.
        val stale = input.lastVerifyMillis == 0L ||
            nowMillis - input.lastVerifyMillis > reverifyIntervalMillis

        // 1. Lifetime wins outright (never expires, survives sub expiry).
        if (input.lifetimeOwned) {
            return EntitlementDecision(EntitlementKind.LIFETIME, adFree = true, needsReverify = stale)
        }

        // 2. Held subscription: payment pending — stay free tier, no ads-off.
        if (input.held) {
            return EntitlementDecision(EntitlementKind.HELD, adFree = false, needsReverify = stale)
        }

        // 3. Active subscription.
        if (input.subExpiryMillis > nowMillis) {
            return EntitlementDecision(EntitlementKind.SUBSCRIBER, adFree = true, needsReverify = stale)
        }

        // 4. Grace: recently expired — keep ad-free a few days (honest: it is
        //    still the user's paid product; Play may still refund/cancel).
        if (input.subExpiryMillis > 0 && input.subExpiryMillis > nowMillis - graceMillis) {
            return EntitlementDecision(EntitlementKind.EXPIRED_GRACE, adFree = true, needsReverify = stale)
        }

        // 5. Rewarded-credit ad-free window.
        if (input.adFreeUntilMillis > nowMillis) {
            return EntitlementDecision(EntitlementKind.CREDITS, adFree = true, needsReverify = stale)
        }

        return EntitlementDecision(EntitlementKind.NONE, adFree = false, needsReverify = stale)
    }
}
