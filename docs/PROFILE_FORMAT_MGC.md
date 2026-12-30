# MXDosBox-X `.mgc` Profile Bundle Format Specification

**Format Identifier:** `com.mxdosboxx.profile`  
**MIME Type:** `application/vnd.mxdosboxx.profile`  
**File Extension:** `.mgc`  
**Current Schema Version:** `1` (`minimum_importer_version: 1`)

---

## 1. Purpose and Overview

An `.mgc` file is a standard UTF-8 ZIP-compatible portable profile bundle for **MXDosBox-X**. It packages a single DOS virtual machine profile's portable metadata, its actual `dosbox-x.conf` configuration, integrity checksums, and—only when explicitly opted in by the user—supporting disk/ISO assets.

Plain `.conf` configuration import/export remains a separate, standalone feature in MXDosBox-X.

---

## 2. Default Filename Rule

Every single-profile export suggests the exact filename pattern:

```
<profile-name>_mxdosboxx.mgc
```

Normalization rules implemented by `MgcFilenameUtil`:
1. Normalize Unicode (NFC) and trim leading/trailing whitespace.
2. Replace whitespace runs with `_`.
3. Replace filesystem-unsafe and control characters (`/`, `\`, `:`, `*`, `?`, `"`, `<`, `>`, `|`, `0x00–0x1F`, `0x7F`) with `_`.
4. Collapse repeated `_`, strip trailing dots/spaces/underscores, and strip any accidental trailing `_mxdosboxx` or `.mgc` so `_mxdosboxx.mgc` appears once.
5. Reject `.` and `..`; fall back to `Imported_Profile` if the normalized stem is empty.
6. Truncate cleanly at 64 UTF-16 code units without splitting surrogate pairs.
7. Storage Access Framework (`ACTION_CREATE_DOCUMENT` / `DocumentsContract`) handles destination filename collisions cleanly.

Examples:
- `Default` → `Default_mxdosboxx.mgc`
- `DOS Games` → `DOS_Games_mxdosboxx.mgc`
- `Windows 3.1 Test` → `Windows_3_1_Test_mxdosboxx.mgc`
- `My Retro Computer` → `My_Retro_Computer_mxdosboxx.mgc`

---

## 3. Archive Layout

An `.mgc` ZIP archive may contain **only** the following relative entries:

```
<archive root>/
  manifest.json        (required)
  profile.json         (required)
  dosbox-x.conf        (required)
  assets/              (optional; individual safe filenames only, e.g. assets/disk_0001.img)
```

All directory entries, nested subdirectories beyond `assets/<file>`, leading `/`, `\`, Windows drive prefixes (`C:`), `.` / `..` traversal segments, duplicate ZIP entry names, and unexpected top-level files are rejected fail-closed.

---

## 4. `manifest.json` Schema (v1)

```json
{
  "format_id": "com.mxdosboxx.profile",
  "format_version": 1,
  "minimum_importer_version": 1,
  "exported_at_utc": "2026-12-29T12:00:00Z",
  "package_app_version": "0.1.0-alpha",
  "profile_name": "DOS Games",
  "dosbox_x_revision": "dosbox-x-v2026.12.01",
  "entries": [
    {
      "path": "profile.json",
      "size_bytes": 1024,
      "sha256": "..."
    },
    {
      "path": "dosbox-x.conf",
      "size_bytes": 2048,
      "sha256": "..."
    }
  ]
}
```

### Integrity & Security Clarification
`manifest.json` records exact uncompressed byte counts and lowercase hex SHA-256 digests for every non-manifest entry in the archive. **SHA-256 provides accidental-corruption and tamper detection only**—`.mgc` packages are **not** cryptographically signed or encrypted.

---

## 5. `profile.json` Schema (v1) and Portable Path Rules

`profile.json` stores portable profile settings mapped to `DosProfileEntity`, import provenance (`original_profile_id`, `source_app_version`, `exported_at_utc`), and logical `drives` references.

Portable metadata **never** includes host-specific absolute paths (`/data/...`, `/storage/...`, `C:\Users\...`), `content://` URIs, or device identifiers:
- Drives whose assets were omitted during export (default behavior) have `"status": "relink_required"` and `"asset_path"` omitted. Upon import, `DriveMappingEntity.relinkRequired` is set to `true` and `isMounted = false`.
- Drives whose assets were explicitly selected have `"status": "included"` and `"asset_path": "assets/disk_0001.img"`, while keeping the user-friendly `"display_name"` as metadata only.

---

## 6. Validation, Conflict Handling, and Migration Policy

- **Fail-Closed JSON Parsing:** Parsed with `StrictJson` (pure-Kotlin RFC 8259 parser). Malformed JSON, trailing characters, raw control bytes, invalid UTF-8, and **duplicate JSON keys** are rejected.
- **Zip-Bomb & Resource Limits:** Enforces configurable limits on compressed size, total expanded size, per-asset size, metadata size, entry count, and declared-vs-actual byte count mismatches, checking cancellation tokens during streaming.
- **Version Compatibility (`ProfileMigrationManager`):** Rejects `format_id != "com.mxdosboxx.profile"`, `minimum_importer_version > 1`, or `format_version > 1`. Unknown additive keys within a supported `format_version` are tolerated.
- **Staged Import Preview:** Validation stages assets into a unique private staging directory without mutating Room or profile `.conf` files until the user reviews the **Import Preview** (metadata, versions, config summary, relink-required drives, Android compatibility warnings) and confirms.
- **Name Conflicts:** Offers **Import as copy** (default, e.g. `Name (Imported 2)`), **Replace existing profile** (first builds and validates a restorable `.mgc` backup before touching existing files), or **Cancel**.
- **Safe Post-Import State:** Imported profiles regenerate a fresh internal Room `id` (recording original ID only as provenance) and always start in the **STOPPED** state (`lastRunAt = 0`); imported `[autoexec]` commands are never executed automatically.

---

## 7. Privacy-Safe History & Diagnostics

- **History (`mgc_history` table):** Records operation type (`import`, `export`, `validate`, `export_all`), sanitized display filename, profile display name, timestamp, outcome, and redacted error summary. Full host paths, `content://` URIs, and file contents are never stored.
- **Diagnostics Validation:** `DiagnosticsActivity` provides a read-only **Validate MGC Package** action via SAF that runs full verification without mutating any profile.
- **Test Fixtures:** Automated unit and Robolectric tests in `app/src/test/java/com/example/` generate deterministic valid and tampered `.mgc` fixtures programmatically via `MgcPackageWriter` and `ZipOutputStream`.
