package com.charles.pocketassistant.billing

import com.charles.pocketassistant.data.datastore.SettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round-6 checklist F: restore / re-verify flow tests.
 *
 * Uses the debug-only [FakeBillingRepository] + a real Robolectric
 * [SettingsStore] to prove the full cache→query→persist→re-evaluate cycle
 * without a device or Play Console products.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BillingRestoreTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = System.currentTimeMillis()

    private fun context() =
        org.robolectric.RuntimeEnvironment.getApplication()

    /** Robolectric provides a real Activity; FakeBillingRepository never touches it. */
    private fun fakeActivity(): android.app.Activity =
        org.robolectric.Robolectric.setupActivity(android.app.Activity::class.java)

    /**
     * DataStore's preferencesDataStore is a singleton per context, so premium
     * cache fields written by one test leak into the next. Reset them before
     * every test so each starts from a clean store.
     */
    @Before
    fun resetPremiumCache() {
        runBlocking {
            SettingsStore(context()).update {
                it.copy(
                    premiumLifetime = false,
                    premiumSubExpiry = 0L,
                    premiumSubToken = "",
                    premiumLastVerify = 0L,
                )
            }
        }
    }

    // ── Fake repository basics ──────────────────────────────────

    @Test
    fun `fake repo returns both products`() = kotlinx.coroutines.runBlocking {
        val repo = FakeBillingRepository()
        val offers = repo.queryProducts()
        assertEquals(2, offers.size)
        val sub = offers.first { it.productId == Products.SUBSCRIPTION }
        val lt = offers.first { it.productId == Products.LIFETIME }
        assertTrue(sub.isSubscription)
        assertEquals("month", sub.period)
        assertFalse(lt.isSubscription)
    }

    @Test
    fun `fake repo empty purchases initially`() = kotlinx.coroutines.runBlocking {
        val repo = FakeBillingRepository()
        val result = repo.queryPurchases()
        assertTrue(result.purchases.isEmpty())
        assertTrue(result.allOk)
    }

    @Test
    fun `fake repo purchase adds product and ack`() = kotlinx.coroutines.runBlocking {
        val repo = FakeBillingRepository()
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)
        val purchases = repo.queryPurchases().purchases
        assertEquals(1, purchases.size)
        assertEquals(Products.LIFETIME, purchases[0].productId)
        assertTrue(purchases[0].acknowledged)
    }

    // ── Manager cache cycle ─────────────────────────────────────

    @Test
    fun `manager cached decision is NONE on fresh store`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        val mgr = EntitlementManager(store, repo)

        val d = mgr.cachedDecision()
        assertEquals(EntitlementKind.NONE, d.kind)
        assertFalse(d.adFree)
        assertTrue(d.needsReverify) // lastVerifyMillis == 0
    }

    @Test
    fun `manager refreshIfNeeded with no purchases stays NONE`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        val mgr = EntitlementManager(store, repo)

        val d = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.NONE, d.kind)
        assertFalse(d.adFree)
        assertFalse(d.needsReverify) // lastVerifyMillis just set
    }

    @Test
    fun `manager refreshIfNeeded with lifetime purchase grants LIFETIME`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)
        val mgr = EntitlementManager(store, repo)

        val d = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.LIFETIME, d.kind)
        assertTrue(d.adFree)
        assertFalse(d.needsReverify)

        // Verify persisted in DataStore.
        val s = store.settings.first()
        assertTrue(s.premiumLifetime)
    }

    @Test
    fun `manager refreshIfNeeded with sub purchase grants SUBSCRIBER`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        repo.launchPurchase(fakeActivity(), Products.SUBSCRIPTION)
        val mgr = EntitlementManager(store, repo)

        val d = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.SUBSCRIBER, d.kind)
        assertTrue(d.adFree)

        val s = store.settings.first()
        assertTrue(s.premiumSubExpiry > System.currentTimeMillis())
        assertTrue(s.premiumSubToken.isNotEmpty())
    }

    @Test
    fun `manager acknowledgePending acknowledges all`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)
        val mgr = EntitlementManager(store, repo)

        val ok = mgr.acknowledgePending()
        assertTrue(ok)
    }

    @Test
    fun `isEntitled never throws and returns cached on failure`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        // Use a repo that always throws.
        val badRepo = object : BillingRepository {
            override val isReady = false
            override suspend fun queryProducts() = throw RuntimeException("fail")
            override suspend fun queryPurchases(): PurchaseQueryResult = throw RuntimeException("fail")
            override suspend fun launchPurchase(activity: android.app.Activity, productId: String): BillingOutcome =
                throw RuntimeException("fail")
            override suspend fun acknowledge(purchaseToken: String) = false
        }
        val mgr = EntitlementManager(store, badRepo)

        val entitled = mgr.isEntitled()
        assertFalse(entitled) // falls back to cached NONE
    }

    // ── Round 26 regression: failed queries must NOT poison the cache ──────
    //
    // Round 25 root cause: queryPurchases() returned responseCode=-1 (billing
    // not connected yet); the manager treated it as "user owns nothing" and
    // cached kind=NONE with needsReverify=false, so every later refresh
    // answered from that poisoned cache even after billing setup finished.

    @Test
    fun `failed query does not cache NONE and stays re-verifiable`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        repo.failInApp = true
        repo.failSubs = true
        val mgr = EntitlementManager(store, repo)

        val d = mgr.refreshIfNeeded()
        // A failed query is NOT "owns nothing": the cached decision must stay
        // as it was (NONE, but needsReverify=true — NOT poisoned to false).
        assertEquals(EntitlementKind.NONE, d.kind)
        assertTrue("needsReverify must stay true after a failed query", d.needsReverify)

        // Cache fields untouched: no verify timestamp was written.
        val s = store.settings.first()
        assertEquals("premiumLastVerify must not be written on failure", 0L, s.premiumLastVerify)
        assertFalse(s.premiumLifetime)
    }

    @Test
    fun `failed query does not clear needsReverify on poisoned cache`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        // Poisoned cache: lastVerify in the past → needsReverify=true, then a
        // failed query must not overwrite it with a "verified NONE".
        runBlocking {
            store.update { it.copy(premiumLastVerify = now - 2 * day) }
        }
        repo.failInApp = true
        repo.failSubs = true
        val mgr = EntitlementManager(store, repo)

        val d = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.NONE, d.kind)
        assertTrue("needsReverify must stay true after a failed query", d.needsReverify)
        val s = store.settings.first()
        assertEquals("premiumLastVerify must stay stale", now - 2 * day, s.premiumLastVerify)
    }

    @Test
    fun `partial success applies lifetime half only and keeps sub unknown`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        // Simulate a lifetime purchase; only the INAPP half succeeds.
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)
        repo.failSubs = true
        val mgr = EntitlementManager(store, repo)

        val d = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.LIFETIME, d.kind)
        assertTrue(d.adFree)
        // The SUBS half is unknown → the cache must NOT be marked verified.
        assertTrue("needsReverify must stay true when only half the query succeeded", d.needsReverify)
        val s = store.settings.first()
        assertTrue(s.premiumLifetime)
        assertEquals("premiumLastVerify must stay untouched on partial success", 0L, s.premiumLastVerify)
    }

    @Test
    fun `failed query then successful query applies purchases`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        repo.failInApp = true
        repo.failSubs = true
        val mgr = EntitlementManager(store, repo)

        // First refresh: both fail → nothing cached.
        val d1 = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.NONE, d1.kind)
        assertTrue(d1.needsReverify)

        // Billing setup finishes; user owns a lifetime purchase.
        repo.failInApp = false
        repo.failSubs = false
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)

        // Second refresh (forced, like onBillingReady / restore): applies.
        val d2 = mgr.refreshIfNeeded(force = true)
        assertEquals(EntitlementKind.LIFETIME, d2.kind)
        assertTrue(d2.adFree)
        assertFalse(d2.needsReverify)
    }

    @Test
    fun `onBillingReady re-queries after a failed first query`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        repo.failInApp = true
        repo.failSubs = true
        val mgr = EntitlementManager(store, repo)

        // Simulate round 25: first query fails before billing is connected.
        mgr.refreshIfNeeded()
        val queriesBefore = repo.queryCount

        // Billing setup finishes OK, purchases exist.
        repo.failInApp = false
        repo.failSubs = false
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)

        // The DI setup-finished callback calls onBillingReady: it MUST re-query
        // (not answer from the poisoned cache) and apply the purchase.
        mgr.onBillingReady()

        assertTrue("onBillingReady must re-query the repository", repo.queryCount > queriesBefore)
        val d = mgr.cachedDecision()
        assertEquals(EntitlementKind.LIFETIME, d.kind)
        assertTrue(d.adFree)
    }

    @Test
    fun `restore-style force refresh bypasses poisoned cache`() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val store = SettingsStore(ctx)
        val repo = FakeBillingRepository()
        val mgr = EntitlementManager(store, repo)

        // Poison the cache exactly like round 25: verified NONE.
        runBlocking {
            store.update { it.copy(premiumLastVerify = now) }
        }
        // User owns a lifetime purchase (Play-side), cache says NONE.
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)

        // Unforced refresh: cache is fresh → answers from cache (NONE).
        val dCached = mgr.refreshIfNeeded()
        assertEquals(EntitlementKind.NONE, dCached.kind)

        // Forced refresh (restore): must re-query and apply the purchase.
        val dForced = mgr.refreshIfNeeded(force = true)
        assertEquals(EntitlementKind.LIFETIME, dForced.kind)
        assertTrue(dForced.adFree)
    }
}