# Round 2d — defect fixes (laura/offline-ai-tasks)

Status: START 16:47 UTC. Clean tree at ca06fb3 (fresh restart after previous session produced no commits).
Gates on clean ca06fb3: BUILD SUCCESSFUL in 10s (up-to-date from 2c run).

## Defects to fix
1. NONE tasks lose picked date/time (TasksScreen 131/289, addManualTask ViewModels:1699; "Due:" label hidden when repeat=NONE TasksScreen:315)
2. ICS export drops recurrence rule (no RRULE); import ignores RRULE; Feb-29 annuals not importable; INTERVAL>1 unrepresentable
3. ICS dueAt computed in device zone instead of task zone (TaskIcsFormat:264)
4. ICS SUMMARY not unescaped on import (:218) — round-trip loses punctuation
5. Imported reminder IDs random (scheduleRemindersForImported ViewModels:2095); not stable across re-import; pre-commit entities used for scheduling

## Plan
- [ ] defect 5: commit() returns committed tasks; launchers use committed entities + deterministic reminder IDs
- [ ] defect 3: ICS dueAt computed in resolved task zone (RecurrenceEngine.localStringToMillis)
- [ ] defect 4: SUMMARY unescape on parse + round-trip test
- [ ] defects 1: NONE path persists dueAtLocal/timeZone/dueAt via RecurrenceEngine.localStringToMillis; "Due:" label fix
- [ ] defect 2: export RRULE for all recurrence types (INTERVAL=1 only, BYMONTH/BYMONTHDAY for annual); import RRULE when X-POCKET-RECURRENCE absent (reject INTERVAL>1 with honest error)
- [ ] honesty: X-POCKET-CREATEDAT/UPDATEDAT millis (COMPLETED stays seconds); DTSTAMP instant
- [ ] tests: NONE round-trip, RRULE export/import incl. Feb-29 2028 annual, TZ mismatch exact-millis, SUMMARY round-trip, deterministic reminder IDs
- [ ] gates + counts from XML; commit; push once; CI max 2 checks; STOP

## Log
- 16:47 restart; gates green on clean tree
