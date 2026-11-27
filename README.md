# TFT Trợ Lý (Android)

Android app (Kotlin + Jetpack Compose) that uses Google Gemini as a Teamfight Tactics coach.

## Features
- **Overlay**: a floating "TFT" bubble over the game. Tap it → the app captures the screen (MediaProjection), sends it to Gemini and shows short advice in a translucent panel on top of the game. Drag to move, long-press to turn off, "Chụp lại" to re-analyse.
- Chat in Vietnamese: meta comps, items, augments, economy, positioning.
- Screenshot analysis in chat: share a screenshot to the app or pick one.
- Google Search grounding so answers follow the current patch.
- **On-device board recognition + Claude Code bridge**: a small LiteRT (TFLite) model classifies each of the 28 board hexes and 9 bench slots on the phone; Claude Code reads the result through a localhost.run tunnel locked with a fixed signed address (ntfy.sh) and HMAC-signed requests, the same scheme as [Claude-Code-Bridge-ADB](https://github.com/zenoue/Claude-Code-Bridge-ADB). See `CLAUDE.md` for usage, calibration and training.
- Model is configurable; "Tải danh sách model" lists models available for your key (default `gemini-3.8-flash`).

The app never automates input or reads game memory; it only looks at the screen when you tap the bubble.

## Setup
1. Get a Gemini API key at https://aistudio.google.com (free tier available).
2. Install the APK, open **Cài đặt**, paste the key, save.
3. Tap **Overlay**, allow "Display over other apps" and screen capture (choose *entire screen*), then open TFT.

## Build
```
./gradlew assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```
Requires JDK 17+ and Android SDK (platform 35). GitHub Actions builds the APK on every push.

## Structure
- `data/GeminiService.kt` – Gemini REST client (streamGenerateContent SSE, image input, Google Search tool, models list).
- `data/Prompts.kt` – coach system prompt (chat / overlay variants).
- `overlay/OverlayService.kt` – foreground service: bubble, result panel, screen capture, calibration (`CalibrationView.kt`).
- `vision/` – board/bench geometry (`BoardLayout.kt`), TFLite classifier, recognizer, signed model installer.
- `bridge/` – localhost server, tunnel, fixed address, signed command API (`BridgeManager.kt`).
- `tools/tft_bridge.py` (Claude Code client), `tools/dataset.py` (labelling), `tools/train_classifier.py` (training/export).
- `data/SettingsStore.kt`, `data/ImageUtil.kt`, `ui/` – settings, image helpers, Compose screens.
