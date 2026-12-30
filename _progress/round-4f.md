# Round 4f progress — branch laura/offline-ai-tasks (base 6097407)

Continuation of round 4e (died when the OpenCode server reset/flapped at
~08:11 EST; 4e's uncommitted work is intact in the tree). Full scope, root
cause, prove-it order, paperwork, and done criteria: /tmp/brief-r4e.txt
(still authoritative) + docs/BRIEF-laura.md + _progress/round-4d.md.

Rules: English only, text-only. Branch only. AdMob stays. NO CI-status
commits; push ONCE, CI checked at most twice, reported in the final message.
Do not delete tests. Do NOT discard/reset/stash the tree.

## What 4e measured before it died (do not rediscover)

- Isolated BulkTaskOpsTest: 17s, 23 tests, 0 fail (Robolectric on 17 — OK).
- SelfTestSanityTest + BulkTaskGateTest: 8s.
- Full testDebugUnitTest at 07:43 EST: XML for all 21 classes, everything
  green except LiteRtLmBridgeContractTest (8 tests, 5 failures — exactly the
  JDK-17-can't-load-major-65 problem the split exists for).
- Then infra: OpenCode server reset 07:42, flapped (new serve PIDs ~08:05/
  08:08/08:12); its `./gradlew :app:tasks` at 07:49 hung in daemon 39107
  (silent after 07:50:26) and held the ~/.gradle/caches/8.5/kotlin-dsl lock;
  07:59 retry failed after 2m49s on that lock. Sakura killed that orphan
  client+daemon at 08:13 and verified gone — lock is clear.
- Mini is under real memory pressure (~17 GB wired of 24 GB): Gradle runs
  will be SLOW. Bound every run (~10 min = hung, not slow). Prefer
  --no-daemon or one daemon. Never mistake slow for the old Robolectric hang.
- Other projects' daemons (gadget-updater Kotlin daemon, a 8.5/8.9 Gradle
  daemon) are NOT mine to kill.

## Task list

- [x] 0. Read brief-r4e, BRIEF-laura, round-4d, git status/diff; confirm tree
- [x] 1. Create _progress/round-4f.md; back up files before editing
- [ ] 2. Fix defect 1: bridge-JDK candidates (add openjdk@27, prefer 21,
  hard-fail config when no JDK >=21 — not a warning)
- [ ] 3. Fix defect 2: derive bridge task from real testDebugUnitTest task
  (testClassesDirs/classpath/compile deps), not sourceSets("test")
- [ ] 4. Fix defect 3: CI tests.yml — 21 first, 17 last (17 default); verify
  JAVA_HOME_21_X64 is the real setup-java variable name
- [ ] 5. Verify Gradle config parses (task list shows testDebugBridgeContract)
- [ ] 6. Run 1: BulkTaskOpsTest on 17 (bounded, XML evidence)
- [ ] 7. Run 2: testDebugBridgeContract on >=21 with JDK named (8 tests run)
- [ ] 8. Run 3: full gate testDebugUnitTest testDebugBridgeContract lintDebug
  assembleDebug assembleDebugAndroidTest
- [ ] 9. scripts/check-apk-so.sh against built APK
- [ ] 10. XML counts across both tasks (~214 expected, 21 classes)
- [ ] 11. Diff sanity check (deletions kept, no test gone, no secrets staged)
- [ ] 12. Update _progress/round-4d.md honestly (device script + not-done list intact)
- [ ] 13. Small logical commits, ONE push
- [ ] 14. CI check (max 2), report in final message

## Log

### 2026-12-21 08:30 EST — start; tree verified

- git status: 10 modified/deleted + 4 untracked (3 test files, check-apk-so.sh,
  round-4d.md) — matches 4e's described state exactly.
- Mini JDKs confirmed: /opt/homebrew/opt has openjdk@17 and openjdk@27 ONLY
  (no 21) — confirms defect 1 is real on this machine.
- setup-java semantics verified from official docs: multi-version java-version
  installs each and exports JAVA_HOME_<major>_<ARCH> for EVERY version
  (JAVA_HOME_21_X64 is correct for x64 runners); the LAST version listed
  becomes the default JAVA_HOME/PATH. So 4e's CI (17 step then 21 step) left
  the daemon on 21 — defect 3 confirmed.
- kotlin-dsl lock clear (no lsof hits); no 8.5 daemon of mine running.

### 2026-12-21 08:40 EST — defects 1-3 fixed in the tree

Defect 1 (app/build.gradle.kts): added /opt/homebrew/opt/openjdk@27/... as a
candidate AFTER the 21s (21 preferred when present); "no JDK >=21 anywhere"
now registers testDebugBridgeContract with a doFirst that throws GradleException
with a readable message (names every candidate path, says how to fix), plus a
logger.error — no more warning+missing-task silent skip.

Defect 2 (app/build.gradle.kts): testDebugBridgeContract now copies
testClassesDirs/classpath from the REAL testDebugUnitTest task
(tasks.named("testDebugUnitTest", Test::class.java).get()) and dependsOn it,
instead of sourceSets.getByName("test") (plain-Java convention that misses the
debugUnitTest variant's mock android.jar / AAR classes jars / R / BuildConfig).
To be proven by XML: the 8 bridge tests executing on the newer JDK.

Defect 3 (.github/workflows/tests.yml): replaced the two setup-java steps
(17 then 21 — last call won, daemon ran on 21) with ONE multi-version step
(java-version: 21, 17) so 17 is the default (daemon + Robolectric) and 21
stays reachable via JAVA_HOME_21_X64; added a "Show which JDKs are installed"
step that prints JAVA_HOME, java -version, JAVA_HOME_21_X64 and the 21 java
-version so the log shows both JDKs.

## Next

Verify the config parses (gradlew tasks), then the prove-it order from the
brief: Robolectric class on 17, bridge class on >=21, full gate, .so check,
XML counts, paperwork, commits, ONE push.