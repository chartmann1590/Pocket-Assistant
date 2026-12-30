package com.charles.pocketassistant.billing

import android.util.Log
import com.charles.pocketassistant.data.datastore.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns the entitlement decision: caches Play purchase state in DataStore,
 * re-verifies when stale, exposes [isEntitled] for the ad gate and a
 * StateFlow for UI. Pure logic lives in [EntitlementRules] (unit-tested).
 */
class EntitlementManager(
    private val settingsStore: SettingsStore,
    private val repository: BillingRepository,
) {
    private val mutex = Mutex()

    private val _state = MutableStateFlow(EntitlementDecision(EntitlementKind.NONE, false, true))
    val state: StateFlow<EntitlementDecision> = _state.asStateFlow()

    /**
     * The ad gate. Never throws: on any failure it falls back to the cached
     * decision, and the cached decision is only ad-free when the cache says so.
     * AdManager calls this inside runBlocking, so it must not deadlock.
     */
    suspend fun isEntitled(): Boolean {
        return runCatching { refreshIfNeeded() }.getOrDefault(cachedDecision()).adFree
    }

    /** Current decision from cache without touching Play (for UI cold start). */
    suspend fun cachedDecision(): EntitlementDecision {
        val s = settingsStore.settings.first()
        return EntitlementRules.evaluate(
            EntitlementInput(
                lifetimeOwned = s.premiumLifetime,
                subExpiryMillis = s.premiumSubExpiry,
                adFreeUntilMillis = s.adFreeUntil,
                // Held state is derived from the suspended subscription at
                // verify time and persisted via premiumSubToken presence +
                // expiry; a suspended sub keeps its expiry in the future, so
                // the re-verify below clears it. Cache-only: not held.
                held = false,
                lastVerifyMillis = s.premiumLastVerify,
            ),
            System.currentTimeMillis(),
        )
    }

    /**
     * Re-query Play when the cached view is stale, then persist + re-evaluate.
     * Called from [isEntitled] and from the Premium screen / restore action.
     *
     * Round 26 fix: a FAILED query (responseCode != OK) is NOT an authoritative
     * "user owns nothing" result. It must never be cached as kind=NONE with
     * needsReverify=false (that poisoned the cache in round 25: a query made
     * before billing setup finished returned -1, the manager cached NONE, and
     * later refreshes answered from that poisoned cache forever).
     */
    suspend fun refreshIfNeeded(force: Boolean = false): EntitlementDecision = mutex.withLock {
        val now = System.currentTimeMillis()
        val current = cachedDecision()
        // Round 24 diagnostics: log branch decision.
        if (!force && !current.needsReverify && repository.isReady) {
            Log.d("PABilling", "refreshIfNeeded: cached (needsReverify=false, isReady=true) kind=${current.kind} adFree=${current.adFree}")
            return current
        }
        if (!repository.isReady) {
            Log.d("PABilling", "refreshIfNeeded: cached (isReady=false)")
            return current
        }

        Log.d("PABilling", "refreshIfNeeded: querying Play force=$force")
        val result = repository.queryPurchases()
        // Round 26 fix: partial/failed success handling.
        // - INAPP ok, SUBS failed: lifetime is known (apply), sub is unknown
        //   (do not clear cached sub state; needsReverify stays true).
        // - Both failed: nothing known — do not write any cache, keep the
        //   decision as-is so the next refresh re-queries.
        // - Both ok: full apply (the only path that clears needsReverify).
        if (!result.allOk) {
            val lifetimeKnown = result.inApp.ok
            Log.d(
                "PABilling",
                "refreshIfNeeded: partial/failed query inApp=${result.inApp} subs=${result.subs}",
            )
            if (!lifetimeKnown) {
                // Nothing known: keep cached decision untouched (never write
                // NONE from a failed query; needsReverify stays true).
                return current
            }
            // INAPP ok: apply the lifetime half, keep sub unknown.
            val lifetime = result.purchases.any { it.productId == Products.LIFETIME }
            settingsStore.update { s ->
                s.copy(
                    premiumLifetime = lifetime,
                    // Sub fields untouched: SUBS query failed, state unknown.
                )
            }
            val next = EntitlementRules.evaluate(
                EntitlementInput(
                    lifetimeOwned = lifetime,
                    subExpiryMillis = settingsStore.settings.first().premiumSubExpiry,
                    adFreeUntilMillis = settingsStore.settings.first().adFreeUntil,
                    held = false,
                    // Never mark verified: the SUBS half is still unknown.
                    lastVerifyMillis = settingsStore.settings.first().premiumLastVerify,
                ),
                now,
            )
            Log.d("PABilling", "refreshIfNeeded: partial lifetime=$lifetime (sub unknown, needsReverify kept)")
            _state.value = next
            return next
        }

        val purchases = result.purchases
        val lifetime = purchases.any { it.productId == Products.LIFETIME }
        val sub = purchases.firstOrNull { it.productId == Products.SUBSCRIPTION }
        val subExpiry = sub?.expiryMillis ?: 0L
        val held = sub?.suspended == true

        settingsStore.update { s ->
            s.copy(
                premiumLifetime = lifetime,
                premiumSubExpiry = subExpiry,
                premiumSubToken = sub?.purchaseToken.orEmpty(),
                premiumLastVerify = now,
            )
        }

        val next = EntitlementRules.evaluate(
            EntitlementInput(
                lifetimeOwned = lifetime,
                subExpiryMillis = subExpiry,
                adFreeUntilMillis = settingsStore.settings.first().adFreeUntil,
                held = held,
                lastVerifyMillis = now,
            ),
            now,
        )
        Log.d("PABilling", "refreshIfNeeded: queried lifetime=$lifetime sub=$subExpiry held=$held")
        _state.value = next
        next
    }

    /**
     * Round 26 fix (plan B): called from the billing setup-finished callback.
     * When the client became ready after an earlier failed/skipped query, the
     * cached decision is unverified garbage — force a fresh query and apply
     * the result through the same path as [refreshIfNeeded]. Never throws:
     * billing setup must not crash the app.
     */
    suspend fun onBillingReady() {
        runCatching {
            Log.d("PABilling", "onBillingReady: billing setup finished, re-querying purchases")
            refreshIfNeeded(force = true)
        }.onFailure {
            Log.w("PABilling", "onBillingReady: re-query failed", it)
        }
    }

    /**
     * Acknowledge any unacknowledged purchases (Play requires acknowledgment
     * within 3 days or it auto-refunds). Called after a successful purchase
     * and on restore.
     */
    suspend fun acknowledgePending(): Boolean {
        return mutex.withLock {
            val purchases = repository.queryPurchases().purchases
            purchases.filter { !it.acknowledged }.all { repository.acknowledge(it.purchaseToken) }
        }
    }
}
