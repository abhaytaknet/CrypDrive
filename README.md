<div align="center">
  <img src="desktopApp/src/jvmMain/resources/crypdrive_icon.png" alt="CrypDrive Logo" width="96" height="96" />
  <h1>CrypDrive</h1>
  <p><strong>Free, Open-Source, End-to-End Encrypted Personal Cloud Drive for Windows, Linux &amp; Android</strong></p>
  <p>Zero custom cloud servers • Backed by your own private Telegram channel • Built with Kotlin Multiplatform &amp; Compose</p>

  <p>
    <a href="https://github.com/abhaytaknet/CrypDrive/releases/latest">
      <img src="https://img.shields.io/github/v/release/abhaytaknet/CrypDrive?color=2563EB&label=Download%20Latest&style=for-the-badge" alt="Download Latest Release" />
    </a>
    <a href="docs/CrypDrive_Research_Paper.pdf">
      <img src="https://img.shields.io/badge/Research%20Paper-PDF-DC2626?style=for-the-badge" alt="Research Paper PDF" />
    </a>
    <img src="https://img.shields.io/badge/Platforms-Windows%20%7C%20Linux%20%7C%20Android-0F172A?style=for-the-badge" alt="Platforms" />
    <img src="https://img.shields.io/badge/Encryption-AES--256--GCM-16A34A?style=for-the-badge" alt="AES-256-GCM" />
    <img src="https://img.shields.io/badge/Server-Zero%20Backend-2563EB?style=for-the-badge" alt="Zero Backend" />
  </p>
</div>

