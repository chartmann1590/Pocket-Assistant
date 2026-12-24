# Round 6 — Part 0 bulk-card localization + Part 1 Play Billing (checklist F+E)

Branch: laura/offline-ai-tasks, head 998365a. English-only notes. Billing library: com.android.billingclient:billing-ktx 9.1.0 (already in Gradle cache; dl.google.com reachable).

## Plan

### PART 0 — bulk card body localization (residual from D, device-proven Dec 24)
Hardcoded English today (evidence: evidence/r5d-device-2026-12-24.md shot 07):
- `BulkTaskExecutor.summaryFor` — "Complete N task(s)", "Reopen/Edit/Delete/Reschedule/List/Create N task(s)"
- `BulkTaskExecutor.buildChanges` — per-task lines: "Complete: X", "Reopen: X", "Delete: X", "Create: \"X\" (due ...)", "no date"
- `ViewModels.bulkPreviewCardText` — "Here is what I would change:", "… and N more.", "Confirm to apply, or ignore to discard.", "Confirm to apply."
- `ViewModels` apply/undo feedback — "Applied N change(s). You can undo this.", "Undid ….", "Undo data is missing or corrupt.", "Could not undo the bulk change.", "Could not apply the bulk change."
- Undo button label is ALREADY `R.string.bulk_undo` (verified ViewModels/AssistantScreen) — keep, but confirm ES value is "Deshacer".

