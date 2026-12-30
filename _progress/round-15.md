# Pocket Assistant Round 15 — Build AAB workflow for Play internal testing

**Date:** Dec 26, 2026  
**Branch:** laura/offline-ai-tasks  
**Head before round:** c1d3a51  
**Toolchain:** export PATH=/opt/homebrew/bin:$PATH; JAVA_HOME=/opt/homebrew/opt/openjdk@17; ANDROID_HOME=/opt/homebrew/share/android-commandlinetools

---

## Round 15 Task List

- [x] Write progress file with plan and commit it FIRST
- [x] Read publish-google-play.yml build steps (keystore decode, version compute, gradle.properties signing setup)
- [x] Read app/build.gradle.kts signingConfigs block (verify how keystore.properties is wired)
- [x] Create .github/workflows/build-aab.yml (workflow_dispatch only, no publish, no Play contact)
- [x] Verify YAML parses with python3 -c 'import yaml; yaml.safe_load(...)' — **OK**
- [x] Verify workflow contains no 'upload-google-play' or 'production' string — **Verified clean**
- [x] State exactly how signing is wired in progress file (which properties/env the release signingConfig reads)
- [ ] Commit workflow and push
- [ ] Report follow-up for Sakura (dispatch build-aab, download artifact, upload to Internal testing track)

---

## Why This Round Exists

Play Console will not let us create the billing products (ad_free_monthly / premium_lifetime) until an artifact containing the BILLING permission is uploaded to the app. Charles approved uploading a signed AAB to the INTERNAL testing track only. The existing .github/workflows/publish-google-play.yml builds a signed AAB from the KEYSTORE_BASE64 secret but then publishes to PRODUCTION with status completed — it must NOT be run. We need the same signed build without the publish step.

---

## What Will Be Copied From publish-google-play.yml

Steps to mirror exactly (build half only):
1. Checkout (actions/checkout@v4)
2. Set up JDK 17 (actions/setup-java@v4, temurin)
3. Setup Gradle (gradle/actions/setup-gradle@v4)
4. Grant execute permission for gradlew (chmod +x)
5. Decode release keystore (echo "$KEYSTORE_BASE64" | base64 -d > app/upload-keystore.jks)
6. Compute version (VERSION_CODE="$(date -u +'%y%j%H%M')", VERSION_NAME="1.0.0.$(date -u +'%Y%m%d.%H%M')", write to $GITHUB_ENV and $GITHUB_OUTPUT)
7. Run unit tests (./gradlew testDebugUnitTest)
8. Build release AAB (cat > keystore.properties <<EOF ... EOF, ./gradlew bundleRelease)
9. Upload AAB artifact (actions/upload-artifact@v4, name: release-aab, path: app/build/outputs/bundle/release/app-release.aab)
10. Clean up secrets (rm -f app/upload-keystore.jks keystore.properties, if: always())

**NOT copied:**
- Confirmation check (no inputs needed for workflow_dispatch-only build)
- Generate release notes (only for publish)
- Verify service account key (only for publish)
- Publish to Google Play (no Play contact allowed)

---

## Signing Configuration (verified from app/build.gradle.kts)

**Release signing reads from:**
- `keystore.properties` at repo root (loaded via `rootProject.file("keystore.properties")`)
- Properties: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`
- `storeFile` is resolved relative to the `:app` module directory (line 113-114)

**Publish workflow creates keystore.properties with:**
```
storeFile=upload-keystore.jks
storePassword=${KEYSTORE_PASSWORD}
keyAlias=${KEY_ALIAS}
keyPassword=${KEY_PASSWORD}
```

**Secrets used:**
- `KEYSTORE_BASE64` → decoded to `app/upload-keystore.jks`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

**Signing is wired in build.gradle.kts lines 29-33, 109-120:**
```kotlin
val keystoreProps = Properties()
val keystoreFile = rootProject.file("keystore.properties")
if (keystoreFile.exists()) {
    keystoreFile.inputStream().use { keystoreProps.load(it) }
}

// ...

signingConfigs {
    if (!keystoreProps.isEmpty) {
        create("release") {
            val storeFilePath = keystoreProps.getProperty("storeFile")
            storeFile = file(storeFilePath)
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }
}
```

**Conclusion:** The publish workflow's signing approach can be mirrored exactly. No new secret names are required. The same `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` secrets are used.

---

## Verification Before Push

- [x] YAML parses: `python3 -c 'import yaml; yaml.safe_load(open(".github/workflows/build-aab.yml"))'` — **Result: OK**
- [x] Workflow contains no 'upload-google-play' string: `grep -i 'upload-google-play' .github/workflows/build-aab.yml` — **Result: No upload-google-play found**
- [x] Workflow contains no 'production' string: `grep -i 'production' .github/workflows/build-aab.yml` — **Result: No production found**

**Full local gate NOT needed this round:** No app code changed. Only CI plumbing added.

---

## Follow-Up for Sakura (after push)

1. Go to GitHub Actions tab in the repo
2. Find "Build AAB" workflow (will appear in left sidebar)
3. Click "Run workflow" button
4. Select branch `laura/offline-ai-tasks`
5. Wait for build to complete (~15-20 min)
6. Download the `release-aab` artifact from the workflow run
7. Upload the .aab file to Play Console > Internal testing track
8. Once uploaded, create billing products (ad_free_monthly, premium_lifetime)

---

## Progress Log

- **Dec 26, 2026 ~10:00:** Read docs/BRIEF-laura.md and _progress/round-14.md. Read publish-google-play.yml and app/build.gradle.kts. Plan created.
- **Dec 26, 2026 ~10:05:** Progress file committed (7284b1f). Created .github/workflows/build-aab.yml. Verified YAML parses OK, verified no 'upload-google-play' or 'production' strings. Committing and pushing now.
