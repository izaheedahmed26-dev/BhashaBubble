# BhashaBubble — Native Android Floating Course Translator (Kotlin)

Real-time English-to-Hindi (`हिन्दी`) and English-to-Tamil (`தமிழ்`) spoken translator built in Kotlin for Android 10–15 (`minSdk 29`, `targetSdk 35`).

## Core Features
1. **Movable Floating Bubble Overlay (`SYSTEM_ALERT_WINDOW`)**: Drag anywhere over Udemy, YouTube, or Coursera with one-tap Start/Stop, minimize orb, and instant `Hindi (हिन्दी)` / `Tamil (தமிழ்)` switcher.
2. **Dual Audio Capture**:
   - **Speaker / Mic (Default)**: Captures English playing from your phone's speaker using `AudioRecord` (`VOICE_COMMUNICATION`) with `AcousticEchoCanceler`, `NoiseSuppressor`, and `AutomaticGainControl` — works seamlessly with DRM-protected course apps like Udemy.
   - **Optional Internal Audio (`MediaProjection`)**: Uses `AudioPlaybackCaptureConfiguration` with automatic zero-frame DRM detection that falls back to Speaker/Mic when blocked.
3. **Continuous Speech-to-Text + Gemini Translation + Voice Output**:
   - Supports Android's continuous `SpeechRecognizer` (3-second rolling chunks), optional OpenAI Whisper API (`whisper-1`), and direct Gemini 3-second WAV audio translation.
   - Translates into clear, natural spoken Hindi or Tamil while preserving cybersecurity terms (`Firewall`, `Malware`, `Phishing`, `Ransomware`, `Encryption`, `VPN`, `Zero-Day`, `SQL Injection`).
   - Speaks translated output immediately via Android `TextToSpeech` (`hi-IN` / `ta-IN`) with automatic audio ducking and TTS echo guard.

## Build Debug APK via GitHub Actions
1. Push this repository to GitHub (`main` or `master` branch).
2. Open the **Actions** tab and select **Android Debug APK Build** (`.github/workflows/build.yml`).
3. Download the compiled `app-debug.apk` from the **BhashaBubble-debug-apk** build artifact.

## Build Locally
```bash
gradle wrapper --gradle-version 8.11.1 --distribution-type bin
./gradlew assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`
