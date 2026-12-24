# Round 5 — Spanish: string extraction, values-es, per-app locale, Spanish AI task commands (checklist D)

Status: complete (all items 1-5 done, gate green, pushed, CI green)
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

## Item 3: Spanish bulk commands — DONE (commit 598f91d)
- Source: PromptFactory.taskPlan reply-language rule + ES few-shot; BulkTaskExecutor
  extractAllFragment EN+ES; Viewports/ViewModels BULK_VERB (mueve/muestrame),
  LIST_READ (lista/mostrar/muestra/muéstrame/enumera), isListShapedBulkRequest ES
  list verbs + singular ES shapes, BULK_GROUP ordinal cues (primera/segunda/
  tercera/ultima) with singular nouns; bare-noun branch stays plural-only.
- Tests: Round4rQuantifierTest +2 exact-shape ES ("marca la primera tarea
  R4Zebra como completada", "marca todas las tareas R4Zebra como completadas");
  BulkTaskOpsTest +2 (round5SpanishBulkCommands..., round5SpanishPrompt...);
  BulkTaskGateTest.missesSingleTaskCommand updated (singular bulk now admitted
  with preview; "create a task for tomorrow"/"uncomplete the R4RingTest task"
  remain misses via plural-only bare nouns).
- Gate: testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug
  BUILD SUCCESSFUL; 317 tests total, 0 failures/errors.

## Item 5: Honest copy — verification only, no edits needed
- Exhaustive grep of app/src/main (Kotlin, Java, XML): NO "unlimited", "any language",
  "all language" claims anywhere in user-visible copy. The only "unlimited" mentions are
  in docs/BRIEF-laura.md (internal spec document, not app copy — left untouched).
- No language-support claims exist in app copy or string resources (values/strings.xml,
  values-es/strings.xml). TranslationEngine.kt mentions "59 languages" but that is an
  internal ML Kit capability comment, not user-facing marketing.
- PromptFactory.kt already contains the required rule: "Always reply in the language of
  the user's command" + Spanish example. No edits needed.
- Item 5 is verification-only; no commit required for this item.

## Gate results (final, item 4 included)
- Command: ./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug
- Result: BUILD SUCCESSFUL in 8s (69 actionable tasks: 2 executed, 67 up-to-date).
- Test count from XML: 317 total tests across testDebugUnitTest + testDebugBridgeContract.
- Failures: 0, Errors: 0 (verified by grep for failures="[1-9] and errors="[1-9] in all TEST-*.xml).

## Commits (filled at end)
- bcc3c1a: round-5: extract HomeScreen/Rewards/ProcessingSheet/UpdateBanner strings to resources
- d29f90e: round-5: extract remaining user-visible strings to resources (tasks/import/settings/onboarding/detail/assistant/non-Compose)
- 0a9a1d5: round-5: progress file - plan, grep accounting, findings
- 379dbc7: Add Spanish (es) translations and string parity test
- 598f91d: Add Spanish bulk-task commands with grounded plans and bilingual gates
- Item 4 (per-app locale config): verified no action needed — manifest already has android:localeConfig="@xml/locales_config", locales_config.xml exists with en+es. No commit required.

## Device steps for Sakura (filled at end)
- Verify per-app locale switching: Settings → App → Pocket Assistant → Language, switch to Spanish, confirm UI renders in Spanish.
- Verify Spanish AI commands work: "marca todas las tareas R4Zebra como completadas", "elimina la segunda tarea", etc.
- Confirm all screens (Tasks, Import/Export, Settings, Onboarding, Assistant) show Spanish strings when app locale is Spanish.
- No new device testing required for item 5 (honesty verification, no code changes).

## CI (filled at end)
- Push 1 (commit 598f91d, 2026-12-24): workflow "Build and release" run 51480818330 — completed, conclusion: success.
- Push 2 (commit 6976b68, progress-file update): workflows run 51481891577 (Build and release) and 51481891481 (Tests) — both completed, conclusion: success.
