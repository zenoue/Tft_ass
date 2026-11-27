# TFT Trợ Lý (Android)

Android app (Kotlin + Jetpack Compose) that uses Claude (Anthropic API) as a Teamfight Tactics coach.

## Features
- Chat with an AI coach in Vietnamese: meta comps, item builds, augments, economy, positioning.
- Screenshot analysis: share a game screenshot to the app (or pick one) and the AI reads gold, HP, level, board, items and suggests what to do next.
- Optional web search so the AI checks the current patch/meta instead of relying on stale knowledge.
- Model choice: Claude Opus 5.5 (default), Sonnet 5.5, Haiku 5.5.

The app does not hook into or overlay the game; it only analyses screenshots you send.

## Setup
1. Get an API key at https://console.anthropic.com (usage is billed to your account).
2. Install the APK, open **Cài đặt**, paste the key, save.

## Build
```
./gradlew assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```
Requires JDK 17+ and Android SDK (platform 35). GitHub Actions (`.github/workflows/build-apk.yml`) builds the APK on every push and uploads it as an artifact.

## Structure
- `data/ClaudeService.kt` – Claude API calls (anthropic-java SDK, streaming, web search, image input).
- `data/SettingsStore.kt` – API key / model / options (SharedPreferences).
- `data/ImageUtil.kt` – screenshot downscale + base64.
- `ui/` – Compose screens, view model, tiny Markdown renderer.
