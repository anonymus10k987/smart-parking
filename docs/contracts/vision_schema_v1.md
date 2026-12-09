# Vision Exchange Contract — Schema Version 1

**Status:** Frozen for Milestone M1 (shared by M2/M6b Java backend and M6a Python Colab notebook)  
**Schema Version:** `1` (`schema_version: 1`)  
**Canonical Fixture Directory:** [`docs/contracts/sample_results/`](sample_results/)

---

## 1. Purpose and Boundary

Google Colab performs **perception only** (vehicle detection, plate detection, OCR, appearance embeddings, and H.264 browser transcoding) on pre-recorded clips. The Java Spring Boot application owns **all business decisions** (plate normalization, multi-frame voting, slot allocation, debouncing, re-ID decision thresholds, scenario clock progression, tariffs, billing, and alerts).

Both sides strictly enforce `schema_version == 1`. Any archive or manifest with another `schema_version` (or missing `schema_version`) **must be rejected** (`TC-35`).

```text
Java Vision Lab  --[ job_<job_id>.zip ]-->  Colab (vision_core.py)
Java Import      <-[ results_<job_id>.zip ]- Colab (vision_core.py)
```

---

## 2. Outbound Package: `job_<job_id>.zip` (Java → Colab)

Downloaded via `GET /api/vision/jobs/{id}/package`.

### 2.1 Archive Layout

```text
job_<job_id>.zip
├── job.json
└── clips/
    ├── entry_01.mp4
    ├── lot_01.mp4
    └── exit_01.mp4
```

### 2.2 `job.json` Schema

| Field | Type | Required | Constraints & Meaning |
|---|---|---|---|
| `schema_version` | integer | Yes | Must equal `1`. |
| `job_id` | string | Yes | Unique job identifier (`vision_job.job_key`), `^[A-Za-z0-9_-]{1,32}$` (e.g., `"7f3c2a"`). |
| `clips` | array | Yes | Non-empty ordered list of clip descriptors. |
| `clips[].id` | string | Yes | Clip key (`vision_clip.clip_key`), unique within job, regex `^[a-z0-9_]{1,40}$`. |
| `clips[].kind` | string | Yes | One of `"ENTRY"`, `"EXIT"`, `"LOT"`. |
| `clips[].file` | string | Yes | Relative POSIX path inside the zip (e.g., `"clips/entry_01.mp4"`). Must not be empty, absolute, or contain `..`. |
| `clips[].slots` | array | Conditional | **Required and non-empty** when `kind == "LOT"`. Omitted (or empty) for `"ENTRY"` and `"EXIT"`. |
| `clips[].slots[].slot` | string | Yes | Canonical slot label `<SECTION_CODE>-<2_DIGIT_NUMBER>` (e.g., `"S1-07"`, `"L2-10"`), matching `^[A-Z0-9]{1,16}-[0-9]{2}$`. |
| `clips[].slots[].polygon` | array | Yes | Array of `[x, y]` float pairs (at least 3 vertices; Vision Lab UI captures 4 corners) normalized to `[0.0, 1.0]` fractions of frame width and height. Polygon must be simple, convex, and have positive area (`> 0`). |

> **Privacy & Replay Separation:** `scenario_start`, `lot_id`, tariffs, and bookings stay in the Java database (`vision_clip.scenario_start`) and are **never** written into `job.json`.

### 2.3 Canonical `job.json` Example

See [`sample_results/job.json`](sample_results/job.json):

```json
{
  "schema_version": 1,
  "job_id": "7f3c2a",
  "clips": [
    {
      "id": "entry_01",
      "kind": "ENTRY",
      "file": "clips/entry_01.mp4"
    },
    {
      "id": "lot_01",
      "kind": "LOT",
      "file": "clips/lot_01.mp4",
      "slots": [
        {
          "slot": "S1-02",
          "polygon": [[0.42, 0.45], [0.68, 0.45], [0.68, 0.72], [0.42, 0.72]]
        },
        {
          "slot": "S1-07",
          "polygon": [[0.10, 0.45], [0.38, 0.45], [0.38, 0.72], [0.10, 0.72]]
        }
      ]
    },
    {
      "id": "exit_01",
      "kind": "EXIT",
      "file": "clips/exit_01.mp4"
    }
  ]
}
```

---

## 3. Inbound Package: `results_<job_id>.zip` (Colab → Java)

Uploaded via `POST /api/vision/jobs/{id}/results` (`multipart/form-data`, max 500 MB).

### 3.1 Archive Layout

```text
results_<job_id>.zip
├── manifest.json
├── plate_reads.jsonl
├── fingerprints.jsonl
├── occupancy.jsonl
├── crops/                  (optional when no crops produced or in text-only fixtures)
│   └── <clip_id>_<t_ms>.jpg
└── video/                  (H.264 MP4 transcoded copies for browser playback; optional in headless fixtures)
    └── <clip_id>.mp4
```

