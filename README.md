# Pocket Assistant

[![Build and release](https://github.com/chartmann1590/Pocket-Assistant/actions/workflows/build-and-release.yml/badge.svg)](https://github.com/chartmann1590/Pocket-Assistant/actions/workflows/build-and-release.yml)
[![Tests](https://github.com/chartmann1590/Pocket-Assistant/actions/workflows/tests.yml/badge.svg)](https://github.com/chartmann1590/Pocket-Assistant/actions/workflows/tests.yml)

**Local-first AI organizer for Android** — turn screenshots, photos, PDFs, and shared text into summaries, tasks, and reminders. OCR and on-device LLM inference stay on your phone unless you configure an [Ollama](https://ollama.ai) server. No vendor-hosted backend for core features.

<a href="https://play.google.com/store/apps/details?id=com.charles.pocketassistant"><img alt="Get it on Google Play" src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" height="80"></a>

**[Google Play](https://play.google.com/store/apps/details?id=com.charles.pocketassistant)** | **[Project site](https://chartmann1590.github.io/Pocket-Assistant/)** — download the latest CI-built debug APK or install from the Play Store.  
After the first workflow run, enable **Settings → Pages → Build and deployment → GitHub Actions** if the site is not live yet.

<p align="center">
  <a href="play-store/demo-video/foreground_service_demo.mp4">
    <img src="play-store/demo-video/frames/frame_001.png" alt="Pocket Assistant demo video" width="600">
  </a>
  <br>
  <em>Watch the sanitized local demo</em>
</p>

<p align="center">
  <img src="play-store/captioned/00-main-home-screen.png" alt="Main home screen" width="230">&nbsp;&nbsp;
  <img src="play-store/captioned/07-model-picker-overview.png" alt="Model picker overview" width="230">&nbsp;&nbsp;
  <img src="play-store/captioned/01-reminders-from-chat.png" alt="Turn chat into reminders" width="230">&nbsp;&nbsp;
  <img src="play-store/captioned/02-assistant-and-saved-items.png" alt="Assistant and saved items" width="230">
</p>

## Features

- **Smart OCR** — ML Kit text recognition for images; PDF extraction (up to 5 pages)
- **On-device LLM** — downloadable LiteRT-LM models (Qwen3 0.6B, Qwen2.5 1.5B, Gemma 4 E2B/E4B, Gemma 3n); no internet needed after install
- **Neural semantic search** — MediaPipe Universal Sentence Encoder for natural language queries
- **RAG assistant** — ask questions about your saved items; semantic search finds context, LLM generates answers
- **Auto-extraction** — AI categorizes items as Bills, Messages, Appointments, or Notes and pulls out dates, amounts, and contacts
- **Tasks & reminders** — extracted tasks with due dates and local reminder scheduling; bulk edits (reschedule, complete, delete) with preview + undo
- **Import/export** — lossless native JSON for tasks (exact times, recurrence, notes), plus ICS and CSV with clear in-app limits
- **Spanish UI** — full interface and AI task commands in Spanish; switch in device or app settings
- **Optional Ollama** — connect to a self-hosted Ollama server for more powerful models; AUTO mode tries remote first, falls back to local
- **In-app update checker** — checks GitHub Releases on launch and shows a download banner when a newer APK is available; manual "Check now" in Settings
- **Privacy by design** — no cloud backend, no telemetry; everything runs offline

<p align="center">
  <img src="play-store/captioned/03-instant-answers.png" alt="Instant answers" width="230">&nbsp;&nbsp;
  <img src="play-store/captioned/04-review-before-save.png" alt="Review before save" width="230">&nbsp;&nbsp;
  <img src="play-store/captioned/05-ask-in-your-words.png" alt="Ask in your own words" width="230">&nbsp;&nbsp;
  <img src="play-store/captioned/06-chat-history-context.png" alt="Chat history context" width="230">
</p>

## Requirements

- **Android Studio** (recent stable) or Android SDK command-line tools
- **JDK 17** (matches `compileOptions` / `jvmTarget`)
- **Android SDK** with **API 35** for compile/target
- **minSdk 26** for running on devices

Machine-specific SDK paths belong in `local.properties`. Do not commit secrets or tokens; use in-app settings for Ollama URLs and optional API tokens.

## Build and Run

| Action | Unix / macOS | Windows |
|--------|-------------|---------|
| Debug APK | `./gradlew assembleDebug` | `.\gradlew.bat assembleDebug` |
| Install debug | `./gradlew installDebug` | `.\gradlew.bat installDebug` |
| Unit tests | `./gradlew testDebugUnitTest` | `.\gradlew.bat testDebugUnitTest` |
| Instrumented tests | `./gradlew connectedDebugAndroidTest` | `.\gradlew.bat connectedDebugAndroidTest` |
| Lint | `./gradlew lintDebug` | `.\gradlew.bat lintDebug` |

Or open in Android Studio, sync Gradle, and use **Run**.

## Testing

### On GitHub Actions

The [**Tests**](https://github.com/chartmann1590/Pocket-Assistant/actions/workflows/tests.yml) workflow runs on every push and pull request:

1. **JVM unit tests** — `testDebugUnitTest` (parsers, routing, `ModelConfig`, etc.).
2. **Instrumentation tests** — `connectedDebugAndroidTest` on an API 34 emulator (Compose UI, Hilt, navigation). This runs after unit tests pass.

The **Build and release** workflow still runs unit tests before building the APK so releases stay gated.

### On your machine (unit tests)

```bash
./gradlew testDebugUnitTest
```

Windows: `.\gradlew.bat testDebugUnitTest`.

### On a physical phone or emulator (instrumentation)

1. Enable **Developer options** and **USB debugging** on the device (or start a local AVD in Android Studio).
2. Connect via USB (or TCP/IP `adb connect …`) and confirm the device is visible:

   ```bash
   adb devices
   ```

3. From the repo root, install the debug app and run all Android tests on that device:

   ```bash
   ./gradlew installDebug connectedDebugAndroidTest
   ```

   Windows: `.\gradlew.bat installDebug connectedDebugAndroidTest`.

`GemmaLocalModelEngineTest` uses JUnit `assumeTrue` and **skips** unless a local `.litertlm` model is already installed; other UI tests do not require a downloaded model.

## Ads & Building from Source

This app includes **Google AdMob** ads when published. If you build from source, **ads are disabled by default**.

1. Copy `local.properties.template` to `local.properties`
2. Set `ADS_ENABLED=false` (default) to build ad-free, or `ADS_ENABLED=true` with your own AdMob IDs
3. Build normally with `./gradlew assembleDebug`

### Reward System

When ads are enabled, users can watch rewarded video ads for ad-free credits:

| Credits | Ad-Free Time |
|---------|-------------|
| 1 | 1 hour |
| 3 | 3 hours |
| 6 | 6 hours |

Credits never expire. Ad-free time stacks.

## Project Layout

Single Gradle module `:app` (Kotlin DSL). Main code under `app/src/main/java/com/charles/pocketassistant/`:

| Area | Role |
|------|------|
| `ui/` | Compose screens, ViewModels, navigation |
| `data/` | Room, repositories, DataStore, Retrofit |
| `ai/` | Routing, local engine, Ollama client, prompts, JSON parsing, RAG |
| `ads/` | AdMob integration (banner, interstitial, rewarded) |
| `ml/` | ML Kit engines, neural embeddings, semantic search |
| `ocr/` | ML Kit + PDF rendering |
| `worker/` | Model download worker |
| `di/` | Hilt modules |
| `domain/` | Shared domain models |
| `util/` | Reminders, date parsing, helpers |

## Local Models

Model IDs, sizes, and Hugging Face settings are in `ModelConfig.kt`.

| Model | Size | Notes |
|-------|------|-------|
| Qwen3 0.6B | ~586 MB | Lightweight, fast |
| Qwen2.5 1.5B Instruct | ~1.6 GB | Good balance |
| Gemma 4 E2B IT | ~2.4 GB | Gemma 4, phone-friendly; no HF token |
| Gemma 4 E4B IT | ~3.5 GB | Larger Gemma 4; no HF token |
| Gemma 3n E2B | ~3.5 GB | Legacy gated repo; requires HF token |

## Ollama

1. Set the **base URL** in settings (e.g. `http://192.168.1.50:11434/`)
2. Optionally set an **API token** for authenticated proxies
3. Pick a **model name** from your Ollama instance
4. Use the in-app connection test before switching to OLLAMA or AUTO mode

Routing: LOCAL = on-device only, OLLAMA = remote only, AUTO = try remote first, fall back to local.

## Permissions

- `INTERNET` — model downloads, optional Ollama, ads
- `ACCESS_NETWORK_STATE` — network-aware downloads
- `POST_NOTIFICATIONS` — reminders on Android 13+
- Foreground service for reliable model downloads

## License

This project is licensed under the [MIT License](LICENSE).
