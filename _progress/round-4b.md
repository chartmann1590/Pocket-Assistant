# Round 4b: Fix bulk-AI local-model pipeline

## Progress

### 2026-12-20 14:30 - Session started
- Resumed from checkpoint after context compaction
- Reviewing remaining work: AlarmScheduler, ViewModels, AssistantScreen, LiteRtLmBridge, TaskIcsFormat, tests

### 2026-12-20 14:35 - AlarmScheduler fixes
- Fixed `schedule()` to cancel stale alarm when no future occurrence (was silently returning)
- Fixed `rescheduleAll()` to cancel alarms for tasks with no future alarm (was only setting new ones)
- Both now call `cancel(context, task.id)` when `fireAt == null || fireAt <= now`

### 2026-12-20 14:40 - BulkTaskApplier create path fixes (defect 10)
- Fixed `timeZone = null` → now sets `java.util.TimeZone.getDefault().id`
- Fixed seconds truncation: added `LOCAL_DT_FULL` formatter with seconds, used in create path
- Fixed anchor-for-none: only sets `recurrenceAnchor` when `recurrenceName != "NONE"`
- Fixed edit-to-annual: now sets `recurrenceAnchor` from existing `dueAtLocal` when changing to ANNUAL
- Removed unused `applyComplete` method (was dead code after transactional refactor)

### Next
- ViewModels.kt: wire saveMessage returned id, fix isBulkTaskIntent gate, fix handleBulkTaskIntent empty-DB/no-model paths
- AssistantScreen.kt: FAILED card confirm button, new strings
- LiteRtLmBridge.java: Part A (explicit maxNumTokens per tier, low-temp SamplerConfig, logging)
- TaskIcsFormat.kt: ICS UID dedup
- Write all required tests
- Run full gradle gate
- Commit and push
