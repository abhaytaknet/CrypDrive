# Phase 7 Security Review & Edge-Case Audit

This document summarizes the security hardening audit performed across **Personal Cloud Drive** (`:shared`, `:desktopApp`, `:androidApp`) against the Blueprint (`Personal_Cloud_Drive_Blueprint.pdf`).

## 1. Key Leakage & Memory Hygiene
- **Redacted string representations**: `VaultMasterKey.toString()`, `FileKey.toString()`, and `RecoveryCode.toString()` return `<redacted>` strings and never print raw bytes.
- **Explicit zeroization**: `ByteArray.zeroize()` and `CharArray.zeroize()` clear password buffers, derived KEKs, wrapped key intermediates, and in-memory keys on lock (`DriveSessionController.lockVault()`) and `AutoCloseable.close()`.
- **No plaintext key storage**:
  - Android wraps `VaultMasterKey` with an `AndroidKeyStore` AES-256-GCM key (`AUTH_BIOMETRIC_STRONG`, `setInvalidatedByBiometricEnrollment(true)`) via `BiometricPrompt.CryptoObject`.
  - Windows optionally wraps `VaultMasterKey` with `ProtectedData::Protect` (`DataProtectionScope::CurrentUser` + app entropy) via stdin pipe without command-line secrets or plaintext temp files.
- **Android hardening**: `FLAG_SECURE` enabled on `MainActivity` to prevent screenshots and recents thumbnails; `android:allowBackup="false"` in `AndroidManifest.xml`.

## 2. Plaintext Remnants & Telegram Metadata
- **Telegram captions**: Strictly limited to the 4 `CaptionType` enum values (`object`, `journal`, `snapshot`, `header`). Zero filenames, folder names, MIME types, or plaintext hashes are ever sent to Telegram.
- **Temporary files**: All temporary encrypted/decrypted working files in `TransferEngine`, `VaultRestoreService`, and `EncryptedThumbnailService` are cleaned up in `finally` blocks; downloads write to `.part` and commit atomically only after full GCM authentication.
- **Thumbnails & Media Streaming**: Thumbnails are stored encrypted as `PDRV` v1 (`ObjectType.THUMBNAIL`). Video streaming decrypts 1 MiB segments on the fly without writing decrypted video to disk.

## 3. Path Traversal & Filename Sanitization
- `PathSanitizer.sanitizeFileName()` and `PathSanitizer.safeChildFile()` strip Unix/Windows path separators, null bytes, control characters, trailing dots/spaces, and Windows reserved device names (`CON`, `NUL`, `PRN`, `AUX`, `COM1`–`COM9`, `LPT1`–`LPT9`), and verify canonical path containment inside the target directory.

## 4. Local Streaming Server Exposure (Windows)
- `LocalLoopbackMediaServer` binds strictly to `InetAddress.getLoopbackAddress()` (`127.0.0.1`) on an ephemeral port (`0`), rejects any non-loopback client address, verifies 256-bit random session tokens in constant time (`MessageDigest.isEqual`), sets `Cache-Control: no-store`, and revokes all tokens and shuts down on `close()`.

## 5. Automated Test Coverage Verified
This historical review covered the original Phase 7 tests. See the current Gradle reports and `ReliabilityTest` for later recovery, deletion and session tests. These checks are not an independent audit.
- `PdrvObjectCipherTest` (6 tests): 43-byte header, round-trip, multi-segment, random-access single-segment decrypt, wrong key, bit-flip tamper, truncation, trailing-byte rejection.
- `VaultKeyManagerTest` (5 tests): Argon2id create/unlock, wrong password, recovery code create/parse/checksum/partial-group verification, password change without re-encrypting files, file-key AAD transplant rejection.
- `SqlCipherDriverTest` (1 test): encrypted SQLDelight/SQLCipher database persists rows, hides the SQLite header and plaintext filenames on disk, and rejects wrong keys.
- `FakeTelegramGatewayTest` (1 test): login state machine including two-step password and private-channel document round-trip against an in-memory fake gateway.
- `TransferEngineTest` (5 tests): 64 MiB chunking, crash resume, source-change reset, flood-wait `retry_at` backoff, deduplication, verified download with zero partial plaintext on tamper, multi-device journal sync & auto-pinned snapshots.
- `VaultRestoreServiceTest` (2 tests): Empty-device restore from password, empty-device restore from paper recovery code, and `Rebuild index`.
- `DriveSessionControllerTest` (1 test): Navigation/breadcrumbs, search/sort, starred, 30-day trash purge, and 2-minute background auto-lock.
- `WindowsDpapiVaultLockerTest` (1 test): Real Windows DPAPI `CurrentUser` protect/unprotect round-trip and ciphertext tamper rejection.
- `MediaEngineTest` (1 test): Camera backup keyed-HMAC deduplication, encrypted thumbnail cache & tamper detection, multi-segment random-access video seek, and live `127.0.0.1` HTTP `206 Partial Content` / `403` / `416` streaming tests.
- `SecurityHardeningTest` (3 tests): Path traversal & Windows reserved device name blocking, Unicode/Hindi filenames, 0-byte empty file round-trip, redacted key `toString()` & memory zeroization, caption-leak invariant, wrong password, and truncated ciphertext rejection.
