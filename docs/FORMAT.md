# Personal Cloud Drive — Storage & Encryption Format (`PDRV` v1)

## 1. Overview
Every object uploaded to the private Telegram storage channel is client-side encrypted before leaving the device. Telegram documents use randomized filenames (`<uuid>.bin`) and a caption restricted to one of four type markers:
- `header` — pinned JSON `VaultHeader` (KDF settings + wrapped Vault Master Key)
- `object` — encrypted file chunk or encrypted thumbnail (`PDRV` binary format)
- `journal` — encrypted append-only index mutation entry (`PDRV` binary format)
- `snapshot` — pinned encrypted full index snapshot (`PDRV` binary format)

No plaintext file names, folder names, MIME types, or user secrets ever appear in Telegram filenames or captions.

---

## 2. Key Hierarchy
```text
Vault Password ──Argon2id──► Password KEK ──AES-256-GCM──┐
Recovery Code  ──HKDF-SHA256► Recovery KEK ─AES-256-GCM──┼──► Vault Master Key (256-bit random)
Device Keystore / DPAPI ─────────────────────wraps───────┘            │
                                                                      ├── wraps random 256-bit FileKey per file version
                                                                      ├── HKDF("pdrive:v1:subkey:sqlcipher-index") ──► Local SQLCipher DB key
                                                                      ├── HKDF("pdrive:v1:subkey:tdlib-db")        ──► TDLib local DB key
                                                                      ├── HKDF("pdrive:v1:subkey:content-hmac")    ──► Deduplication HMAC key
                                                                      └── HKDF("pdrive:v1:subkey:journal-and-snapshot") ──► Journal/Snapshot key
```

### Argon2id Defaults
- Variant: **Argon2id v1.3 (`0x13`)** via Bouncy Castle
- Memory: **64 MiB** (`65536` KiB)
- Iterations: **3**
- Parallelism: **4**
- Salt: **16 random bytes** (stored in `VaultHeader`)
- Output: **32 bytes** (256-bit KEK)

### Password Rotation
Changing the vault password generates a fresh 16-byte salt, derives a new Password KEK, and re-wraps the existing Vault Master Key in a new pinned `VaultHeader`. Existing files are never re-encrypted or re-uploaded.

### Recovery Code Format
- 256-bit random secret + 16-bit SHA-256 checksum = 272 bits
- Encoded in Crockford Base32 (`55` characters), displayed as 11 hyphen-separated groups of 5 characters (`XXXXX-XXXXX-...`).
- Ambiguous characters (`I`, `L` -> `1`; `O` -> `0`) are normalized on input; checksum detects transcription errors immediately.

---

## 3. Binary Object Format (`PDRV` v1)
Large files are split into chunks (default **64 MiB**, configurable). Each chunk is stored as one Telegram document containing a fixed **43-byte header** followed by **1 MiB authenticated segments**:

### 3.1 Fixed Header (43 bytes, Big-Endian)
| Offset | Size | Field | Description |
| --- | --- | --- | --- |
| 0 | 4 | `magic` | ASCII `"PDRV"` (`0x50 0x44 0x52 0x56`) |
| 4 | 2 | `version` | `uint16` format version (`1`) |
| 6 | 1 | `objectType` | `1` = `FILE_CHUNK`, `2` = `JOURNAL_ENTRY`, `3` = `INDEX_SNAPSHOT`, `4` = `THUMBNAIL` |
| 7 | 16 | `fileId` | Raw 16-byte UUID identifying the file version |
| 23 | 4 | `chunkIndex` | `uint32` zero-based chunk index (`0 <= chunkIndex < chunkCount`) |
| 27 | 4 | `chunkCount` | `uint32` total chunks in the file (`>= 1`) |
| 31 | 4 | `segmentSize` | `uint32` plaintext segment size in bytes (default `1,048,576` = 1 MiB; valid `4 KiB..4 MiB`) |
| 35 | 8 | `plaintextLength` | `uint64` exact plaintext byte length of this chunk (`>= 0`) |

### 3.2 Authenticated Segments
The number of segments is `1` if `plaintextLength == 0`, otherwise `ceil(plaintextLength / segmentSize)`.

Each segment `i` (`0 <= i < segmentCount`) is laid out as:
```text
nonce (12 random bytes) || ciphertext (0..segmentSize bytes) || gcm_tag (16 bytes)
```

### 3.3 Additional Authenticated Data (AAD)
For every segment `i`, AES-256-GCM authenticates a **48-byte AAD**:
```text
AAD = encodedHeader (43 bytes) || segmentIndex (uint32 BE, 4 bytes) || isFinalSegment (uint8, 1 byte: 1 if last else 0)
```

### 3.4 Security Properties Enforced by This Layout
- **No silent header modification**: Changing `magic`, `version`, `objectType`, `fileId`, `chunkIndex`, `chunkCount`, `segmentSize`, or `plaintextLength` invalidates every segment's GCM tag.
- **No segment reordering or deletion**: `segmentIndex` is bound into every segment's AAD.
- **No truncation**: `isFinalSegment` and `plaintextLength` guarantee truncated streams are rejected.
- **No trailing garbage**: Decryption rejects any unread bytes after the final segment.
- **No chunk or file swapping**: Callers pass expected `(fileId, chunkIndex, chunkCount, objectType)` and `FileKey` wrapping binds `(fileId, versionId)` in AAD.
- **Random-access seeking**: Segment `i` starts at byte offset `43 + i * (12 + segmentSize + 16)`, enabling range-based video playback without decrypting the full 64 MiB chunk.

## Snapshot checkpoints

Snapshot payload version 2 records the highest sequentially synced journal message after a serialized channel sync. The PDRV envelope and key derivation are unchanged. Version 1 checkpoints can skip changes from another device. When a v2 checkpoint cannot be used, the client tries older v2 snapshots and finally replays the channel journal from zero. Keep all journal messages, including entries older than pinned snapshots. A full replay needs the original journal and may take longer on large channels.

An interrupted physical delete is retried from the originating device's encrypted local index during sync. Keep that index until cleanup completes. A full upload whose publication status is uncertain is retained on Telegram to avoid deleting a potentially live file.
