# Personal Cloud Drive

An end-to-end encrypted, Google Drive-style personal cloud storage application for **Android** and **Windows**, backed by your own private Telegram channel (zero custom server required).

> **Notice:** Unofficial client using the Telegram API (not affiliated with Telegram).

## Architecture Overview
- **`:shared`** (Kotlin Multiplatform — `commonMain`, `jvmAndAndroidMain`, `jvmMain`, `androidMain`)
  - **Crypto (`PDRV` v1)**: Argon2id KDF (`64 MiB / 3 iter / p=4`), HKDF-SHA256 subkeys, AES-256-GCM authenticated 1 MiB segments, 256-bit Crockford Base32 paper recovery code with 16-bit SHA-256 checksum (`docs/FORMAT.md`, `docs/THREAT_MODEL.md`).
  - **Storage & Sync Engine**: TDLib (`TDLight` on Windows, `tdlib-android` on Android), 64 MiB chunking, persistent SQLCipher encrypted index (`SQLDelight`), append-only journal with deterministic conflict naming, pinned snapshots, flood-wait backoff, crash-safe resume, and empty-device restore.
  - **Media & Streaming**: Deduplicated Camera Backup (`Camera Uploads`), encrypted thumbnail cache, random-access 1 MiB segment video streaming, and Windows `127.0.0.1` one-time-token HTTP `206` loopback server.
  - **Security Hardening**: `PathSanitizer`, Windows DPAPI (`CurrentUser`), key zeroization (`docs/SECURITY_REVIEW.md`).
- **`:desktopApp`** (Compose Multiplatform for Windows)
  - Drive-style sidebar, breadcrumbs, search/sort/grid-list, Windows File Explorer drag-and-drop, DPAPI remember-device unlock, System Tray (minimize to tray), and MSI installer packaging (`docs/WINDOWS_INSTALLER.md`).
- **`:androidApp`** (Jetpack Compose / Material 3 for Android)
  - Dark/Light Material 3 UI (`#2563EB` accent, English & Hindi resources), `BiometricPrompt` + `AndroidKeyStore` (`AUTH_BIOMETRIC_STRONG`), 2-minute background auto-lock, `FLAG_SECURE`, share-sheet upload intake (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`), WorkManager background transfers & Camera Backup, and Media3 ExoPlayer custom encrypted `DataSource`.

## Building & Testing (Windows)
Requires **JDK 21**. The Gradle wrapper (8.13) is required by Android Gradle Plugin 8.11.1.
```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-21.0.13.102-hotspot"
.\gradlew.bat :shared:jvmTest :desktopApp:compileKotlinJvm --no-daemon
```

### Run Windows Desktop App
```powershell
.\gradlew.bat :desktopApp:run --no-daemon
```

### Build Windows MSI Installer
```powershell
.\gradlew.bat :desktopApp:packageMsi --no-daemon
```
The Compose Gradle plugin downloads WiX 3.11 automatically (`downloadWix` task); if your network blocks it, install WiX Toolset 3.x manually and put `candle.exe` / `light.exe` on `PATH`. Output: `desktopApp/build/compose/binaries/main/msi/PersonalCloudDrive-1.0.0.msi`.

### Build Android App
Set the Android SDK location in `local.properties` (copy `local.properties.example`, git-ignored) or via `ANDROID_HOME`, then run:
```powershell
.\gradlew.bat :androidApp:assembleDebug
```
Output: `androidApp/build/outputs/apk/debug/androidApp-debug.apk` (debug-signed; use your own release keystore for distribution).

### Verified build status (28 Dec 2026)
- `:shared:jvmTest` — **26/26 tests passed** (0 failed, 0 skipped).
- `:desktopApp:packageMsi` — **BUILD SUCCESSFUL**, `PersonalCloudDrive-1.0.0.msi` (~99 MB).
- `:androidApp:assembleDebug` — **BUILD SUCCESSFUL**, debug APK (~123 MB, includes native TDLib/SQLCipher libs).
- Not yet exercised: real Telegram login/upload/download over TDLib (needs your own `api_id`/`api_hash` and phone login), and physical-device/emulator UI runs.

## Documentation
- `docs/SETUP.md` — Telegram `api_id`/`api_hash` setup and local development guide
- `docs/FORMAT.md` — `PDRV` v1 binary object & vault header specification
- `docs/THREAT_MODEL.md` — Threat model and cryptographic invariants
- `docs/WINDOWS_INSTALLER.md` — Windows `.msi` packaging instructions
- `docs/SECURITY_REVIEW.md` — Phase 7 security audit and test coverage report