### 3.2 Archive & Integrity Security Rules (`ResultsArchive` & `VisionImportService`)

1. **Path Traversal Protection (`TC-33`):** Every zip entry path is normalized against the extraction root; any entry resolving outside the target root (`..`, absolute paths, Windows drive letters) throws `IOException("unsafe path in zip")` and aborts before writing outside the target directory.
2. **Zip Bomb Limits:** Maximum `5,000` files and bounded uncompressed byte total (500 MB budget). Exceeding either aborts unpack and rolls back.
3. **Manifest Completeness & No Unlisted Files:**
   - `manifest.json` must exist at the archive root.
   - `plate_reads.jsonl`, `fingerprints.jsonl`, and `occupancy.jsonl` must exist at the archive root (even if 0 lines).
   - Every file in the archive except `manifest.json` must appear as a key in `manifest.json.sha256`.
   - Every key in `manifest.json.sha256` must exist in the archive. Unlisted files or missing declared files fail validation.
4. **Checksum Verification (`TC-34`):** Java computes lowercase hex SHA-256 (`MessageDigest` + `HexFormat`) over the exact file bytes for every entry in `manifest.json.sha256`. On mismatch, import fails with an error message naming the offending file, deletes temporary files, marks `vision_job.status = FAILED`, and persists zero domain records.
5. **Job Binding & Schema Version (`TC-35`):** `manifest.json.schema_version` must equal `1` and `manifest.json.job_id` must equal the target job's `job_key`.
6. **Idempotent Re-Import (`TC-32`):** If the uploaded archive's overall SHA-256 equals `vision_job.results_sha256` and the job is already `READY`, `VisionImportService` returns the existing job summary without inserting duplicate `plate_read`, `occupancy_read`, or `vehicle_fingerprint` rows.

---

## 4. File Specifications

All `.json` and `.jsonl` files **must** be UTF-8 encoded without BOM, using LF (`\n`) line endings. Each `.jsonl` file contains zero or more newline-terminated JSON objects (one JSON object per non-empty line). Malformed lines report the exact file name and 1-based line number.

### 4.1 `manifest.json`

| Field | Type | Required | Constraints & Meaning |
|---|---|---|---|
| `schema_version` | integer | Yes | Must equal `1`. |
| `job_id` | string | Yes | Must match `vision_job.job_key`. |
| `versions` | object<string, string> | Yes | Tool/model versions used in Colab (e.g., `rfdetr`, `paddleocr`, `paddlepaddle`, `onnxruntime`, `reid_model`). Stored in `vision_job.versions`. |
| `counts` | object | Yes | Exact line counts: `plate_reads` (int >= 0), `fingerprints` (int >= 0), `occupancy` (int >= 0). Must match actual parsed record counts (`TC-31`). |
| `sha256` | object<string, string> | Yes | Map from relative POSIX path (excluding `manifest.json`) to 64-char lowercase hex SHA-256 digest (`^[0-9a-f]{64}$`). |

### 4.2 `plate_reads.jsonl`

One record per raw OCR reading emitted from `ENTRY` or `EXIT` clips (sampled at ~5 fps in `vision_core.py`).

| Field | Type | Required | Constraints & Meaning |
|---|---|---|---|
| `clip` | string | Yes | Must reference a clip `id` of kind `ENTRY` or `EXIT` declared in the job. |
| `t_ms` | integer (`long`) | Yes | Frame timestamp in milliseconds relative to clip start (`>= 0`). |
| `raw` | string | Yes | Non-blank raw OCR text (max 64 chars, e.g., `"ABC-123"`). Do not fabricate empty reads. |
| `confidence` | number (`double`) | Yes | OCR confidence score in `[0.0, 1.0]` (finite; `NaN`/`Infinity` rejected). |
| `crop` | string \| null | Yes | Relative POSIX path to plate crop image (e.g., `"crops/entry_01_1200.jpg"`) when exported, or `null` when omitted (e.g., headless fixtures). When non-null, path must begin with `crops/`, exist in archive, and appear in `manifest.json.sha256`. |

Example line:
```json
{"clip":"entry_01","t_ms":800,"raw":"ABC-123","confidence":0.93,"crop":null}
```

### 4.3 `fingerprints.jsonl`

One appearance embedding per gate clip (`ENTRY` or `EXIT`), averaged over up to 5 largest vehicle crops and L2-normalized (`unit()` in `vision_core.py`).

| Field | Type | Required | Constraints & Meaning |
|---|---|---|---|
| `clip` | string | Yes | Must reference a clip `id` of kind `ENTRY` or `EXIT` declared in the job. |
| `embedding` | number[] (`float[]`) | Yes | Non-empty array of finite floats; all embeddings in a job must share one uniform dimension (`512` for `vehicle-reid-0001`). Vector must be non-zero (`||v||_2 >= 1e-6`; unit-normalized `~1.0`). |

### 4.4 `occupancy.jsonl`

