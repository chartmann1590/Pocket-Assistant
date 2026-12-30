package com.charles.pocketassistant.ads

/**
 * Pure ad-gating decision function (round 6b F). Extracted from
 * [AdManager.isAdFree] so the whole matrix — ads disabled, credits window,
 * premium entitlement, free user — is unit-testable without Android,
 * AdMob, or the Play Billing client.
 *
 * Precedence (mirrors [com.charles.pocketassistant.billing.EntitlementRules]):
 *  1. Ads globally disabled (release flag off) -> no ads regardless.
 *  2. Credit window still open (ad-free-until in the future) -> suppress ads.
 *  3. Premium entitlement active -> suppress ads.
 *  4. Otherwise -> show ads (free user: AdMob + unlimited local AI).
 */
object AdGate {
    fun suppressAds(
        adsEnabled: Boolean,
        adFreeUntilMillis: Long,
        premiumEntitled: Boolean,
        nowMillis: Long,
    ): Boolean {
        if (!adsEnabled) return true
        if (adFreeUntilMillis > nowMillis) return true
        if (premiumEntitled) return true
        return false
    }
}