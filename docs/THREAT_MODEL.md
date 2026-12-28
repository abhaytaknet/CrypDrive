# Personal Cloud Drive — Threat Model

> **Disclaimer:** This is an unofficial personal project using the Telegram API and has not undergone an independent third-party security audit. Do not store your only copy of irreplaceable files here.

## 1. Security Goals
1. **Confidentiality**: File contents, file names, folder hierarchy, thumbnails, and index history remain encrypted before leaving the user's device.
2. **Integrity & Authenticity**: Any modification, bit-flip, truncation, segment deletion/reordering, or chunk/file substitution is detected before plaintext is exposed.
3. **Device Binding**: Local unlock convenience (Android Keystore + Strong Biometrics, Windows DPAPI) never writes plaintext master keys to disk.
4. **Zero Secret Leakage**: Logs, Telegram captions, Telegram document filenames, and git history never contain plaintext filenames, keys, passwords, phone numbers, login codes, or `api_hash`.

---

## 2. Threat Matrix

| Threat | Impact | Defence |
| --- | --- | --- |
| **Telegram servers or channel reader inspects stored data** | File contents, names, folders, and thumbnails stay hidden. Metadata such as chunk sizes, upload timestamps, and message counts remain visible. | Client-side AES-256-GCM encryption (`PDRV` v1), randomized filenames, type-only captions (`object`/`journal`/`snapshot`/`header`). |
| **Telegram account takeover** | Attacker cannot decrypt data without the vault password or recovery code, **but CAN delete the channel and destroy all stored data**. | Enable Telegram Two-Step Verification (2FA), audit active sessions regularly, use a dedicated account, maintain an independent backup of critical files. |
| **Offline brute-force of Vault Header** | If an attacker obtains the pinned `VaultHeader`, they can attempt offline password guesses. | Argon2id (64 MiB memory, 3 iterations, parallelism 4) + user guidance to choose a high-entropy passphrase (5+ random words). |
| **Phone or laptop stolen while locked** | Protected by OS lock screen, Android Keystore (strong biometrics + key invalidation on new enrollment), and vault auto-lock. | Auto-lock after 2 minutes in background, `FLAG_SECURE` screenshot blocking, `allowBackup="false"`, remote Telegram session revocation. |
| **Malware running as the logged-in OS user on an unlocked device** | Can read anything the user can read (including DPAPI-protected data on Windows). | No user-space app can defeat same-user OS malware. Offer a manual Lock button, "Always ask for password" mode, and keep the OS clean. |
| **Both vault password and recovery code are lost** | Permanent loss of access; no backdoor or server reset exists. | Display the 256-bit Crockford Base32 recovery code once at setup, verify partial re-entry, store on paper offline. |
| **Telegram account banned, rate-limited, or deleted due to inactivity** | Permanent loss of cloud copies. | Respect all `FLOOD_WAIT` timers, serialize uploads (1 by default), set Telegram's longest auto-delete inactivity period, sign in periodically, keep independent backups. |

---

## 3. Cryptographic Design Boundaries
- Only standard, reviewed primitives are used: **AES-256-GCM** (JCA), **Argon2id** (Bouncy Castle), **HKDF-SHA256 / HMAC-SHA256** (JCA), and **SQLCipher** for the local index database.
- Every file version uses a fresh random 256-bit `FileKey`. Modifying a file generates a new `fileId` and `FileKey` (never reusing a key or nonce).
- Every 1 MiB segment uses a fresh 96-bit random nonce from `SecureRandom`.
- Plaintext temporary files are never left behind on decryption failure; encrypted upload chunks are deleted immediately after confirmed upload.
