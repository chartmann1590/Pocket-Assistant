# Round 4h: Diagnostic Matrix Implementation

**Branch:** laura/offline-ai-tasks
**Head:** 1d2153e (pushed)

## Objective
Fix Pocket Assistant LLM engine: all self-test prompts return identical Chinese greeting.
Build diagnostic matrix (Routes A-D) to convict exact cause.

## Key Facts
- OFFICIAL_CONVERSATION_CONFIG_MASK = 0xF6 (corrected from 0xF2)
- Root cause hypothesis: 0.13.1 runtime + 0.18-era model → template mis-parse
- CPU eviction defect: cache key ignores backend
- Backend reporting dishonest: reports requested, not currentBackend()

## Implementation Log

### 2026-12-21 18:02 UTC — Starting implementation
- Research complete (see _progress/round-4h.md)
- Bytecode verified: javap + live JVM probes
- Backups created: LiteRtLmBridge.java.bak-20261221b, LocalLlmEngine.kt.bak-20261221b
- Next: Implement needsReload() + resetEngine() in LiteRtLmBridge.java