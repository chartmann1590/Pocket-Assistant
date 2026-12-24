package com.charles.pocketassistant.billing

import com.android.billingclient.api.Purchase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-6 checklist F: pure entitlement domain tests.
 *
 * Covers the full EntitlementRules.evaluate decision table:
 * precedence LIFETIME > HELD > SUBSCRIBER > EXPIRED_GRACE > CREDITS > NONE,
 * the 3-day grace window, and the 24h re-verify staleness rule.
 */
class EntitlementTest {

    private val now = 1_700_000_000_000L // fixed epoch, Jan 2024-ish
    private val day = 24L * 60 * 60 * 1000
    private val hour = 60 * 60 * 1000

    private fun input(
        lifetimeOwned: Boolean = false,
        subExpiryMillis: Long = 0L,
        adFreeUntilMillis: Long = 0L,
        held: Boolean = false,
        lastVerifyMillis: Long = 0L,
    ) = EntitlementInput(
        lifetimeOwned = lifetimeOwned,
        subExpiryMillis = subExpiryMillis,
        adFreeUntilMillis = adFreeUntilMillis,
        held = held,
        lastVerifyMillis = lastVerifyMillis,
    )

    // ── Precedence ──────────────────────────────────────────────

    @Test
    fun `lifetime wins over everything`() {
        val d = EntitlementRules.evaluate(
            input(
                lifetimeOwned = true,
                subExpiryMillis = now - 10 * day, // sub already expired
                adFreeUntilMillis = now + day,
                held = true,
                lastVerifyMillis = now,
            ),
            now,
        )
        assertEquals(EntitlementKind.LIFETIME, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `held subscription stays free tier even with active expiry`() {
        val d = EntitlementRules.evaluate(
            input(subExpiryMillis = now + 5 * day, held = true, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.HELD, d.kind)
        assertFalse(d.adFree)
    }

    @Test
    fun `held beats credits`() {
        val d = EntitlementRules.evaluate(
            input(adFreeUntilMillis = now + day, held = true, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.HELD, d.kind)
        assertFalse(d.adFree)
    }

    @Test
    fun `active subscription beats credits`() {
        val d = EntitlementRules.evaluate(
            input(subExpiryMillis = now + day, adFreeUntilMillis = now + day, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.SUBSCRIBER, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `credits win when nothing else active`() {
        val d = EntitlementRules.evaluate(
            input(adFreeUntilMillis = now + 2 * day, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.CREDITS, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `nothing owned returns NONE with ads on`() {
        val d = EntitlementRules.evaluate(input(lastVerifyMillis = now), now)
        assertEquals(EntitlementKind.NONE, d.kind)
        assertFalse(d.adFree)
    }

    // ── Expiry boundaries ───────────────────────────────────────

    @Test
    fun `sub expiry exactly now is grace not subscriber`() {
        val d = EntitlementRules.evaluate(
            input(subExpiryMillis = now, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.EXPIRED_GRACE, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `sub expiry one millisecond in future is subscriber`() {
        val d = EntitlementRules.evaluate(
            input(subExpiryMillis = now + 1, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.SUBSCRIBER, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `expired sub stays ad free inside grace window`() {
        val d = EntitlementRules.evaluate(
            input(subExpiryMillis = now - day + 1, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.EXPIRED_GRACE, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `expired sub at grace boundary drops to NONE`() {
        // Grace window is 3 days: expired 3 days ago = exactly at boundary.
        val d = EntitlementRules.evaluate(
            input(subExpiryMillis = now - 3 * day, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.NONE, d.kind)
        assertFalse(d.adFree)
    }

    @Test
    fun `credits window expired falls to NONE`() {
        val d = EntitlementRules.evaluate(
            input(adFreeUntilMillis = now - 1, lastVerifyMillis = now),
            now,
        )
        assertEquals(EntitlementKind.NONE, d.kind)
        assertFalse(d.adFree)
    }

    // ── Re-verify staleness ─────────────────────────────────────

    @Test
    fun `never verified is stale`() {
        val d = EntitlementRules.evaluate(input(lastVerifyMillis = 0L), now)
        assertTrue(d.needsReverify)
    }

    @Test
    fun `verified within 24h is fresh`() {
        val d = EntitlementRules.evaluate(
            input(lastVerifyMillis = now - 23 * hour),
            now,
        )
        assertFalse(d.needsReverify)
    }

    @Test
    fun `verified older than 24h is stale`() {
        val d = EntitlementRules.evaluate(
            input(lastVerifyMillis = now - 24 * hour - 1),
            now,
        )
        assertTrue(d.needsReverify)
    }

    // ── BillingPeriodParser (expiry derivation) ─────────────────

    @Test
    fun `period P1M parses to 30 days`() {
        assertEquals(30L * 24 * 60 * 60, BillingPeriodParser.parse("P1M"))
    }

    @Test
    fun `period P1Y parses to 365 days`() {
        assertEquals(365L * 24 * 60 * 60, BillingPeriodParser.parse("P1Y"))
    }

    @Test
    fun `period P1W parses to 7 days`() {
        assertEquals(7L * 24 * 60 * 60, BillingPeriodParser.parse("P1W"))
    }

    @Test
    fun `period P1Y2M parses to 365 + 2 months of 30 days`() {
        assertEquals(425L * 24 * 60 * 60, BillingPeriodParser.parse("P1Y2M"))
    }

    @Test
    fun `period with time part ignores time`() {
        assertEquals(365L * 24 * 60 * 60, BillingPeriodParser.parse("P1YT12H"))
    }

    @Test
    fun `blank and invalid periods return null`() {
        assertEquals(null, BillingPeriodParser.parse(""))
        assertEquals(null, BillingPeriodParser.parse(null))
        assertEquals(null, BillingPeriodParser.parse("garbage"))
        assertEquals(null, BillingPeriodParser.parse("P"))
        assertEquals(null, BillingPeriodParser.parse("1M"))
    }

    // ── PurchaseMapper expiry derivation ────────────────────────

    @Test
    fun `purchase mapper maps fields and derives 30-day sub expiry`() {
        val purchase = FakePurchase(
            products = listOf("ad_free_monthly"),
            token = "tok-1",
            time = 1_700_000_000_000L,
            autoRenewing = true,
            suspended = false,
            acknowledged = false,
        )
        val infos = PurchaseMapper.map(listOf(purchase), now)
        assertEquals(1, infos.size)
        val info = infos[0]
        assertEquals(Products.SUBSCRIPTION, info.productId)
        assertEquals("tok-1", info.purchaseToken)
        assertEquals(1_700_000_000_000L, info.purchaseTimeMillis)
        assertTrue(info.autoRenewing)
        assertFalse(info.suspended)
        assertFalse(info.acknowledged)
        // Derived: purchaseTime + 30-day fallback (secondsFromPurchase = null).
        assertEquals(1_700_000_000_000L + 30L * day, info.expiryMillis)
    }

    @Test
    fun `purchase mapper treats one-time product as no expiry`() {
        val purchase = FakePurchase(
            products = listOf("premium_lifetime"),
            token = "tok-2",
            time = 1_700_000_000_000L,
            autoRenewing = false,
            suspended = false,
            acknowledged = true,
        )
        val info = PurchaseMapper.map(listOf(purchase), now)[0]
        assertEquals(Products.LIFETIME, info.productId)
        assertEquals(0L, info.expiryMillis)
        assertTrue(info.acknowledged)
    }

    @Test
    fun `secondsFromPurchase returns null in billing 9_1_0`() {
        val purchase = FakePurchase(
            products = listOf("ad_free_monthly"),
            token = "tok-3",
            time = 0L,
        )
        assertEquals(null, BillingPeriodParser.secondsFromPurchase(purchase))
    }
}

/**
 * Test double for Play Billing's [Purchase]: the real class eagerly touches a
 * GMS internal singleton in its constructor, which is unavailable on the JVM
 * test classpath. [Purchase] is non-final with public non-final getters, so
 * overriding them gives the mapper exactly what it reads.
 */
private class FakePurchase(
    private val products: List<String>,
    private val token: String,
    private val time: Long,
    private val autoRenewing: Boolean = false,
    private val suspended: Boolean = false,
    private val acknowledged: Boolean = false,
) : Purchase("com.charles.pocketassistant", "{}") {
    override fun getProducts(): MutableList<String> = products.toMutableList()
    override fun getPurchaseToken(): String = token
    override fun getPurchaseTime(): Long = time
    override fun isAcknowledged(): Boolean = acknowledged
    override fun isAutoRenewing(): Boolean = autoRenewing
    override fun isSuspended(): Boolean = suspended
}