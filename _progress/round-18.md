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

## Fix (to be implemented)
1. Extend explicit ThinkingConfig(false,0) to ALL thinking-capable profiles in
   both buildConversationConfig (legacy) and buildOfficialConversationConfig
   (routes A/B) — clear bit 10 when passing an explicit value.
2. Switch qwen3_0_6b catalog URL to the upstream-recommended
   `Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm` (328 MiB) and/or pin HF revisions
   in URLs so future upstream republishing cannot silently break installs.
3. Investigate Qwen 2.5 1.5B parse failure specifically (same republish class).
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
