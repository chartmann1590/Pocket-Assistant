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