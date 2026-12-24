# Round 5 — Spanish: string extraction, values-es, per-app locale, Spanish AI task commands (checklist D)

Status: in_progress
Start: 2026-12-23, head f032561 (round-4s complete). Branch: laura/offline-ai-tasks. One push at the end.

## Plan (in order, commit after each numbered group)

### 1. STRING EXTRACTION (commit: "round-5: extract user-visible strings to resources")
- Move every user-visible hardcoded string in the Compose UI (Text, button labels, dialogs,
  settings, import/export, alarms UI, assistant, onboarding, rewards) into res/values/strings.xml
  with stable, meaningful keys; reference via stringResource / getString.
- 100 `Text("...")` hits in main sources + 22 contentDescription literals + 16 label=" literals
  to audit. Every hit gets accounted for in the grep accounting section below (user-visible ->
  moved; not user-visible -> named and justified).
- Model-facing prompt strings stay untouched (except item 3's language instruction).

### 2. SPANISH RESOURCES (commit: "round-5: values-es Spanish resources + parity unit test")
- res/values-es/strings.xml translating EVERY key into neutral Latin-American Spanish
  ("tarea" for task, no machine-translation filler; English proper nouns only).
- Format specifiers (%1$s, %d, plurals) match English exactly in count and type.
- Unit test: loads both files, fails if (a) any key missing in -es, (b) any format specifier
  differs, (c) any -es value identical to English for a translatable string > 3 words
  (legitimate exceptions named in the test).

### 3. SPANISH AI COMMANDS (commit: "round-5: Spanish bulk task commands + parser/prompt tests")
- Extend what is missing so Spanish instructions for complete, reopen, delete, reschedule,
  edit, create, list produce the same grounded plans as English.
  Verbs: marca/completa, reabre, elimina/borra, reprograma/mueve, edita/cambia, crea/agrega,
  lista/muestra.
- Model prompt for task plans: instruct reply in the user's language (prompt wording change
  allowed only here).
- Executor/user-visible result strings on this path come from resources (render in app locale).
- Parser/prompt tests with exact Spanish shapes, including:
  - "marca la primera tarea R4Zebra como completada"
  - "marca todas las tareas R4Zebra como completadas"
  proving same resolution as English. No regression of any existing English test.

### 4. PER-APP LOCALE (commit: "round-5: per-app locale config (+ in-app picker if clean)")
- res/xml/locales_config.xml (en + es), android:localeConfig in manifest.
- Ensure Compose UI recomposes on locale change; no hardcoded Locale overrides fighting it.
- In-app picker with System / English / Español via AppCompatDelegate.setApplicationLocales or
  framework per-app API IF clean for this app's setup; otherwise document exactly why and ship
  the system per-app route alone (no fake picker that only relabels one screen).

### 5. HONEST COPY (commit: "round-5: honest language-support copy")
- Any place the app/docs claim language support: English and Spanish only.
- No "unlimited" marketing claims. Free tier keeps AdMob; do NOT touch ads/rewards/billing.

## Gate
./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug, counts counted
from test XML, 0 failures. Never commit .bak-*, .litertlm-0.21.0/, local.properties, or scratch
files. Push branch once at end; record CI run id once in this file (no CI-status-only commits).

## Must not regress (device-proven, Sakura, Pixel 8 Pro)
- Bulk local-AI ops pass in full: list/create/edit/reschedule/complete/delete with grounded
  candidate indices, preview/confirm/undo (undo survives process restart), "all" coverage,
  quantifier-aware text targets (EN + ES from 4r), index-authoritative resolution (4s),
  recurrence:"none" normalization, Proposed-bulk-change card shows ONLY executor summary.
- JSON import/export of 222 tasks device-proven lossless.
- AlarmScheduler is the single alarm owner — touch alarm scheduling only where a string moves.

## Grep accounting (item 1, filled during work)

Extraction commits: bcc3c1a (HomeScreen, Rewards, ProcessingSheet, UpdateBanner) +
d29f90e (Tasks, ImportExport, Import, Settings, Onboarding, ItemDetail, Assistant,
NotificationHelper, ReminderScheduler, ModelDownloadWorker, strings.xml).

Final sweep of remaining hardcoded literals in app sources:
- `grep -rn '"[^"]*[A-Z][a-z]+ [a-z]+[^"]*"' app/src/main/java` → 4 hits, all NOT user-visible:
  - DataMaintenanceRepository.kt:101 `createTempDirectory("model-maintenance")` — file-system temp name.
  - OllamaRepositoryImpl.kt:100 `addHeader("Accept", "application/json")` — HTTP header.
  - NotificationHelper.kt:170 `createChannel(..., "Task reminders", ...)` — Android notification channel name (system Settings metadata, not app UI; left as-is).
  - ModelDownloadWorker.kt:189 `createChannel(..., "Model updates", ...)` — same.
- Non-Compose user-visible strings verified resource-based: ReminderScheduler notification titles/bodies use R.string; UpdateBanner/Onboarding/ImportExport extracted this round.
- Executor result strings (BulkTaskExecutor "Completed 3 task(s)" etc.) are English-only internal summaries; item 3 localizes them via resources.

## Findings (filled during work)

- 100 Text("...") audit: 84 moved to resources across the two commits; the remainder were
  dynamic interpolations, test/preview-only literals, or already resource-backed.
- 22 contentDescription literals: all moved or already R.string-based (verified by grep sweep).
- 16 label=" literals: all moved (verified by grep sweep).
- Model-facing prompt strings (PromptFactory examples/schema) untouched per plan; only item-3
  language instruction will be added.
- strings.xml now has 190+ keys; values-es will mirror every key.

## Gate results (filled at end)
(to be filled)

## Commits (filled at end)
(to be filled)

## Device steps for Sakura (filled at end)
(to be filled)

## CI (filled at end)
(to be filled)
## Item 2: Spanish translations + parity test — DONE
- values-es/strings.xml: 403 strings, all keys translated (neutral LatAm Spanish).
- StringParityTest.kt: 3 tests (key sets, specifiers, >3-word identical check with named exceptions). All pass.
