package com.charles.pocketassistant.billing

import android.app.Activity
import android.util.Log
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Products sold by Pocket Assistant (Play Console product ids). */
object Products {
    const val SUBSCRIPTION = "ad_free_monthly"
    const val LIFETIME = "premium_lifetime"
}

/** One purchasable product with its Play-sourced price string. */
data class ProductOffer(
    val productId: String,
    /** Play-formatted price, e.g. "$1.99" / "1,99 €". NEVER hardcoded. */
    val formattedPrice: String,
    /** Human period for subscription copy ("month"); null for one-time. */
    val period: String?,
    val isSubscription: Boolean,
)

/** Seams so tests can drive the repository without a device. */
interface BillingRepository {
    /** Query product details for BOTH products. Returns what Play reports. */
    suspend fun queryProducts(): List<ProductOffer>

    /**
     * Restore/verify: query BOTH INAPP and SUBS purchases (Play returns one
     * product type per query) and map to pure [PurchaseInfo]s.
     */
    suspend fun queryPurchases(): List<PurchaseInfo>

    /** Launch the purchase flow. Returns true when Play reports purchased. */
    suspend fun launchPurchase(activity: Activity, productId: String): BillingOutcome

    /** Acknowledge an unacknowledged purchase (required by Play). */
    suspend fun acknowledge(purchaseToken: String): Boolean

    /** True once connected and ready. */
    val isReady: Boolean
}

/** Result of a purchase attempt, honest about what Play said. */
sealed class BillingOutcome {
    data class Purchased(val purchases: List<PurchaseInfo>) : BillingOutcome()
    data class Error(val code: Int, val message: String) : BillingOutcome()
    object UserCanceled : BillingOutcome()
}

/** Pure purchase view used by restore tests and the entitlement manager. */
data class PurchaseInfo(
    val productId: String,
    val purchaseToken: String,
    val purchaseTimeMillis: Long,
    val acknowledged: Boolean,
    val autoRenewing: Boolean,
    val suspended: Boolean,
    /** Derived expiry (millis) for subscriptions; 0 for one-time. */
    val expiryMillis: Long,
)

/** Maps raw Play purchases into pure PurchaseInfos (expiry derived). */
object PurchaseMapper {
    fun map(purchases: List<Purchase>, nowMillis: Long): List<PurchaseInfo> =
        purchases.map { mapOne(it, nowMillis) }

    private fun mapOne(purchase: Purchase, nowMillis: Long): PurchaseInfo {
        val isSub = purchase.products.any { it == Products.SUBSCRIPTION }
        val expiry = if (isSub) deriveExpiry(purchase, nowMillis) else 0L
        return PurchaseInfo(
            productId = purchase.products.firstOrNull().orEmpty(),
            purchaseToken = purchase.purchaseToken,
            purchaseTimeMillis = purchase.purchaseTime,
            acknowledged = purchase.isAcknowledged,
            autoRenewing = purchase.isAutoRenewing,
            suspended = purchase.isSuspended,
            expiryMillis = expiry,
        )
    }

    /**
     * Play's Purchase has no expiry getter. Derive it from purchaseTime plus
     * the ISO-8601 billing period of the base plan when the client exposes it;
     * otherwise fall back to a 30-day window for P1 honesty. The manager
     * re-verifies against Play whenever this cached view is stale, so a wrong
     * derivation self-heals on the next verify.
     */
    private fun deriveExpiry(purchase: Purchase, nowMillis: Long): Long {
        val seconds = BillingPeriodParser.secondsFromPurchase(purchase)
            ?: return nowMillis + 30L * 24 * 60 * 60 * 1000
        return purchase.purchaseTime + seconds * 1000L
    }
}

/** Parses the ISO-8601 billing period (e.g. "P1M") into seconds. Pure + testable. */
object BillingPeriodParser {
    private const val SECOND = 1L
    private const val MINUTE = 60L * SECOND
    private const val HOUR = 60L * MINUTE
    private const val DAY = 24L * HOUR
    private const val MONTH = 30L * DAY
    private const val YEAR = 365L * DAY

    /** Returns seconds for a period string, or null when unparseable. */
    fun parse(period: String?): Long? {
        if (period.isNullOrBlank() || !period.startsWith("P")) return null
        val body = period.removePrefix("P")
        if (body.isEmpty()) return null
        var total = 0L
        var number = StringBuilder()
        var sawUnit = false
        for (ch in body) {
            when {
                ch.isDigit() || ch == '.' -> number.append(ch)
                ch == 'T' -> {
                    // Time designator (e.g. P1Y2M3DT4H): we ignore the time part.
                    return total
                }
                ch in "WMYD" -> {
                    val value = number.toString().toLongOrNull() ?: return null
                    total += when (ch) {
                        'W' -> 7L * DAY * value
                        'M' -> MONTH * value
                        'Y' -> YEAR * value
                        'D' -> DAY * value
                        else -> 0L
                    }
                    number.setLength(0)
                    sawUnit = true
                }
                else -> return null
            }
        }
        return if (sawUnit) total else null
    }

    /**
     * Best-effort: read the base-plan billing period from a live purchase.
     * Purchase itself exposes no product details in billing 9.1.0, so this
     * returns null and [PurchaseMapper] falls back to a 30-day window; the
     * manager re-verifies against Play on the next stale check, so a wrong
     * derivation self-heals.
     */
    fun secondsFromPurchase(purchase: Purchase): Long? = null
}

/**
 * Real Play Billing implementation. Built lazily by DI; only constructed when
 * billing is enabled (see di/AppModule). Never instantiated in tests.
 */
