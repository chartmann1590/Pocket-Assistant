# Round 18: Fix bulk local AI commands (Qwen3 0.6B / Qwen 2.5 1.5B broken)

## Objective
Bulk local AI commands are broken with current downloadable model files:
- Qwen3 0.6B outputs garbled text (literal `` token, mangled names, schema echo).
- Qwen 2.5 1.5B fails to parse ("Could not read the model's plan").

Diagnose root cause via diff since the Dec 22 working state, fix, add unit tests,
extend Settings self-test with a bulk-plan check, run full suite, commit, push.

## Root cause (established, evidence-backed)
**Upstream Hugging Face republishing — not our code.**

- Bridge (LiteRtLmBridge.java) unchanged since f7b1d06 (Dec 21, 0.21.0 bump).
- ModelConfig.kt URLs unchanged. LocalLlmEngine.kt/PromptFactory.kt unchanged
  except localization + round-17 changes.
- The Dec 22 working state downloaded the PRE-republish Qwen3-0.6B.litertlm and
  Qwen2.5-1.5B-Instruct files. `litert-community` re-published both in Oct 2026:
  - Qwen3-0.6B: commit a6e678a1 (2026-10-12) LlmMetadata update for litert-lm
    0.18.0 — now carries the official qwen3 config with a thinking channel
    (`<think>`/`</think>`, supports_thinking) + Jinja template; commit e6687177
    (2026-10-13) replaced the tokenizer section.
  - Qwen2.5-1.5B-Instruct: commit 5e6e7a58 (2026-10-11) LlmMetadata update.
- The app pins runtime 0.21.0. Per LiteRT-LM known issues: bundles without
  channels make ThinkingConfig a silent no-op (reasoning streams into content),
  and the official-config routes (A/B, mask 0x7FF6) leave thinkingConfig
  DEFAULTED — the republished files' thinking channel leaks into reply text.
- Device evidence (Dec 26): Qwen3 0.6B bulk output contains literal `` token
  and schema echo; Qwen 2.5 1.5B output cannot be parsed. Prompt FITS (7121
  chars, est 2551 tokens, max 3175, 3 candidates, includeCandidates=true).
  No quota wording; task DB untouched.

## Fix (implemented)
1. **LiteRtLmBridge.java**: buildOfficialConversationConfig now accepts profileId
   parameter and adds explicit ThinkingConfig(false,0) for all thinking-capable
   profiles (qwen3, qwen25 families) with bit 10 CLEAR (THINKING_CONFIG_BIT=1024).
   New isThinkingCapableProfile() seam method for test coverage.
2. **ModelConfig.kt**: Pinned HF revisions in URLs (a6e678a for qwen3, 8768ea4 for
   qwen25) so future upstream republishing cannot silently break installs.
3. **LocalLlmEngine.kt**: Extended selfTest() with fourth prompt (id="bulkplan")
   using PromptFactory.taskPlan and sanityCheckBulkPlan() to validate bulk-plan
   parsing with 3 synthetic candidates. sanityCheckBulkPlan verifies result is
   Valid with non-empty ops and all indices in range T1..T3.

## Tests (all passing)
- LiteRtLmBridgeContractTest: updated for 2-param seam; new tests pin official-
  config ThinkingConfig behavior for qwen3/qwen25/gemma and isThinkingCapableProfile.
- SelfTestSanityTest: 7 new tests for sanityCheckBulkPlan (valid plan, bare op,
  greeting rejection, empty ops, out-of-range index, schema echo, non-JSON,
  candidate list validation).
- Full suite: **454 tests pass** (0 failures, 0 errors) on JDK 17.
- Bridge contract: **26 tests pass** (0 failures, 0 errors) on JDK 21.

## Verification
- Unit suite: `./gradlew :app:testDebugUnitTest` — BUILD SUCCESSFUL, 454 tests.
- Bridge contract: `./gradlew :app:testDebugBridgeContract` — BUILD SUCCESSFUL, 26 tests.
- Git commit: 55da4d9 (Dec 26 2026), pushed to laura/offline-ai-tasks.

## Files changed
- app/src/main/java/com/charles/pocketassistant/ai/local/LiteRtLmBridge.java
- app/src/main/java/com/charles/pocketassistant/ai/local/LocalLlmEngine.kt
- app/src/main/java/com/charles/pocketassistant/ai/local/ModelConfig.kt
- app/src/test/java/com/charles/pocketassistant/ai/local/LiteRtLmBridgeContractTest.java
- app/src/test/java/com/charles/pocketassistant/ai/local/SelfTestSanityTest.java
- _progress/round-18.md
4. Unit tests pinning the config contract.
5. Extend LocalLlmEngine.selfTest() with a bulk-plan generation check (3
   synthetic candidates, PASS/FAIL, logcat tag LocalLlmSelfTest).
6. Full suite, progress file, commit source-only, push.

## Status
- **In Progress**: verification of 0.21.0 ThinkingConfig API
- **Blocked**: (none)

## 2026-12-26 — session start
- Verified repo state: branch laura/offline-ai-tasks at f8e01c8; only untracked
  junk (.bak files, .litertlm-0.21.0/, _backups/, _progress scratch).
- Re-read bridge config paths, ModelConfig catalog, LocalLlmEngine selfTest,
  LiteRtLmBridgeContractTest. Next: javap ThinkingConfig in 0.21.0 AAR.