> **Research Paper Available:** Read the formal 6-page 1990s-style systems &amp; security paper detailing CrypDrive's architecture, `PDRV v1` format, event-sourced index, pairing protocol, defect analysis, and source-review limitations:
> [**Read Full Research Paper (PDF)**](docs/CrypDrive_Research_Paper.pdf) | [**Direct PDF Download**](https://github.com/abhaytaknet/CrypDrive/raw/main/docs/CrypDrive_Research_Paper.pdf)

> **Disclaimer:** CrypDrive is an **unofficial** client powered by the official Telegram API (`TDLib` / `TDLight`). It is **not affiliated with or endorsed by Telegram**. Every user connects with their own free Telegram API credentials (`api_id` &amp; `api_hash`) — no developer server or shared keys exist.

---

## Why CrypDrive?

Most cloud drives charge monthly storage fees or hold the keys to read your private files. **CrypDrive** gives you a clean, **Google Drive-style** experience across **Windows, Linux, and Android** using your **own private Telegram channel** as encrypted blob storage:

- **Free with no CrypDrive storage cap** — files live inside your private Telegram channel, subject to Telegram limits and account access. Keep independent backups of important files.
- **Zero-Knowledge Encryption** — every file is split into chunks and encrypted **on your device** (`AES-256-GCM`, `PDRV v1`) with randomized `.bin` filenames *before* Telegram ever sees it.
- **Cross-Platform** — native installers for **Windows (`.msi`)**, **Linux (`.deb`)**, and **Android (`.apk`)**.
- **Built-in Encrypted Media Player** — single-tap / click any movie or audio file to stream directly without decrypting the whole file to disk (dual-audio tracks, `.srt` / `.ass` / `.vtt` subtitles, speed, loop, fullscreen).
- **Bidirectional Cross-Device QR Pairing** — connect Windows ↔ Linux ↔ Android seamlessly over encrypted local Wi-Fi (`ECDH P-256` + 6-digit SAS verification code).
- **Mandatory GitHub Releases Auto-Updater** — keep every installed device on the latest secure build automatically with SHA-256 download verification.

---

## Architecture &amp; Encryption Flow

```mermaid
flowchart TD
    A["Local File / Folder<br/>(Windows, Linux, Android)"] --> B["Chunker<br/>(64 MiB chunks, 1 MiB segments)"]
    B --> C["AES-256-GCM Cipher (PDRV v1)<br/>Random 12B Nonce + 16B Auth Tag + AAD"]
    C --> D["Randomized .bin Upload<br/>(Plaintext filename never leaked)"]
    D --> E["Your Private Telegram Channel<br/>(Zero custom cloud server)"]

    A --> F["Local Metadata Index<br/>(SQLCipher AES-256)"]
    F --> G["Encrypted Append-Only Journal<br/>(Pinned in Telegram Channel)"]
    G --> E

    H["OS Key Protection"] --> I["Windows: DPAPI (CurrentUser)<br/>Android: Keystore + BiometricPrompt<br/>Linux: Secret Service + Password"]
    I --> F
```

---

## Features

| Feature | Windows (`.msi`) | Linux (`.deb`) | Android (`.apk`) |
|---|:---:|:---:|:---:|
| Google Drive-style UI (List &amp; Grid, Search, Sort, Global Type &amp; Date Filters) | ✅ (Light Mode) | ✅ (Light Mode) | ✅ (Light &amp; Dark) |
| Encrypted File &amp; Folder Uploads (Drag-and-Drop / Picker / Share Sheet) | ✅ (`Ctrl+U`, `Ctrl+V`, Drop) | ✅ (`zenity`, Drop) | ✅ (Picker + Share Sheet) |
| Pause / Resume / Retry / ETA Transfer Queue | ✅ | ✅ | ✅ (WorkManager) |
| Built-in **CrypDrive Player** (Dual-Audio, Subtitles, Speed, Loop, Fullscreen) | ✅ (`libVLC` + `vlcj`) | ✅ (`libVLC` + `vlcj`) | ✅ (Media3 / ExoPlayer) |
| Inline Image &amp; Text Preview (in-memory decryption) | ✅ | ✅ | ✅ |
| Bulk Actions, Make a Copy, Move (`+ Add` folder), Show File Location | ✅ | ✅ | ✅ |
| Trash (30-day recovery), Storage Dashboard, Export All Files, Clear Cache | ✅ | ✅ | ✅ |
| Linked Telegram Account Name (editable display name + reset) | ✅ | ✅ | ✅ |
| Camera Backup (Wi-Fi deduplicated) | — | — | ✅ |
| Easy 3-Step Self-API Login (`my.telegram.org` + Auto-Fill) | ✅ | ✅ | ✅ (In-App WebView + Browser) |
| Bidirectional Cross-Device QR Pairing (`ECDH P-256` + 6-digit SAS) | ✅ Host &amp; Join | ✅ Host &amp; Join | ✅ Host &amp; Scan |
| Mandatory GitHub Releases Auto-Updater (HTTPS + SHA-256 verify) | ✅ Auto `.msi` | ✅ `pkexec dpkg -i` | ✅ `.apk` Installer |

---

## Download &amp; Installation

Grab the latest installers from [**GitHub Releases**](https://github.com/abhaytaknet/CrypDrive/releases/latest):

### Windows (Windows 10 / 11, 64-bit)
1. Download **`CrypDrive-1.0.2.msi`** from Releases.
2. Double-click to install (per-user install — no administrator prompt required).
3. Launch **CrypDrive** from the Start Menu or Desktop shortcut.
4. Your encrypted session &amp; index live locally at `%LOCALAPPDATA%\CrypDriveData\`.

Linux requires an unlocked Secret Service keyring and `libsecret-tools` (`sudo apt install libsecret-tools`). The first successful migration replaces the legacy JSON session with an encrypted file. Keep the keyring available to reopen it.

### Linux (Ubuntu 24.04+, Kali Linux Rolling, Linux Mint 22+, Debian 13)
1. Download **`crypdrive_1.0.2_amd64.deb`** from Releases.
2. Double-click to install via Software Center / GDebi, **or** run in terminal:
   ```bash
   sudo apt install libsecret-tools ./crypdrive_1.0.2_amd64.deb
   ```
   *(If you want the built-in CrypDrive Player on Linux, ensure `libvlc5` and `vlc-plugin-base` are installed — `apt install` handles dependencies automatically.)*
3. Launch **CrypDrive** from your Applications menu or run `crypdrive`.
4. Your local data lives at `~/.local/share/crypdrive/` (`session_config.json` with strict `0600` owner-only permissions).

### Android (Android 8.0+ / API 26+)
1. Download **`CrypDrive-Android.apk`** from Releases.
2. Tap the downloaded APK and allow **Install unknown apps** if prompted.
3. Open **CrypDrive** and either scan a pairing QR from your computer/phone or log in with your own Telegram API keys.

---

## How to Connect Your Own Telegram API (Easy 3-Step Method)

CrypDrive **never** ships with the developer's API keys and **never** routes your credentials through any server. Each user gets their own free Telegram API credentials in under 1 minute:

1. Open **[my.telegram.org/apps](https://my.telegram.org/apps)** directly from inside CrypDrive:
   - **Windows / Linux:** Click **`Open my.telegram.org`** on the setup screen.
   - **Android:** Tap **`In-App Helper`** or **`Open Browser`**.
2. Log in with your own Telegram phone number, open **API development tools**, and create an app (any title &amp; short name).
3. Copy the page (or your `api_id` and 32-character `api_hash`) and switch back to CrypDrive:
   - CrypDrive **automatically detects &amp; fills** both fields (or tap **`Paste &amp; Auto-Fill`**).
4. Enter your phone number, Telegram login code (and 2FA password if enabled).
5. Choose how to protect your encrypted vault:
   - **Windows Key (No Password):** Random 256-bit key wrapped by Windows DPAPI (opens automatically on launch).
   - **Android Device Key (No Password):** Random 256-bit key protected by Fingerprint / Android Keystore.
   - **Custom Vault Password (12+ chars):** Works identically across Windows, Linux, and Android.
   - **Paper Recovery Code:** Shown **once** — write it down safely offline! It is the only way to recover your files if you forget your password or lose all devices.

---

## Cross-Device Pairing (Windows ↔ Linux ↔ Android)

Already logged in on one device? Link your second device **without re-typing API keys**:

```mermaid
sequenceDiagram
    participant Host as Host Device (Unlocked)<br/>Windows / Linux / Android
    participant New as New Device<br/>Windows / Linux / Android

    Host->>Host: Open "Link Another Device (QR)"<br/>(Optional: Enable Same-Wi-Fi Key Transfer)
    Host-->>New: Short-lived QR / Setup Code (120s TTL)<br/>(No password or master key inside QR!)
    New->>New: Scan QR / Paste Setup Code / Load QR Image
    New->>New: Complete Telegram Login (api_id + api_hash)
    opt Same-Wi-Fi One-Tap Unlock Enabled
        New->>Host: TCP Frame + Ephemeral ECDH P-256 PubKey + HMAC Proof
        Host->>Host: Compute 6-Digit SAS Code
        New->>New: Compute 6-Digit SAS Code
        Note over Host,New: Both screens must show the EXACT same 6 digits
        Host->>New: Manual "Approve" → AES-256-GCM encrypted VaultMasterKey
        Host->>Host: Wipe ephemeral session secrets
    end
```

---

## Mandatory Auto-Update System (GitHub Releases)

Every CrypDrive app checks [**GitHub Releases**](https://github.com/abhaytaknet/CrypDrive/releases/latest) automatically on launch (and periodically while running):

```mermaid
flowchart LR
    A["App Launches"] --> B["HTTPS Check<br/>api.github.com/.../releases/latest"]
    B -->|"Up to date"| C["Open CrypDrive"]
    B -->|"Offline / Unreachable"| C
    B -->|"Newer Version Found"| D["Mandatory Update Gate<br/>(Cannot Skip or Bypass)"]
    D --> E["High-Speed Download<br/>+ SHA-256 Verification"]
    E --> F["Windows: msiexec /passive + Relaunch<br/>Linux: pkexec dpkg -i + Relaunch<br/>Android: System APK Installer"]
    F --> C
```

- **Fail-open when offline:** If you have no internet connection, you are never locked out of accessing your local vault index.
- **Hard gate when an update is confirmed:** Once a newer release is found, CrypDrive blocks entry until the verified update is installed.
- **Android note:** For security, Android OS requires a single manual tap on **Update** in the system package installer prompt, and updates must be signed with the same keystore to install cleanly over an existing APK.

### Publishing a New Release (Maintainer Guide)
1. Bump version numbers:
   - `shared/src/jvmAndAndroidMain/kotlin/com/pdrive/shared/update/GitHubUpdateManager.kt` → `CURRENT_VERSION`
   - `desktopApp/build.gradle.kts` → `packageVersion` (keep `upgradeUuid` **unchanged**!)
   - `androidApp/build.gradle.kts` → `versionName` &amp; `versionCode`
2. Build `.msi`, `.deb`, and `.apk`.
3. Create a GitHub Release tagged **`vX.Y.Z`** and attach all three installers (`*.msi`, `*.deb`, `*.apk`). Every installed device updates automatically on next launch!

---

## Build from Source

Requires **JDK 21** (and Android SDK for `:androidApp`).

### Run Unit Tests &amp; Build Windows `.msi`
```powershell
$env:JAVA_HOME = "C:\Path\To\jdk-21"
.\gradlew.bat :shared:jvmTest :desktopApp:packageMsi --no-daemon
```

### Build Android `.apk`
Copy `local.properties.example` to `local.properties` (git-ignored) and set `sdk.dir`, then:
```powershell
.\gradlew.bat :androidApp:assembleDebug --no-daemon
```

### Build Linux `.deb` (Ubuntu 24.04 / WSL2)
```bash
sudo apt install openjdk-21-jdk dpkg-deb fakeroot binutils libvlc5 vlc-plugin-base
bash scripts/build_linux_deb.sh
```

---

## Research Paper

A formal 6-page systems &amp; security research paper describing CrypDrive (`v1.0.1`, commit `9c0e012`) is included in this repository:

- **Title:** *CrypDrive: Zero-Server, Client-Side Authenticated Encrypted Cloud Storage over Untrusted Messaging Infrastructure*
- **Author:** Abhay Taknet (`@abhaytaknet`, Independent Systems Research)
- **Paper:** [**`docs/CrypDrive_Research_Paper.pdf`**](docs/CrypDrive_Research_Paper.pdf) | [**Direct PDF Download**](https://github.com/abhaytaknet/CrypDrive/raw/main/docs/CrypDrive_Research_Paper.pdf)
- **Covers:** System &amp; key-hierarchy architecture, `PDRV v1` binary format &amp; equations, event-sourced index &amp; snapshot consistency, real development defects (`SQLITE_CONSTRAINT_FOREIGNKEY 787` &amp; aliased key zeroization), bidirectional `ECDH P-256` + SAS LAN pairing, lazy chunked streaming, mandatory GitHub release updater, test verification summary, and an honest source-review analysis of residual weaknesses.

---

## Security &amp; Privacy Overview

- **Encryption:** Argon2id (`64 MiB / 3 iter / p=4`), HKDF-SHA256 subkeys, AES-256-GCM authenticated 1 MiB segments (`PDRV v1`), Crockford Base32 256-bit Paper Recovery Code with checksum.
- **Local Storage:** SQLCipher-encrypted metadata index (`index.db` / `pdrive_index.db`). Temporary encrypted chunks are cleaned up after upload; uploaded source files are never permanently duplicated.
- **Android Hardening:** `FLAG_SECURE` prevents screenshots / recent-apps thumbnail leaks, `usesCleartextTraffic=false`, `AndroidKeystore` + `BiometricPrompt` (`AUTH_BIOMETRIC_STRONG`), 2-minute background auto-lock.
- **Detailed Docs:**
  - [`docs/CrypDrive_Research_Paper.pdf`](docs/CrypDrive_Research_Paper.pdf) — full 6-page technical research paper (PDF)
  - [`docs/FORMAT.md`](docs/FORMAT.md) — `PDRV v1` binary object &amp; vault header spec
  - [`docs/THREAT_MODEL.md`](docs/THREAT_MODEL.md) — threat model &amp; invariants
  - [`docs/SECURITY_REVIEW.md`](docs/SECURITY_REVIEW.md) — security audit notes
  - [`docs/SETUP.md`](docs/SETUP.md) — developer setup
  - [`docs/WINDOWS_INSTALLER.md`](docs/WINDOWS_INSTALLER.md) — MSI packaging guide
  - [Third-party licenses and source links](THIRD_PARTY_LICENSES.txt)

## License and branding

CrypDrive’s original application source, build scripts and Markdown documentation are available under [GNU GPL v3.0 only](LICENSE). See the [copyright statement](COPYRIGHT) for scope and the [brand policy](TRADEMARK.md) for use of the CrypDrive name and logo. Third-party components retain their original terms, listed in the [third-party notices](THIRD_PARTY_LICENSES.txt).

The source for the published v1.0.2 app is available at the [v1.0.2 tag](https://github.com/abhaytaknet/CrypDrive/tree/v1.0.2). See the [packaging guide](docs/RELEASE_LICENSES.md) for the additional source and notices associated with runtime dependencies.

---

<div align="center">
  <p>Developed by <strong>Abhay Taknet</strong> (<a href="https://github.com/abhaytaknet">@abhaytaknet</a>)</p>
</div>
