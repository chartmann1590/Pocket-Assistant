# Round 6c — Bulk-Card Localization (Real End-to-End Fix)

## DEFECT LIST (from brief + Sakura device evidence)

### Root causes verified by Sakura in clone:
1. **ViewModels.kt ~1600**: Calls OLD 3-arg bulkPreviewCardText instead of localized 4-arg overload
2. **ViewModels.kt ~908**: 4-arg bulkPreviewCardText overload takes BulkStrings but NEVER USES IT — hardcoded English: "Here is what I would change:", "… and N more.", "Confirm to apply, or ignore to discard.", "Confirm to apply."
3. **Per-task lines**: Cards use ResolvedOp.changes (English "Complete: X") instead of BulkTaskExecutor.localizedBuildChanges
4. **Feedback strings**: "Dismissed." hardcoded at ViewModels.kt ~1830; need audit of ALL user-visible feedback in bulk apply/undo/dismiss flow
5. **Inner card duplication**: Summary "Complete 3 task(s)" appears twice — need to check if real or artifact

### TESTS REQUIRED:
- Spanish card: Assert NO English frame strings ("Complete 3 task(s)", "Confirm to apply", "Here is what I would change"); MUST contain ES summary, ES changes, ES confirm
- English card: Assert EN unchanged
- Feedback string resolution: Both locales for dismiss/apply/undo
- StringParityTest: Must cover every new key (already does via auto-checks)

## PLAN

1. Write progress file + commit
2. Grep/inspect ViewModels.kt to locate the broken paths (~1575, ~1600, ~908, ~1830)
3. Inspect BulkTaskExecutor.kt to see localizedSummaryFor/localizedBuildChanges
4. Inspect BulkPlanText.kt to see what already exists from round 6 Part 0
5. Fix ViewModels.kt ~1600 to call localized 4-arg bulkPreviewCardText
6. Fix ViewModels.kt ~908 to actually USE BulkStrings in 4-arg overload
7. Audit all feedback strings in bulk flow (~1830 and others)
8. Fix per-task lines to use localizedBuildChanges
9. Check inner card duplication
10. Write tests: Spanish card, English card, feedback strings
11. Run StringParityTest (should pass if all keys added)
12. Full gate: ./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --offline
13. Commit after each defect group
14. Push once at the end
15. Update _progress/round-6c.md with gate counts + Sakura device steps
16. STOP

## STATUS LOG

[START] Reading briefs...
[1] Investigated code paths:
- ViewModels.kt ~1600: confirmed calling OLD 3-arg bulkPreviewCardText(plan.reply, summary, plan.ops)
- ViewModels.kt ~907: 4-arg overload takes BulkStrings but NEVER USES IT (hardcoded English)
- ViewModels.kt ~1568-1577: summary uses op.summary.ifBlank { localizedSummaryFor(...) } — falls back to English
- Feedback strings found: "Could not apply the bulk change." (1747), "Could not apply this action." (1819), "Dismissed." (1830), "Undo data is missing or corrupt." (1854), "Could not undo the bulk change." (1876)
- Some feedback already localized: "Applied %d change(s)." + "You can undo this." (1737-1738), "Undid %s." (1870)
- BulkPlanText.kt has BulkStrings interface + ContextBulkStrings (resource-backed) + EnglishBulkStrings (test fallback)
- BulkTaskExecutor has localizedSummaryFor (331) and localizedBuildChanges (249) — both take BulkStrings
- SpanishBulkPlanBuilder exists (deterministic Spanish bulk plans)
- EN strings exist: bulk_summary_*, bulk_change_*, bulk_applied_count, bulk_undo_hint, bulk_undone_desc
- ES strings exist: same keys translated
- MISSING: bulk_confirm_or_ignore, bulk_confirm_apply, bulk_and_more, bulk_dismissed, bulk_could_not_apply_bulk, bulk_could_not_apply_action, bulk_undo_missing_or_corrupt, bulk_could_not_undo_bulk

[2] Next: Add missing EN+ES strings, fix ViewModels to use localized paths, add tests

[3] Fixes applied:
- strings.xml EN: added bulk_confirm_or_ignore, bulk_confirm_apply, bulk_and_more, bulk_card_default_header, bulk_dismissed, bulk_could_not_apply, bulk_could_not_apply_action, bulk_undo_missing, bulk_could_not_undo
- strings.xml ES: same keys translated
- BulkPlanText.kt: added cardDefaultHeader(), cardAndMore(n), cardConfirmOrIgnore(), cardConfirmApply(), feedbackDismissed(), feedbackCouldNotApplyBulk(), feedbackCouldNotApplyAction(), feedbackUndoMissing(), feedbackCouldNotUndoBulk() to BulkStrings interface + both impls
- ViewModels.kt bulkPreviewCardText 4-arg overload now USES BulkStrings for header/confirm/and-more/default-header
- ViewModels.kt proposeBulkPreview: uses localizedSummaryFor for summary + localizedBuildChanges for per-task change lines, passes strings to 4-arg card text
- ViewModels.kt feedback sites: all 5 feedback strings now localized via ContextBulkStrings
- BulkPreviewLocalizationTest.kt added: testSpanishCardFullyLocalized, testEnglishCardUnchanged, testCardFrameStringsLocalized, testFeedbackStringsLocalized

[4] Commits made:
- 8b1eaf4: strings EN+ES
- 6b5a2b8: BulkPlanText.kt interface + impls
- 2f0ffcf: ViewModels.kt card path + feedback
- 00839a5: BulkPreviewLocalizationTest.kt

[5] Gate run: PENDING (Java not available in this environment)
- Command: ./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --offline
- Test counts from XML: PENDING
- Gate status: PENDING

[6] Sakura device test steps (after gate passes):
1. Set device locale to Spanish (es)
2. Open app, go to assistant
3. Type: "marca todas las tareas R4Zebra como completadas"
4. Verify card is fully Spanish:
   - Header: "Esto es lo que cambiaría:" or similar Spanish header
   - Summary: "Completar N tarea(s)"
   - Per-task lines: "Completar: <title>"
   - Confirm: "Confirma para aplicar, o ignora para descartar."
5. Tap "Aplicar" (Apply) button
6. Verify feedback shows "Aplicado" line (e.g., "Aplicado N cambio(s).")
7. Tap "Deshacer" (Undo) button
8. Verify DB returns to baseline: 228 tasks / 191 open / 37 done
9. Dismiss leg: propose another bulk action, tap "Descartar" (Dismiss), verify feedback shows "Descartado."

[7] Next: Run gate, update this file with counts, push once, STOP