One record per `(lot clip, sampled timestamp, slot)` (~1 fps in `vision_core.py`).

| Field | Type | Required | Constraints & Meaning |
|---|---|---|---|
| `clip` | string | Yes | Must reference a clip `id` of kind `LOT` declared in the job. |
| `t_ms` | integer (`long`) | Yes | Frame timestamp in milliseconds relative to clip start (`>= 0`). |
| `slot` | string | Yes | Canonical slot label (e.g., `"S1-07"`) declared in `clip.slots` for that `LOT` clip and belonging to the job's `parking_lot`. |
| `occupied` | boolean | Yes | Raw per-frame vehicle overlap decision (`coverage >= 0.50` in Colab). |
| `coverage` | number (`double`) | Yes | Intersection-over-slot-polygon-area ratio in `[0.0, 1.0]` (finite). |
| `embedding` | number[] \| null / omitted | No | Optional 512-dim appearance vector of the vehicle covering the slot. Included by `vision_core.py` when `occupied == true` for the first 5 consecutive occupied frames (`run[slot] <= 5`); omitted or `null` otherwise. When present, must match the job's uniform embedding dimension and be finite/non-zero. |

Example lines:
```json
{"clip":"lot_01","t_ms":1000,"slot":"S1-07","occupied":false,"coverage":0.0}
{"clip":"lot_01","t_ms":4000,"slot":"S1-07","occupied":true,"coverage":0.88,"embedding":[0.0312,-0.0145,...]}
```

### 4.5 Media Directories (`crops/`, `video/`)

- **`crops/<clip_id>_<t_ms>.jpg`**: JPEG crop of detected license plate region, served at `GET /media/{jobKey}/crops/<clip_id>_<t_ms>.jpg` (`GUARD`, `ADMIN`).
- **`video/<clip_id>.mp4`**: H.264 (`libx264`, `yuv420p`, `-an` muted, `-movflags +faststart`) browser-playable transcode of the source clip, served with HTTP `Range` support at `GET /media/{jobKey}/video/<clip_id>.mp4` (`GUARD`, `ADMIN`).

---

## 5. Canonical Shared Test Fixture (`sample_results/`)

All M2 (`ResultsArchive`, `PlateVoter`, `VehicleFingerprint`, `VehicleMatcher`), M6a (`pytest` notebook core), and M6b (`VisionImportService`, `ReplayEngine`) contract tests share the exact files under [`docs/contracts/sample_results/`](sample_results/):

| File | Purpose in Fixture | Expected Outcome in Tests |
|---|---|---|
| [`job.json`](sample_results/job.json) | Defines job `7f3c2a` (`entry_01`, `lot_01` with `S1-02` & `S1-07`, `exit_01`) | Parsed cleanly by both Python `vision_core.py` and Java `JobPackager` tests. |
| [`plate_reads.jsonl`](sample_results/plate_reads.jsonl) | 5 reads: `entry_01` has `ABC-123` (`0.93`), `ABC-123` (`0.89`), `A8C-123` (`0.61`); `exit_01` has `ABC-123` (`0.94`), `ABC-123` (`0.90`) | `PlateVoter` elects `ABC123` (entry avg `0.91 >= 0.80`, exit avg `0.92 >= 0.80`). |
| [`fingerprints.jsonl`](sample_results/fingerprints.jsonl) | 2 unit-normalized 512-dim embeddings (`entry_01`, `exit_01`) | `VehicleFingerprint` RI holds (`dim == 512`, `norm ≈ 1.0`). |
| [`occupancy.jsonl`](sample_results/occupancy.jsonl) | 10 rows (`t_ms` 0..4000 for `S1-02` & `S1-07`): `S1-07` becomes `occupied: true` at `2000, 3000, 4000` (`coverage: 0.84, 0.86, 0.88`) with matching 512-dim embeddings (`cos > 0.95` vs `entry_01`) | `OccupancyDebouncer` confirms `S1-07` `OCCUPIED` on the 3rd consecutive frame (`t_ms: 4000`); `VehicleMatcher` matches `entry_01` cleanly. |
| [`manifest.json`](sample_results/manifest.json) | `schema_version: 1`, `job_id: "7f3c2a"`, exact `counts` (`5, 2, 10`), exact lowercase SHA-256 hashes | Zipping `manifest.json` + the 3 `.jsonl` files passes `VisionImportService` checksum & schema validation (`TC-31`, `TC-32`). |

### Fixture SHA-256 Verification Reference

- `fingerprints.jsonl`: `e777b18e01a3404dec06c64148102aa2f672570853b8f316c5944d0ed3a51b90`
- `occupancy.jsonl`: `62c01d2ecdbd521ca334e82f58e4827775525b2d72008fae77e6dc7aa95d5d3f`
- `plate_reads.jsonl`: `923080916b05556d1128819f045c968088f8d11d7ba8dcadad63d81b27c182a1`
