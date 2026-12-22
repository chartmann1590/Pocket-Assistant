# Round 4k — prompt-budget fix for bulk AI at 228-task scale

Date: 2026-12-22 | Agent: Coder (OpenCode) | Branch: laura/offline-ai-tasks @ c6a198d

## Problem

Sakura's Pixel 8 Pro test (Dec 22 2026): at 228 tasks the bulk prompt is
7141 chars (~2400 tokens) and the 1.5B model emits 1227 chars of digit soup
in 97 s. Parser correctly rejects non-JSON output; DB untouched.

Root cause: `PromptFactory.taskPlan()` enumerates ALL candidate tasks (T1..Tn)
into the prompt. At 228 tasks that blows the model's effective capacity even
though the 4096-token context window technically fits. The model drowns in the
candidate list instead of following the schema.

## Fix (this round)

1. **Token estimation**: add `estimateTokens(text)` using chars/3 heuristic.
2. **Budget enforcement**: before calling the LLM, check if prompt + output
   reserve (512 tokens) + 10% safety margin fits in context window. Refuse
   with clear error if over budget.
3. **Selector-first prompts**: when candidates exceed a threshold (e.g., 20),
   omit the T1..Tn list and rely on selector-only instructions + examples.
   Model responds with selectors, not indices.
4. **Index-based plans**: only include candidate list when it fits the budget.
5. **List operations**: answer from app-side selector evaluation, not model
   prose — already the case in `TaskListAnswerPlanner`, but ensure the bulk
   plan path never asks the model to "list" tasks.

## Files changed

- `app/src/main/java/com/charles/pocketassistant/ai/prompt/PromptFactory.kt`
  - Add `estimateTokens()` helper.
  - Add `maxPromptTokens(contextWindow)` to compute usable prompt size.
  - In `taskPlan()`, conditionally include candidate list based on budget.
  - Add selector-only examples when list is omitted.
- `app/src/main/java/com/charles/pocketassistant/ai/local/LocalLlmEngine.kt`
  - In `answerTaskPlan()`, fetch context window from `LiteRtLmBridge`,
    estimate prompt tokens, refuse if over budget.
- `app/src/test/java/com/charles/pocketassistant/ai/prompt/PromptFactoryTest.kt`
  - Test budget calculation at 228-task scale.
  - Test selector-first behavior when list omitted.
  - Test that list is included when it fits.
- `app/src/test/java/com/charles/pocketassistant/ai/local/LocalLlmEngineTest.kt`
  - Test refusal when prompt over budget.

## Tests to run

1. `./gradlew test` — full unit tests (JDK 17).
2. `./gradlew connectedAndroidTest` — instrumented tests if device available.
3. Manual: deploy to Pixel 8 Pro, run bulk plan at 228 tasks, verify model
   responds with valid JSON, not digit soup.

## Device test steps

1. Install debug APK on Pixel 8 Pro.
2. Seed DB to 228 tasks (or use existing).
3. Open bulk AI, enter a selector-based plan (e.g., "mark all recurring tasks
   due this week as done").
4. Verify model response is valid JSON, not garbage.
5. Verify DB updated correctly (tasks marked done).
6. Repeat with an index-based plan (e.g., "mark T1, T5, T7 done").
7. Verify refusal when prompt would be over budget.

## Status

- [x] Code changes complete (commit 0d84a81)
- [x] Unit tests pass (218 debug tests + bridge contract tests)
- [x] Committed
- [ ] Device test verified (pending Sakura's Pixel 8 Pro)