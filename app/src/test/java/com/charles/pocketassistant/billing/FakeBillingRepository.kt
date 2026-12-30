package com.charles.pocketassistant.billing

/**
 * Debug-only fake. Constructed ONLY when BuildConfig.DEBUG (see di/AppModule);
 * release builds bind PlayBillingRepository exclusively. It can never ship
 * enabled: the DI guard refuses to provide it outside debug builds.
 *
 * Failure injection (round 26 regression tests): [failInApp] and [failSubs]
 * make the corresponding type report a failed query — the manager must treat
 * it as UNKNOWN, never as "owns nothing". [queryCount] counts query calls so
 * tests can assert the setup-finished callback actually re-queries.
 */
class FakeBillingRepository : BillingRepository {
    override val isReady: Boolean = true
    private val owned = mutableSetOf<String>()

    /** When true, the INAPP query is reported as FAILED (responseCode != OK). */
    var failInApp: Boolean = false

    /** When true, the SUBS query is reported as FAILED (responseCode != OK). */
    var failSubs: Boolean = false

    /** Number of query calls since [reset] (for re-query assertions). */
    var queryCount: Int = 0

    /** Records which products were launched. */
    val launched = mutableListOf<String>()

    override suspend fun queryProducts(): List<ProductOffer> = listOf(
        ProductOffer(Products.SUBSCRIPTION, "$1.99", "month", isSubscription = true),
        ProductOffer(Products.LIFETIME, "$19.99", null, isSubscription = false),
    )

    override suspend fun queryPurchases(): PurchaseQueryResult {
        queryCount++
        val inAppStatus = if (failInApp) {
            PurchaseQueryStatus.failed(responseCode = -1, debugMessage = "simulated failure")
        } else {
            PurchaseQueryStatus.ok()
        }
        val subsStatus = if (failSubs) {
            PurchaseQueryStatus.failed(responseCode = -1, debugMessage = "simulated failure")
        } else {
            PurchaseQueryStatus.ok()
        }
        // A failed type contributes nothing (its purchases are unknown).
        val visible = owned.filter { id ->
            when (id) {
                Products.LIFETIME -> !failInApp
                Products.SUBSCRIPTION -> !failSubs
                else -> false
            }
        }
        val purchases = visible.map {
            PurchaseInfo(
                productId = it,
                purchaseToken = "fake-$it",
                purchaseTimeMillis = System.currentTimeMillis(),
                acknowledged = true,
                autoRenewing = it == Products.SUBSCRIPTION,
                suspended = false,
                expiryMillis = if (it == Products.SUBSCRIPTION)
                    System.currentTimeMillis() + 30L * 24 * 60 * 60 * 1000 else 0L,
            )
        }
        return PurchaseQueryResult(
            purchases = purchases,
            statuses = mapOf(
                com.android.billingclient.api.BillingClient.ProductType.INAPP to inAppStatus,
                com.android.billingclient.api.BillingClient.ProductType.SUBS to subsStatus,
            ),
        )
    }

    override suspend fun launchPurchase(activity: android.app.Activity, productId: String): BillingOutcome {
        launched.add(productId)
        owned += productId
        return BillingOutcome.Purchased(queryPurchases().purchases)
    }

    override suspend fun acknowledge(purchaseToken: String): Boolean = true

    fun reset() {
        owned.clear()
        failInApp = false
        failSubs = false
        queryCount = 0
        launched.clear()
    }
}