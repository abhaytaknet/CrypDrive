# Personal Cloud Drive — Setup Guide

> **Notice:** This application uses the Telegram API and is an unofficial project, not affiliated with Telegram.

## 1. Prerequisites
- **JDK 21** (OpenJDK 21 LTS)
- **Windows x64** (Microsoft Visual C++ Redistributable for TDLib native runtime)
- **Android Studio** (with Android SDK API 35+) for building and running `:androidApp`

## 2. Telegram API Credentials
1. Sign in at [my.telegram.org](https://my.telegram.org) (use a dedicated Telegram account for this drive).
2. Open **API development tools**, create a new app, and copy your `api_id` and `api_hash`.
3. Copy `local.properties.example` to `local.properties` (this file is git-ignored) and fill in:
   ```properties
   telegram.api_id=12345678
   telegram.api_hash=your_32_char_api_hash
   ```
   You can also enter credentials directly in the Phase 0 onboarding screen (never committed to git).

## 3. First Run Verification

### Windows (Desktop JVM)
```powershell
.\gradlew.bat :shared:jvmTest
.\gradlew.bat :desktopApp:run
```
1. Enter `api_id` and `api_hash` (or auto-load from `local.properties`).
2. Complete Telegram login: phone number -> OTP code -> Two-step verification password (if enabled).
3. Click **Create / Select Private Channel** to create your private storage channel.
4. Click **Run Test File Round-Trip**: uploads a test file, waits for TDLib's confirmed final message ID, downloads it back by message ID, and verifies matching SHA-256 hashes.

### Android
1. Set `ANDROID_HOME` or `sdk.dir` in `local.properties` (copy `local.properties.example`). Without it, Gradle skips the `:androidApp` module.
2. Build the debug APK:
   ```powershell
   .\gradlew.bat :androidApp:assembleDebug
   ```
   Output: `androidApp/build/outputs/apk/debug/androidApp-debug.apk`. Install on a connected device/emulator with `.\gradlew.bat :androidApp:installDebug` (or `adb install`).
3. Complete the same login + private channel + test file round-trip on your Android device.
