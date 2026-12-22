# Round 4j — make LiteRT-LM 0.21.0 actually load on device (missing libLiteRt.so)

Branch: laura/offline-ai-tasks (base 072c8e6). Started 2026-12-21.
Rules: no merge, no Play/Console/email, AdMob stays, English only, one push, CI max twice, no CI-status-only commits, do not delete any test, no bridge/self-test/gate/selector/apply-path changes — dependency + gate-script only.

## Device evidence (Sakura, evidence/r4i-device-2026-12-21.md, build 072c8e6)
- All 4 self-test routes failed instantly at Engine.initialize:
  NoClassDefFoundError: com.google.ai.edge.litertlm.LiteRtLmJni, caused by
  UnsatisfiedLinkError: Failed to load native library litertlm_jni (tried system path,
  com/google/ai/edge/litertlm/jni/liblitertlm_jni.so, .../jni/linux-aarch64/liblitertlm_jni.so).
- readelf -d on APK's lib/arm64-v8a/liblitertlm_jni.so (10,005,600 B, present):
  NEEDED libLiteRt.so (+ system libs). NO libLiteRt.so anywhere in the APK.
- Cause: app/build.gradle.kts excludes group "com.google.ai.edge.litert" (litert-api/litert-gpu/
  litert-ynnpack 2.5.0 ship libLiteRt.so). Exclusion rationale (lifecycle 2.10/compose 1.9 need
  AGP 8.6+) is STALE — round 4i already upgraded to AGP 8.13.2 / Gradle 8.14.5.
- scripts/check-apk-so.sh passed because it only checks presence/sizes of liblitertlm_jni.so,
  never the .so's NEEDED deps vs the APK's lib/ contents.

## Plan
1. Remove the com.google.ai.edge.litert exclusion (and any other exclusion keeping a native-bearing
   litert artifact out); resolve any real conflict with explicit constraints, not re-exclusion.
   Keep coroutines/kotlin-reflect exclusions only if build proves they are needed; document either way.
2. Fix scripts/check-apk-so.sh: for EVERY .so in APK lib/arm64-v8a/, read DT_NEEDED (readelf) and
   assert each non-system lib is itself present in lib/arm64-v8a/. Allowlist: libdl, libm, libc,
   liblog, libandroid, libEGL, libGLESv2, libGLESv3, libz, libstdc++. Record NEGATIVE control on the
   072c8e6 APK first, then POSITIVE after the fix.
3. Full gate: ./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug
   assembleDebugAndroidTest; XML counts, 0 failures, lint 0 errors; list final APK arm64 .so set.
4. Commit after each fix group; ONE push at the end; CI checked at most twice.

## Step log
- 2026-12-21: Repo verified at 072c8e6, clean except the known untracked .bak-20261221* and
  .litertlm-0.21.0/. Backed up app/build.gradle.kts -> .bak-20261221-round4j and
  scripts/check-apk-so.sh -> .bak-20261221-round4j (both stay untracked).
- 2026-12-21: readelf is NOT installed on this machine; verified `objdump -p` (LLVM objdump,
  /usr/bin/objdump on macOS) prints the same DT_NEEDED "Dynamic Section" entries. Sakura's
  readelf output reproduced exactly: APK's liblitertlm_jni.so NEEDED = libLiteRt.so, libGLESv3,
  libEGL, libGLESv2, libdl, libm, libandroid, liblog, libc. Gate script will use objdump -p with
  a readelf -d fallback (CI ubuntu runners have binutils readelf).
- 2026-12-21: Gradle-cache AAR inventory confirms which artifact ships what (arm64):
  * com.google.ai.edge.litert:litert-ynnpack:2.5.0 -> jni/<abi>/libLiteRt.so (8,660,792 B arm64)
  * com.google.ai.edge.litert:litert-gpu:2.5.0 -> jni/<abi>/libLiteRtClGlAccelerator.so (4,218,336 B arm64)
  * com.google.ai.edge.litert:litert-api:2.5.0 -> jni/<abi>/liblitert_jni.so (237,240 B arm64)
  All three are pulled transitively by litertlm-android:0.21.0 and were kept out by the
  `exclude(group = "com.google.ai.edge.litert")` line. Their own NEEDED entries are all system
  libs (verified via objdump -p on each AAR's .so), so no new cross-lib deps appear.
- 2026-12-21: NEGATIVE CONTROL recorded (old script, 072c8e6 APK, which lacks libLiteRt.so):
    $ bash scripts/check-apk-so.sh app/build/outputs/apk/debug/app-debug.apk
    OK: lib/arm64-v8a/liblitertlm_jni.so = 10005600 bytes (expected 10005600)
    OK: lib/x86_64/liblitertlm_jni.so = 11172000 bytes (expected 11172000)
    PASS: APK .so check OK (litertlm 0.21.0 native libs, correct sizes)
    exit code: 0   <-- old gate PASSED a broken APK
  And the defect itself, independent of the script:
    $ unzip -l app-debug.apk | grep -c libLiteRt.so   -> 0 (NOT PRESENT)
    $ objdump -p <APK>/liblitertlm_jni.so | grep NEEDED
      NEEDED libLiteRt.so ... (all others system libs)  <-- unsatisfiable at runtime