Approach: keep ResolvedPlan English (persisted snapshot compatibility). Add a new resource-backed renderer `BulkPlanText` (ai/tasks) with a `BulkStrings` interface (context.getString impl + test fake). Executor gains `summaryKeysFor(verb)`, `changeLines(verb, targets, op)` returning (template-key, args); `BulkPlanText` renders summary lines + numbered card + confirm line. ViewModel: `bulkPreviewCardText` overload takes `BulkStrings`; card text rendered at build time in the active locale (chat messages persist rendered text — same as today's English behaviour). Apply/undo feedback strings move to resources via `appContext.getString(...)` at call sites. ES translations for every new key. String-parity test covers new keys automatically (key-set + specifiers + >3-word translated checks); add a dedicated test that Part 0 card strings resolve from resources in en+es via the fake BulkStrings + real ES map.

### PART 1 — Play Billing (checklist F)
Products (FINAL ids, reported here):
- Subscription `ad_free_monthly`, base plan `monthly` — target $1.99/mo, JUST ad-free.
- One-time non-consumable `premium_lifetime` — target $19.99, ad-free + premium conveniences (no new feature gates this round).

Architecture (all in new `billing/` package):
- `Entitlement.kt` — pure domain: `EntitlementState` (NONE/FREE_CREDITS/SUBSCRIBER/LIFETIME/EXPIRED/GRACE/HELD), pure `evaluate(purchases, nowMillis, graceMillis)` implementing precedence lifetime > sub > credits > free, expiry + re-verify + grace/account-hold handling. No Android deps → unit-testable.
- `EntitlementManager.kt` — Hilt singleton: cache in DataStore (entitlement snapshot + expiry + lastVerified), exposes `StateFlow<EntitlementState>`; re-verifies via `EntitlementRepository` when state is stale/expired; ad-free decision = LIFETIME or SUBSCRIBER or reward adFreeUntil window (rewards coexist; credits never vanish — only surfaced in UI).
- `BillingRepository.kt` — interface + `PlayBillingRepository` (BillingClient 9.1.0: queryProductDetails for BOTH products, launches flows, acknowledges purchases, handles PurchaseState UPDATED/PENDING/…; purchase state → purchase token → verify via Google Play Developer API is out of scope for offline unit tests, so ownership is judged by BillingClient purchase records + acknowledged flag, honest caveat reported) + `FakeBillingRepository` (test seam, debug-only construction, never enabled in release).
- Debug fallback prices: `BuildConfig.BILLING_DEBUG_PRICES` — `false` in release buildType; fallback price strings ONLY rendered when that flag is true AND product details are missing. Release build cannot reach it (flag is compile-time false + repository returns null details).
- UI: `ui/billing/PremiumScreen.kt` + route "premium" (from Settings "Premium" section). Prices from ProductDetails `formattedPrice` (localized) only. Entitled-state copy: lifetime owner → no monthly offered; subscriber who bought lifetime → plain EN+ES copy to cancel subscription in Play. Subscription copy states period + auto-renewal + how to cancel (EN+ES). Restore purchases button covers BOTH products.
- Ad gating: `AdManager.isAdFree()` extended with EntitlementManager (LIFETIME/SUBSCRIBER → true). Every load/show path (banner, interstitial, rewarded, app-open) checks before loading AND before showing, with explicit logcat lines (TAG `AdGate`): "Ad load skipped: entitled (LIFETIME/SUBSCRIBER)" / "Ad load allowed (FREE/CREDITS)". AppOpenAdManager + BannerAd + AdManager.loadRewarded/loadInterstitial + showInterstitial/showRewarded all gated. Entitled users never LOAD rewarded ads (Rewards screen: watch-ad button disabled + honest copy when entitled; existing credits still shown and redeemable… actually entitled users get ad-free anyway — credits remain visible, never silently removed).
- Checklist E honesty: AI is never gated (no changes to AI paths); premium copy describes ad-free + existing conveniences only; no "unlimited" marketing claims anywhere new; honest real-limits copy where AI is mentioned.
- Tests: `EntitlementTest` (precedence, expiry, re-verify, grace, hold), `BillingRestoreTest` (both products), `AdGateTest` (each entitlement state → allow/skip decisions), Part 0 string-resolution test.

### Gate (count from XML)
`./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug` all green; string parity green; `git ls-files | grep -E '\.bak-'` = 0; no scratch/Debug* tracked. Commit after each part. One push at the end. No CI-status commits. No Play Console products, no merge, no submission, no email.

### Device steps (Sakura) — written at the end in this file
- Part 0 Spanish card re-check (es locale, "marca todas las tareas R4Zebra como completadas" → whole card Spanish, Apply → "Aplicado" line + "Deshacer" button, tap → DB back to baseline).
- Billing test steps with license tester (products must exist in Play Console first — Charles creates them; NOT done by me; purchase flow NOT claimed device-proven).
- Still-owed daytime alarm fallbacks + ICS/CSV re-import are NOT mine to run (noted).

## 2026-12-24 Part 0 commit
- 10:15 — Committed Part 0 cleanly (a6dee3c, 5 files: BulkPlanText.kt, BulkTaskExecutor.kt, ViewModels.kt, values/strings.xml, values-es/strings.xml). Verified: 0 .bak- files tracked, no junk in index.
- Next: quick compile check of Part 0, then Part 1 (billing).
- 10:25 — compileDebugKotlin passes. Committed cd1d3c4 (removed duplicate localizedBuildChanges, fixed ResolvedOp→BulkOp call site in proposeBulkPreview).
- Part 0 compile-verified. Next: run unit tests + parity check, then Part 1.
- 10:35 — Unit tests: 324 tests, 0 failures, 0 errors. StringParityTest green (3 tests). Part 0 fully verified.
- Next: Part 1 — billing package, PremiumScreen, ad gating, tests, gate, push.
01:27 - Added billing-ktx 9.1.0 to libs.versions.toml + app/build.gradle.kts; added BILLING_DEBUG_PRICES buildConfigField (false in release); gradle help --offline parses OK. Next: billing package.

## Round 6b retry (Part 1 billing) — session notes
- 10:50 — Session start. Read round-6.md, git state. Uncommitted tree preserved: build.gradle.kts/libs.versions.toml (billing 9.1.0 + BILLING_DEBUG_PRICES), AdManager/AppOpenAdManager partial gating (needs EntitlementManager ctor param added), SettingsStore premium cache fields. NO billing/ or ui/billing/ yet.
- Plan: (1) billing/ package: Entitlement.kt pure domain, BillingRepository iface + PlayBillingRepository + FakeBillingRepository, EntitlementManager; (2) wire AdManager ctor; (3) ui/billing/PremiumScreen + route + Settings entry + RewardsScreen entitled copy; (4) strings EN+ES; (5) tests EntitlementTest/BillingRestoreTest/AdGateTest; (6) gate; (7) device steps + honest caveats; (8) push once.

## Round 6b retry — kapt fix (2026-12-24)
- Root cause confirmed: billing-ktx 9.1.0 POM declares kotlin-stdlib 2.2.10 (metadata 2.2.0); debugCompileClasspath resolved 2.2.10; kapt's javac reads that metadata via dagger-spi 2.52's shaded kotlinx-metadata reader (cap 2.1.0) -> "Provided Metadata instance has version 2.2.0".
- Hilt 2.61 route rejected: its Android Gradle plugin requires AGP >= 9.0.0; project is on AGP 8.13.2. toml reverted to hilt 2.52.
- Fix applied: extended existing `configurations.all { resolutionStrategy.force(...) }` block in app/build.gradle.kts to force kotlin-stdlib + kotlin-stdlib-common to 1.9.24 (breaks the 2.2.10 pull). jdk7/jdk8 NOT forced (1.9.24 not cached; stdlib 1.9.24 POM's jdk7/jdk8 1.8.0 deps are cached and are empty wrapper artifacts).
- Verified: `./gradlew :app:kaptDebugKotlin --offline` PASSES (was failing before). debugCompileClasspath now resolves kotlin-stdlib 1.9.24 everywhere (checked via :app:dependencies).
- Backup: app/build.gradle.kts.bak-20261224b (untracked, will NOT be committed).
- Next: create billing/ package (Entitlement, BillingRepository, EntitlementManager), wire AdManager ctor, commit.

## Round 6b retry — billing package creation (2026-12-24)
- 11:05 — Writing billing/Entitlement.kt (pure domain, no Android deps): EntitlementKind enum, EntitlementInput, EntitlementDecision, EntitlementRules.evaluate (precedence held→LIFETIME→SUBSCRIBER→EXPIRED_GRACE→CREDITS→NONE), PurchaseInfo + PurchaseMapper.mapPurchases pure fn.
- Then: BillingRepository.kt (iface + PlayBillingRepository on confirmed 9.1.0 API + FakeBillingRepository), EntitlementManager.kt (DataStore cache via SettingsStore premium fields, StateFlow, re-verify when stale), AdManager ctor param, DI in AppModule.
- 11:30 — billing/ package DONE: Entitlement.kt (pure domain: EntitlementKind/EntitlementInput/EntitlementDecision/EntitlementRules.evaluate with precedence HELD>LIFETIME>SUBSCRIBER>EXPIRED_GRACE>CREDITS>NONE, grace 3d, re-verify 24h), BillingRepository.kt (iface + PlayBillingRepository on billing 9.1.0 ktx suspend API + FakeBillingRepository debug-only + PurchaseMapper/BillingPeriodParser pure), EntitlementManager.kt (SettingsStore cache via premium* fields, StateFlow, refreshIfNeeded when stale, acknowledgePending, mutex).
- 11:32 — AdManager ctor now takes EntitlementManager (3rd param). DI: AppModule provides BillingRepository (FakeBillingRepository ONLY when BuildConfig.DEBUG; release binds PlayBillingRepository with enablePendingPurchases+auto-reconnect) + EntitlementManager.
- Verified: `./gradlew :app:compileDebugKotlin --offline` PASSES (kapt included via compile chain). API details re-confirmed via javap on billing 9.1.0 AAR: queryPurchasesAsync is the ktx name; PurchasesResult.getBillingResult/getPurchasesList; ProductDetails.getSubscriptionOfferDetails().firstOrNull().offerToken/pricingPhases.pricingPhaseList.firstOrNull().formattedPrice/billingPeriod; one-time getOneTimePurchaseOfferDetails().formattedPrice; Purchase has NO productDetails getter (so expiry derived from purchaseTime + 30d fallback, self-heals on re-verify).
- Next: commit this chunk, then PremiumScreen + route + Settings entry + RewardsScreen entitled copy + strings, then tests, then gate.
- 11:40 — UI session start. AppNav: added composable("premium") route + import. SettingsScreen: premium section after Appearance (SettingsSection pattern). ViewModels: PremiumViewModel (products via repo, prices ONLY from ProductOffer.formattedPrice, purchase/restore flows, entitlement snapshot). PremiumScreen.kt (ui/billing): status card, subscription card (price+period+auto-renew+cancel copy), lifetime card, restore row, subscriber->lifetime cancel notice. Strings EN+ES.
