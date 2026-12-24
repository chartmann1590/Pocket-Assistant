package com.charles.pocketassistant.billing

import android.app.Activity

/**
 * Debug-only fake. Constructed ONLY when BuildConfig.DEBUG (see di/AppModule);
 * release builds bind PlayBillingRepository exclusively. It can never ship
 * enabled: the DI guard refuses to provide it outside debug builds.
 */
class FakeBillingRepository : BillingRepository {
    override val isReady: Boolean = true
    private val owned = mutableSetOf<String>()

    override suspend fun queryProducts(): List<ProductOffer> = listOf(
        ProductOffer(Products.SUBSCRIPTION, "$1.99", "month", isSubscription = true),
        ProductOffer(Products.LIFETIME, "$19.99", null, isSubscription = false),
    )

    override suspend fun queryPurchases(): List<PurchaseInfo> = owned.map {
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

    override suspend fun launchPurchase(activity: Activity, productId: String): BillingOutcome {
        owned += productId
        return BillingOutcome.Purchased(queryPurchases())
    }

    override suspend fun acknowledge(purchaseToken: String): Boolean = true
}
