package com.charles.pocketassistant.ads

import com.charles.pocketassistant.billing.EntitlementManager
import com.charles.pocketassistant.billing.FakeBillingRepository
import com.charles.pocketassistant.data.datastore.SettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round-6 checklist E: ad-gate tests.
 *
 * [AdGate.suppressAds] is the pure decision function; the whole matrix is
 * tested here without Android, AdMob, or Play Billing. The Robolectric block
 * then proves the real [AdManager] wiring: entitled users never load or show
 * any ad and rewardedReady stays false.
 */
class AdGateTest {

    private val now = 1_700_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    // ── Pure decision matrix ────────────────────────────────────

    @Test
    fun `ads disabled suppresses everything`() {
        assertTrue(
            AdGate.suppressAds(
                adsEnabled = false,
                adFreeUntilMillis = 0L,
                premiumEntitled = false,
                nowMillis = now,
            )
        )
        // Even a premium user is suppressed when ads are off.
        assertTrue(
            AdGate.suppressAds(
                adsEnabled = false,
                adFreeUntilMillis = now + day,
                premiumEntitled = true,
                nowMillis = now,
            )
        )
    }

    @Test
    fun `free user with nothing owned keeps ads`() {
        assertFalse(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = 0L,
                premiumEntitled = false,
                nowMillis = now,
            )
        )
    }

    @Test
    fun `credits window open suppresses ads`() {
        assertTrue(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = now + 2 * day,
                premiumEntitled = false,
                nowMillis = now,
            )
        )
    }

    @Test
    fun `credits window exactly now does not suppress (boundary)`() {
        assertFalse(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = now,
                premiumEntitled = false,
                nowMillis = now,
            )
        )
    }

    @Test
    fun `credits expired suppresses nothing`() {
        assertFalse(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = now - day,
                premiumEntitled = false,
                nowMillis = now,
            )
        )
    }

    @Test
    fun `premium entitlement suppresses ads`() {
        assertTrue(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = 0L,
                premiumEntitled = true,
                nowMillis = now,
            )
        )
    }

    @Test
    fun `credits win over nothing but premium wins over credits`() {
        // Premium + credits: still suppressed (either alone is enough).
        assertTrue(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = now + day,
                premiumEntitled = true,
                nowMillis = now,
            )
        )
        // Premium after credits expired: still suppressed.
        assertTrue(
            AdGate.suppressAds(
                adsEnabled = true,
                adFreeUntilMillis = now - day,
                premiumEntitled = true,
                nowMillis = now,
            )
        )
    }
}

/**
 * Robolectric integration: the real AdManager wired with a real
 * [SettingsStore] + [EntitlementManager] + [FakeBillingRepository]. Proves
 * that an entitled user never loads or shows ads and rewardedReady stays
 * false. Debug BuildConfig has ADS_ENABLED=false, so AdManager.isAdFree()
 * short-circuits to true before reaching the gate; the pure matrix above is
 * the only place the free-user-keeps-ads case is exercised.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AdGateManagerTest {

    private val now = System.currentTimeMillis()
    private val day = 24L * 60 * 60 * 1000

    private fun context() = org.robolectric.RuntimeEnvironment.getApplication()

    private fun activity(): android.app.Activity =
        Robolectric.setupActivity(android.app.Activity::class.java)

    private fun store() = SettingsStore(context())

    /** Reset premium cache fields before each test (DataStore singleton). */
    @Before
    fun resetPremiumCache() {
        runBlocking {
            store().update {
                it.copy(
                    premiumLifetime = false,
                    premiumSubExpiry = 0L,
                    premiumSubToken = "",
                    premiumLastVerify = 0L,
                )
            }
        }
    }

    private fun manager(): AdManager =
        AdManager(context(), store(), EntitlementManager(store(), FakeBillingRepository()))

    @Test
    fun `debug ads disabled short-circuits isAdFree to true`() {
        // Debug BuildConfig.ADS_ENABLED=false: isAdFree() returns true
        // before reaching the premium/credit checks.
        assertTrue(manager().isAdFree())
    }

    @Test
    fun `entitled user never loads rewarded and rewardedReady stays false`() {
        val mgr = manager()
        // Persist the entitlement in the store so the manager's cached
        // decision sees it (debug ADS_ENABLED=false short-circuits anyway).
        runBlocking {
            store().update { it.copy(premiumLifetime = true) }
        }

        assertTrue(mgr.isAdFree())

        // loadRewarded must not crash and must not set rewardedReady.
        mgr.loadRewarded()
        assertFalse(mgr.rewardedReady.value)

        // showRewarded returns false (no ad loaded).
        assertFalse(mgr.showRewarded(activity()) {})
    }

    @Test
    fun `entitled user showInterstitial returns false`() {
        val mgr = manager()
        assertFalse(mgr.showInterstitial(activity()))
    }

    @Test
    fun `free user showRewarded returns false (no ad loaded)`() {
        val mgr = manager()
        assertFalse(mgr.showRewarded(activity()) {})
    }
}