class PlayBillingRepository(
    private val client: BillingClient,
) : BillingRepository {

    override val isReady: Boolean get() = client.isReady

    override suspend fun queryProducts(): List<ProductOffer> {
        // Round 8 fix: split into two separate queries because BillingClient
        // requires all products in one queryProductDetails call to have the same type.
        // Partial success: if one fails, return the other.
        val subsOffers = queryProductDetailsForType(BillingClient.ProductType.SUBS, Products.SUBSCRIPTION)
        val inappOffers = queryProductDetailsForType(BillingClient.ProductType.INAPP, Products.LIFETIME)
        return subsOffers + inappOffers
    }

    /** Queries product details for a single product type, returns empty list on failure. */
    private suspend fun queryProductDetailsForType(
        productType: String,
        productId: String,
    ): List<ProductOffer> {
        val result = client.queryProductDetails(
            QueryProductDetailsParams.newBuilder()
                .setProductList(
                    listOf(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(productId)
                            .setProductType(productType)
                            .build()
                    )
                )
                .build()
        )
        // Round 24 diagnostics: log responseCode + offer count per type.
        Log.d("PABilling", "queryProducts[$productType] responseCode=${result.billingResult.responseCode} offers=${result.productDetailsList?.size ?: 0}")
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
            return emptyList()
        }
        return result.productDetailsList.orEmpty().map { it.toOffer() }
    }

    private fun ProductDetails.toOffer(): ProductOffer {
        val subscriptionOffer = subscriptionOfferDetails?.firstOrNull()
        if (subscriptionOffer != null) {
            val phase = subscriptionOffer.pricingPhases?.pricingPhaseList?.firstOrNull()
            return ProductOffer(
                productId = productId,
                formattedPrice = phase?.formattedPrice.orEmpty(),
                period = phase?.billingPeriod,
                isSubscription = true,
            )
        }
        val oneTime = oneTimePurchaseOfferDetails
        return ProductOffer(
            productId = productId,
            formattedPrice = oneTime?.formattedPrice.orEmpty(),
            period = null,
            isSubscription = false,
        )
    }

    override suspend fun queryPurchases(): List<PurchaseInfo> {
        val now = System.currentTimeMillis()
        val inApp = client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        )
        val subs = client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        )
        // Round 24 diagnostics: log responseCode + purchasesList size per type, then each purchase.
        Log.d("PABilling", "queryPurchases[INAPP] responseCode=${inApp.billingResult.responseCode} debugMessage=${inApp.billingResult.debugMessage} purchasesList.size=${inApp.purchasesList?.size ?: 0}")
        Log.d("PABilling", "queryPurchases[SUBS] responseCode=${subs.billingResult.responseCode} debugMessage=${subs.billingResult.debugMessage} purchasesList.size=${subs.purchasesList?.size ?: 0}")
        inApp.purchasesList?.forEach { purchase ->
            Log.d("PABilling", "queryPurchases[INAPP] purchase productIds=${purchase.products} purchaseState=${purchase.purchaseState} isAcknowledged=${purchase.isAcknowledged}")
        }
        subs.purchasesList?.forEach { purchase ->
            Log.d("PABilling", "queryPurchases[SUBS] purchase productIds=${purchase.products} purchaseState=${purchase.purchaseState} isAcknowledged=${purchase.isAcknowledged}")
        }
        if (inApp.billingResult.responseCode != BillingClient.BillingResponseCode.OK &&
            subs.billingResult.responseCode != BillingClient.BillingResponseCode.OK
        ) {
            return emptyList()
        }
        val all = inApp.purchasesList.orEmpty() + subs.purchasesList.orEmpty()
        return PurchaseMapper.map(all, now)
    }

    override suspend fun launchPurchase(activity: Activity, productId: String): BillingOutcome {
        val offers = queryProducts()
        val offer = offers.firstOrNull { it.productId == productId }
            ?: return BillingOutcome.Error(
                BillingClient.BillingResponseCode.ITEM_UNAVAILABLE,
                "product not found in Play query",
            )
        val productDetails = fetchProductDetails(productId, offer.isSubscription)
            ?: return BillingOutcome.Error(
                BillingClient.BillingResponseCode.ITEM_UNAVAILABLE,
                "product details unavailable",
            )
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(productDetails)
                        // Subscriptions need the base-plan offer token;
                        // one-time products have none.
                        .apply { offerTokenFor(productDetails, offer)?.let { setOfferToken(it) } }
                        .build()
                )
            )
            .build()
        val result = client.launchBillingFlow(activity, flowParams)
        return when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> BillingOutcome.Purchased(
                // The PurchasesUpdatedListener path refreshes state; query now
                // so the caller gets an immediate honest view.
                queryPurchases()
            )
            BillingClient.BillingResponseCode.USER_CANCELED -> BillingOutcome.UserCanceled
            else -> BillingOutcome.Error(result.responseCode, result.debugMessage ?: "billing flow failed")
        }
    }

    override suspend fun acknowledge(purchaseToken: String): Boolean {
        val result = client.acknowledgePurchase(
            AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchaseToken)
                .build()
        )
        return result.responseCode == BillingClient.BillingResponseCode.OK
    }

    private suspend fun fetchProductDetails(productId: String, subscription: Boolean): ProductDetails? {
        val result = client.queryProductDetails(
            QueryProductDetailsParams.newBuilder()
                .setProductList(
                    listOf(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(productId)
                            .setProductType(
                                if (subscription) BillingClient.ProductType.SUBS
                                else BillingClient.ProductType.INAPP
                            )
                            .build()
                    )
                )
                .build()
        )
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) return null
        return result.productDetailsList.orEmpty().firstOrNull()
    }

    private fun offerTokenFor(details: ProductDetails, offer: ProductOffer): String? {
        if (!offer.isSubscription) return null
        return details.subscriptionOfferDetails?.firstOrNull()?.offerToken
    }
}
