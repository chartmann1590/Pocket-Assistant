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
        assertTrue(repo.queryPurchases().isEmpty())
    }

    @Test
    fun `fake repo purchase adds product and ack`() = kotlinx.coroutines.runBlocking {
        val repo = FakeBillingRepository()
        repo.launchPurchase(fakeActivity(), Products.LIFETIME)
        val purchases = repo.queryPurchases()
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
            override suspend fun queryPurchases() = throw RuntimeException("fail")
            override suspend fun launchPurchase(activity: android.app.Activity, productId: String): BillingOutcome =
                throw RuntimeException("fail")
            override suspend fun acknowledge(purchaseToken: String) = false
        }
        val mgr = EntitlementManager(store, badRepo)

        val entitled = mgr.isEntitled()
        assertFalse(entitled) // falls back to cached NONE
    }
}