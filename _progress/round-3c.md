# Round 3c — Alarm Reachability & Scheduling

**Branch:** laura/offline-ai-tasks (head 4d76fac)  
**Date:** Dec 19, 2026  
**Scope:** Fix full-screen alarm reachability, single scheduling owner, early completion advance, recurrence bounds, alarm activity hardening, and smaller fixes

---

## Defect List (from brief)

### A. Full-screen alarm unreachable
- SettingsStore.alarmFullScreenIntent() defaults false
- setAlarmFullScreenIntent() never called by UI
- **Fix:** Remove preference entirely, gate on canShowFullScreen() alone

### B. Dual scheduling (device bug)
- Import arms BOTH AlarmReceiver and legacy ReminderReceiver per task
- Toggling off only cancels AlarmReceiver, leaves 185 ReminderReceiver alarms
- **Fix:** AlarmScheduler is only owner, cancel legacy PendingIntents on reschedule

### C. Early completion doesn't advance
- advanceAfterCompletion(now) returns first occurrence after now
- 2028-02-29 annual completed in 2026 returns 2028-02-29 again
- **Fix:** Advance to next occurrence strictly after max(now, current due), clear snooze

### D. Daily recurrence dies after ~13 months
- repeat(400) days from anchor fails for daily tasks anchored >400 days ago
- **Fix:** Arithmetic from anchor, check all recurrence types

### E. Alarm activity hardening
1. Remove MediaPlayer/vibration from AlarmActivity (service owns sound)
2. Add onNewIntent to replace displayed task
3. Format due time in task's zone, not raw ISO

### F. Smaller fixes (all required)
1. Permission refresh doesn't work (downstream combine)
2. scheduleAutoStop() cancels active ring unconditionally
3. Data URIs on full-screen/content PendingIntents
4. Correct log tags (AlarmRing, AlarmAction, AlarmBoot)
5. Onboarding blocks tasks-only users (skip for now)
6. "Today" tab lies when empty
7. Visual nits: permission spacing, snooze chip clipped, due year, pick-date icon

---

## Test Plan (sync-level)
- Complete recurring early arms ADVANCED occurrence (2028-02-29 annual in 2026 -> next 2029-02-28)
- Past-due daily anchored 2 years ago arms next day
- Reopen done arms
- Fire recurring re-arms next
- Dismiss leaves it armed
- Alarms-off leaves zero task alarms of either receiver

**Status:** IN PROGRESS  
**Commits:**
- _progress/round-3c.md created (initial defect list)
- **9f093b8** defect A complete (removed dead full-screen preference)
- **8f2f347** defect B complete (single scheduling owner, cancel legacy on alarms-off)
- **62822cd** defects C&D complete (early completion advances, arithmetic recurrence bounds)
- **5103434** defect E complete (alarm activity: no sound/vibration, onNewIntent, resource strings, zone-formatted due time)
- **f153149** defect-D regression fix (anchor-consumed semantics: first candidate is anchor+1 at earliest; daily/weekly/monthly/annual handle anchor-before-after and anchor-after-after; 100k iteration safety valves replace fixed repeat bounds)
- (next: defect F - smaller fixes)

---

## Investigation Notes
(adding notes as I grep and fix each group)
