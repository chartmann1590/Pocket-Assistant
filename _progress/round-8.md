# Round 8 — Billing query defect fix

Branch: laura/offline-ai-tasks, head 628ab38 (from round 7). English-only notes.

## Problem

**Device evidence (Dec 24, Pixel 8 Pro, round-7 build 714c3f1):**
- Opening Settings → Premium shows unprompted: "Purchase failed: All products should be of the same product type."
- ES: "Error de compra: All products should be of the same product type."
- Both products show "Prices unavailable" (expected — no Play Console products exist yet)

**Root cause (verified by Sakura):**
- `PlayBillingRepository.queryProducts()` at line ~173 puts BOTH products in ONE QueryProductDetailsParams
- Products.SUBSCRIPTION uses ProductType.SUBS, Products.LIFETIME uses ProductType.INAPP
- BillingClient requires every product in a single queryProductDetails call to be the same product type
- The call fails before any product lookup happens
- This would prevent prices from EVER loading, even after Console products exist

## Plan

### PART 0 — Fix the query splitting bug
**File**: app/src/main/java/com/charles/pocketassistant/billing/BillingRepository.kt

**Lines 172-193** (current): Single query with both products (SUBS + INAPP) mixed.
**Fix**: Split into two separate queryProductDetails calls:
1. Query only SUBS product (ad_free_monthly)
2. Query only INAPP product (premium_lifetime)
3. Merge results, handle partial failures (if one fails, return the other)
4. Keep existing toOffer() mapping unchanged (lines 195-213)

**Test seam**: Create a pure function that builds QueryProductDetailsParams lists, extractable for unit testing.

### PART 1 — Add unit tests for query isolation
**Files**: 
- app/src/test/java/com/charles/pocketassistant/billing/BillingQueryIsolationTest.kt (new)

**Tests to add**:
1. No single query's product list mixes ProductTypes
2. Both queries are issued (SUBS and INAPP)
3. Failure in one query still returns the other's offers (partial success)
4. Use FakeBillingRepository as stub around query seam

### PART 2 — Fix Premium screen error state
**Files**:
- app/src/main/java/com/charles/pocketassistant/ui/ViewModels.kt (PremiumViewModel, lines 3055-3180)

**Root cause**: Line 3094-3096 in load() sets `message` on query failure:
```kotlin
}.onFailure {
    _state.value = _state.value.copy(busy = false, message = it.message ?: "")
}
```
This message is displayed on PremiumScreen line 128-134 via `premium_purchase_error` string.

**Fix**:
1. Distinguish background query failures (load()) from user-action failures (purchase/restore)
2. Background query failure → only "Prices unavailable" state, no error message
3. Purchase/restore failure → show error message (existing behavior, correct)
4. Add test for this state rule in ViewModel

### Gate
- Run full test suite with XML counts
- Release dex scan for $1.99/$19.99
- scripts/check-apk-so.sh on release APK

## Device steps for Sakura (to be written at end, not done here)

---