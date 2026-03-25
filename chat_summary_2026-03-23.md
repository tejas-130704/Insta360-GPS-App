# Survey360 Upload + Backend Investigation Summary (2026-03-23)

*Last updated: 2026-03-23 (follow-up: DB verification, processing API, raw/filtered GPS)*

## Context
- App captures Insta360 video + GPS + Phone IMU + Camera IMU.
- Upload target is backend endpoint: `POST /recordings/upload`.
- Multiple production checks were done using Cloud Run logs and manual smoke uploads.

## Main Issues Observed
- Upload failures with `400 Part exceeded maximum size of 1024KB` after IMU integration.
- Slow upload behavior (about 40s for ~5 min recording), but eventually successful.
- Intermittent reporting mismatch: API returns `200` for uploads, but DB checks seemed to show fewer rows than expected.
- **Follow-up:** Concern that data was not landing in the intended database; **Cloud SQL Studio** sometimes showed no rows while the API could fetch recordings correctly.

## Root Causes Identified
1. **Multipart part-size limit exceeded**
   - IMU JSON payload became large (many samples + verbose keys).
   - FastAPI/Starlette rejected large multipart text parts before endpoint business logic.

2. **Operational risk on DB targeting**
   - Backend originally allowed fallback to SQLite when `DATABASE_URL` was absent/misconfigured.
   - This can cause successful API responses while data is not in intended Cloud SQL DB.

3. **Cloud SQL Studio “empty” views (operational, not data loss)**
   - If Studio connects to the **wrong database** (e.g. default `postgres` vs app DB `survey360`), wrong **schema** (`search_path`), or a user **without SELECT** on `public.recordings`, the UI looks empty even though the app/API use the correct DB.
   - Always confirm with: `SELECT current_database(), current_schema();` and query `public.recordings` explicitly.

## Key Fixes Applied (original rollout)

### Backend
- `POST /recordings/upload` switched to robust request parsing (multipart + JSON compatibility).
- Multipart per-part limit made configurable via `MAX_MULTIPART_PART_SIZE_MB`.
- Default multipart limit increased to `128 MB`.
- Added Cloud Run safety guards:
  - fail startup if `DATABASE_URL` missing on Cloud Run
  - refuse SQLite on Cloud Run unless explicit override
- Added DB diagnostics:
  - startup logs show DB engine/target (password masked)
  - `/health` includes `database_engine`, `running_on_cloud_run`, `connected_database_name`, `expected_database_name`, `database_name_matches_expected` (when `EXPECTED_DATABASE_NAME` is set)
- Added optional strict DB target check:
  - `EXPECTED_DATABASE_NAME` (fails startup if connected DB differs)
- Added upload persistence log entry after DB commit.

### Android App
- Reduced sensor payload pressure:
  - IMU/GPS sampling capped to `50 Hz`
  - dropped magnetometer (kept accel + gyro)
- UX improvements:
  - upload spinner per recording item
  - upload/delete disabled while that item is uploading
- Dashboard improvements:
  - distance display switches to km after `500 m`
  - added stationary drift suppression in online GPS filter (`stationaryHoldRadiusM`)

## Follow-up: Robust upload → DB verification

To prove each upload hits the intended database end-to-end:

- **`clientUploadId`** (optional on upload; auto-generated if omitted) is stored on the recording.
- **`GET /recordings/verify-upload`** (auth: `token` query or `Authorization: Bearer`) confirms `found`, `recordingId`, and DB identity fields.
- Upload response includes **`clientUploadId`**, **`databaseEngine`**, **`connectedDatabaseName`**, **`databaseTxId`** (Postgres when available).
- **`backend/smoke_upload_verify.sh`**: one script checks `/health`, signup/login, upload with marker, and verify endpoint; fails if DB name/engine do not match expectations.

Run (example):
```bash
cd backend
SERVICE_URL="https://<cloud-run-url>" EXPECTED_DB_NAME="survey360" bash ./smoke_upload_verify.sh
```

## Follow-up: `/recordings/for-processing` (processing pipeline)

- **Backward compatible:** `?camera_file_names=VID_....insv` (comma-separated) unchanged.
- **New:** omit `camera_file_names` and use **`recent_limit`** (default 50, max 500) and optional **`recent_minutes`** to fetch recent uploads (e.g. smoke tests with `VID_SMOKE_001.insv`).
- Header: **`X-Processing-API-Key`** (must match server `PROCESSING_API_KEY`).

## Follow-up: GPS — raw vs filtered (storage model)

**Why static recordings can show ~1 GPS point:** `OnlineGpsFilter` commits a new point only when movement exceeds **`stationaryHoldRadiusM`** (~2.5 m); standing still yields very few points. Older builds without this filter had denser tracks.

**How GPS is stored (backend):**

| Layer | Filtered (existing semantics) | Raw (added) |
|--------|-------------------------------|-------------|
| `recordings` row | `gps_track_json` | `gps_track_raw_json` (optional) |
| Normalized points | `recording_gps_points` | `recording_gps_points_raw` |

- **`gps_track_json`** = filtered track sent by the app (same as before).
- **`gpsTrackRawJson`** multipart field = optional raw array from the device; parsed into **`recording_gps_points_raw`**.
- **`GET /recordings/for-processing`** returns **`gpsTrackJson`** and **`gpsTrackRawJson`** when present.

**Android:** Room **v5** adds **`recording_gps_points_raw`**; dashboard appends every **`LiveGpsTracker`** sample to **`liveGpsPointsRaw`**, filtered output to **`liveGpsPoints`**; both persist locally and upload when non-empty. Older app versions that omit raw fields remain supported.

## README / Deployment Updates
- Backend README: deploy env vars, health checks, proof-based verification, processing API modes, GPS raw/filtered schema notes.
- Smoke script includes sample **`gpsTrackRawJson`** alongside **`gpsTrackJson`** for end-to-end checks.

## Validation Evidence
- Repeated smoke uploads returned increasing `recordingId` values:
  - `121, 122, 123, ... 132` (sequential increments seen in terminal outputs)
- Cloud logs showed `POST /recordings/upload` returning `200` on active revisions.
- Cloud SQL logs showed activity on `survey360` tables (including `recording_imu_samples` vacuum entries).

## Useful Smoke Commands
- Signup/login + upload test command was used multiple times.
- Expected success response format (extended):
  - `{"recordingId": <int>, "remotePath": "...", "uploadedAt": "...", "clientUploadId": "...", "databaseEngine": "...", ...}`

## Current Recommendation
1. Deploy latest backend revision with:
   - `DATABASE_URL` set correctly
   - `EXPECTED_DATABASE_NAME=survey360`
   - `MAX_MULTIPART_PART_SIZE_MB=128` (or higher if needed)
2. Verify `/health` reports:
   - `database = ok`
   - `database_engine = postgres`
   - `running_on_cloud_run = true`
   - `connected_database_name = survey360`
   - `database_name_matches_expected = true` (when `EXPECTED_DATABASE_NAME` is set)
3. Run **`smoke_upload_verify.sh`** after deploy.
4. If API returns `200` but Studio looks empty, validate Studio **database name**, **schema**, and **user privileges** — not necessarily missing writes.

## Notes
- Rotating `SECRET_KEY` is safe for data integrity, but invalidates existing JWT sessions.
- `PROCESSING_API_KEY` should be a long random secret and must match caller header `X-Processing-API-Key`.
- Default Postgres database name **`postgres`** often exists on the same instance as **`survey360`**; picking the wrong DB in Studio is a common source of confusion.
