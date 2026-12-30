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

## Gate results (Dec 24 2026, offline build, head 7481b45)

Command: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug assembleRelease --offline`
Result: **BUILD SUCCESSFUL in 2m** (all tasks passed, including lintDebug and both assemble tasks).

Test counts (from `app/build/test-results/*/TEST-*.xml`):
- testDebugUnitTest: **tests=381 skipped=0 failures=0 errors=0**
- testDebugBridgeContract: **tests=22 skipped=0 failures=0 errors=0**
- New tests this round: BillingQueryIsolationTest (4 tests) + PremiumViewModelStateTest (3 tests) — both included in the counts above.

Lint (app/build/reports/lint-results-debug.*):
- **0 errors**, 118 warnings + 4 hints reported; 13 warnings + 1 hint filtered by lint-baseline.xml.
- No new lint errors introduced; OldTargetApi (targetSdk 36) warning is pre-existing.

Release APK scans (app/build/outputs/apk/release/app-release-unsigned.apk):
- Dex price-string scan: extracted classes.dex..classes6.dex, grepped for `$1.99`, `$19.99`, bare `1.99`/`19.99` → **no hardcoded price strings in any dex** (prices come from Play at runtime, as required).
- Billing product IDs sanity check: `ad_free_monthly` / `premium_lifetime` found in classes3.dex (billing code is bundled).
- `scripts/check-apk-so.sh app/build/outputs/apk/release/app-release-unsigned.apk`: **PASS**
  - lib/arm64-v8a/liblitertlm_jni.so = 10005600 bytes (expected)
  - lib/x86_64/liblitertlm_jni.so = 11172000 bytes (expected)
  - DT_NEEDED closure complete (all non-system deps bundled in lib/arm64-v8a/)

## Device steps for Sakura (NOT done here — device testing must happen on hardware)

Preconditions:
- Do NOT create Play Console products unless the owner explicitly asks; price loading stays blocked until `ad_free_monthly` (SUBS) and `premium_lifetime` (INAPP) exist in Play Console.
- Install the round-8 build (head 7481b45, release or debug APK built from this branch) on the Pixel 8 Pro that showed the round-7 defect.

Steps:
1. Launch the app, open **Settings → Premium**.
2. Verify NO error banner/message appears on screen entry (round-7 defect: "Purchase failed: All products should be of the same product type"). Expected: only the "Prices unavailable" state for both products, since no Console products exist yet.
3. Repeat in **Spanish** locale (Settings → Language → Español): same expectation — no "Error de compra: ..." message, only "Precios no disponibles" state.
4. Leave the screen and reopen it a few times; the error must never appear (background query failures must stay silent).
5. Optional negative check: with no Console products, tapping a purchase/restore button SHOULD still surface an error message (user actions are allowed to show errors) — record what it says.
6. Capture screenshots/logcat of each step as evidence (adb logcat filtered for BillingRepository / PremiumViewModel).
7. After the owner creates the Play Console products: reinstall/refresh, reopen Settings → Premium and verify real prices load ($1.99/month, $19.99 lifetime as configured in Console) and that purchase flow starts normally.

Report back: pass/fail per step, screenshots, and any logcat lines showing the query behavior (two separate queryProductDetails calls, partial-success handling).

---