# Survey 360 Backend

FastAPI service for auth and recording metadata uploads (GPS + IMU + camera metadata).

## Local run

```bash
cd backend
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
uvicorn app:app --host 0.0.0.0 --port 8000 --reload
```

Default local DB is SQLite (`survey360.db`).

## Current upload behavior (important for app compatibility)

- `POST /recordings/upload` accepts `multipart/form-data` and JSON body.
- App flow uses multipart text parts (`gpsTrackJson` = **filtered** track, optional `gpsTrackRawJson` = **raw** device samples, `imuTrackJson`, `imuSummaryJson`) and optional `file`.
- `capturedAt` must be formatted as `YYYY-MM-DD HH:MM:SS`.
- Upload can be metadata-only (`file = null`), which is required for current Android workflow.
- Multipart max part size is controlled by `MAX_MULTIPART_PART_SIZE_MB` (default `128`).
- Auth token can be sent as form field `token` (current app), or Authorization bearer token.
- Optional `clientUploadId` can be sent by app/client to stamp each upload with a stable identifier.
- Upload response now includes DB proof hints:
  - `databaseEngine`
  - `connectedDatabaseName`
  - `databaseTxId` (Postgres transaction id when available)

## Runtime schema updates

No manual SQL migration is required for current rollout.

On startup, the backend runs runtime-safe schema updates:

- Adds missing columns in `recordings`:
  - `recording_logical_name`
  - `camera_file_name`
  - `camera_file_path`
  - `gps_latitude`
  - `gps_longitude`
  - `gps_track_json` (filtered GPS JSON, same semantics as before)
  - `gps_track_raw_json` (optional raw GPS JSON from older unfiltered samples)
  - `imu_track_json`
  - `imu_summary_json`
- Ensures tables/indexes exist:
  - `recording_gps_points` (one row per **filtered** GPS sample)
  - `recording_gps_points_raw` (one row per **raw** GPS sample)
  - `recording_imu_samples`
  - IMU indexes on `recording_id` and `captured_at_epoch_ms`
  - Index on `recording_gps_points_raw(recording_id)`

`GET /recordings/for-processing` returns both `gpsTrackJson` (filtered) and `gpsTrackRawJson` (raw) when present.

This keeps existing data and old workflow intact while enabling new IMU fields.

## Production config

Use environment variables (Cloud Run / Secret Manager):

- `SECRET_KEY` - required in production
- `DATABASE_URL` - Cloud SQL/Postgres URL
- `TOKEN_EXPIRE_HOURS` - optional, default `48`
- `CORS_ORIGINS` - comma-separated origins or `*`
- `STORE_METADATA_FILES` - recommended `false` on Cloud Run
- `PROCESSING_API_KEY` - required for `/recordings/for-processing`
- `MAX_MULTIPART_PART_SIZE_MB` - multipart per-part limit, default `128`
- `METADATA_SIDECAR_MAX_FIELD_CHARS` - when `STORE_METADATA_FILES=true`, JSON sidecar omits embedding fields larger than this many characters (default `524288`); avoids a second peak copy of huge GPS/IMU JSON
- `UPLOAD_FILE_CHUNK_BYTES` - binary upload chunk size when streaming to disk (default `1048576`)
- `ALLOW_SQLITE_IN_CLOUD_RUN` - optional emergency override (`true`/`false`, default `false`); keep `false` in production
- `EXPECTED_DATABASE_NAME` - optional safety check (recommended `survey360`); backend fails startup if connected DB name differs

Postgres example (Cloud SQL Unix socket):

```text
postgresql+psycopg://USER:PASSWORD@/DB_NAME?host=/cloudsql/PROJECT:REGION:INSTANCE
```

If password contains special URL characters (`@`, `#`, `/`, etc.), percent-encode them (`@` -> `%40`, `#` -> `%23`).

### Important safety behavior

- On Cloud Run, backend now **fails fast** if `DATABASE_URL` is missing.
- On Cloud Run, backend also **refuses SQLite** by default (to prevent writing data to container-local ephemeral storage).
- `/health` now reports:
  - `database_engine` (`postgres` or `sqlite`)
  - `connected_database_name`
  - `running_on_cloud_run` (`true`/`false`)

This prevents a silent fallback that can cause uploads to return `200` while records are not persisted in Cloud SQL.

## Proof-based upload verification

Use this flow to prove a specific upload was persisted in the intended DB.

Or run the one-command smoke script:

```bash
cd backend
SERVICE_URL="https://your-cloud-run-url" EXPECTED_DB_NAME="survey360" bash ./smoke_upload_verify.sh
```

1) Generate a deterministic upload marker (client upload id):

```bash
CLIENT_UPLOAD_ID="smoke_$(date +%s)"
```

2) Upload with marker:

```bash
curl -sS -X POST "$SERVICE_URL/recordings/upload" \
  -F "token=$TOKEN" \
  -F "surveyorName=Smoke Tester" \
  -F "areaName=SmokeArea" \
  -F "district=SmokeDistrict" \
  -F "pinCode=123456" \
  -F "state=SmokeState" \
  -F "capturedAt=$(date '+%Y-%m-%d %H:%M:%S')" \
  -F "recordingLogicalName=smoke_recording.insv" \
  -F "cameraFileName=VID_SMOKE_001.insv" \
  -F "cameraFilePath=VID_SMOKE_001.insv" \
  -F "clientUploadId=$CLIENT_UPLOAD_ID" \
  -F 'gpsTrackJson=[{"latitude":12.9716,"longitude":77.5946,"capturedAtEpochMs":1710000000000}]' \
  -F 'gpsTrackRawJson=[{"latitude":12.9717,"longitude":77.5947,"capturedAtEpochMs":1710000000500}]' \
  -F 'imuTrackJson=[{"source":"PHONE","sensorType":"GYROSCOPE","x":0.1,"y":0.2,"z":0.3,"capturedAtEpochMs":1710000000000}]' \
  -F 'imuSummaryJson={"totalSamples":1,"phoneSamples":1,"cameraSamples":0}'
```

3) Verify from backend API using marker:

```bash
curl -sS "$SERVICE_URL/recordings/verify-upload?token=$TOKEN&client_upload_id=$CLIENT_UPLOAD_ID"
```

Expected key fields:

- `"found": true`
- `"connectedDatabaseName": "survey360"`
- `"databaseNameMatchesExpected": true`

## Fetch recordings for processing

`GET /recordings/for-processing` supports two modes (same API key header):

1) **By camera file names** (existing behavior, backward compatible):

```bash
curl -sS -H "X-Processing-API-Key: $PROCESSING_API_KEY" \
  "$SERVICE_URL/recordings/for-processing?camera_file_names=VID_20260306_142925_00_001.insv"
```

2) **By recent uploads** (new behavior):

```bash
curl -sS -H "X-Processing-API-Key: $PROCESSING_API_KEY" \
  "$SERVICE_URL/recordings/for-processing?recent_limit=50&recent_minutes=1440"
```

Notes:

- If `camera_file_names` is provided, API filters by those names.
- If `camera_file_names` is omitted, API returns most recent uploads (default `recent_limit=50`).
- Smoke-script uploads are included in recent mode because they set `cameraFileName`.
- `recent_limit` range: `1..500`; `recent_minutes` is optional and must be `>=1`.

## Safe deploy to GCP (without breaking current workflow)

### New GCP project (first deploy)

Target project:

```text
PROJECT_ID=drishti-s2p-app
REGION=asia-south1
SERVICE_URL=https://survey360-backend-h3zvuuu25q-el.a.run.app
```

**Manual (Console, one-time):**

1. **Billing** enabled on `drishti-s2p-app`.
2. `gcloud auth login` (+ `gcloud auth application-default login` if using ADC).
3. **Public Cloud Run access (required for Android app):** if deploy warns that IAM policy for `allUsers` failed, your **organization policy** blocks public invokers. An org admin must allow `allUsers` as `roles/run.invoker` on Cloud Run for this project (constraint `iam.allowedPolicyMemberDomains`), then run:

```bash
gcloud run services add-iam-policy-binding survey360-backend \
  --region=asia-south1 --project=drishti-s2p-app \
  --member=allUsers --role=roles/run.invoker
```

Until that is fixed, only authenticated GCP callers can reach the service (Android uploads will get **403**).

**Automated deploy (from `backend/`):**

```bash
export PROJECT_ID=drishti-s2p-app
export DB_PASSWORD="$(openssl rand -base64 24)"   # save this somewhere safe
bash ./deploy_gcp_project.sh
```

The script will:

- enable required APIs
- create Cloud SQL Postgres (`survey360-sql`) + database `survey360` if missing
- deploy Cloud Run `survey360-backend` with env vars (`DATABASE_URL`, `SECRET_KEY`, `PROCESSING_API_KEY`, …)
- write secrets to `backend/.deploy-secrets.env` (gitignored)
- set `sdkdemo2/gradle.properties` → `SURVEY_API_BASE_URL_RELEASE=<new Cloud Run URL>/`

Then rebuild the Android release APK:

```bash
cd ../sdkdemo2
./gradlew :app:assembleRelease
```

Smoke test after deploy:

```bash
source .deploy-secrets.env
curl -sS "$SERVICE_URL/health"
SERVICE_URL="$SERVICE_URL" bash ./smoke_upload_verify.sh
```

### Redeploy application code only (existing service)

Use this when Cloud Run, Cloud SQL, secrets, and environment variables are **already** configured and you only need to ship a new revision after changing files under `backend/` (for example `app.py`). This avoids accidentally replacing the whole env block or dropping the database connection.

1. **Confirm project and region** (must match the live service):

   ```bash
   gcloud config get-value project
   # Region: either set default or pass --region on every command
   export REGION="asia-south1"
   export SERVICE_NAME="survey360-backend"
   ```

2. **Deploy from `backend/` and preserve service configuration**

   ```bash
   cd backend
   gcloud run deploy "$SERVICE_NAME" --source . --region "$REGION"
   ```

   When you **omit** flags such as `--set-env-vars`, `--clear-env-vars`, `--memory`, `--add-cloudsql-instances`, and `--remove-cloudsql-instances`, Cloud Run keeps the **existing** revision settings for anything you do not specify. That is what you want for a routine code update.

3. **If you must change one environment variable**, use a targeted update so the rest stay intact:

   ```bash
   gcloud run services update "$SERVICE_NAME" --region "$REGION" --update-env-vars SOME_KEY=new_value
   ```

   **Do not** use `--set-env-vars` with only a few keys for a “small change”—on Cloud Run that replaces the **entire** environment variable set for the service and can drop `DATABASE_URL`, `SECRET_KEY`, or `PROCESSING_API_KEY` if you omit them.

4. **Verify** after deploy: run the post-deploy checks in §4 (`/health`, and optionally `smoke_upload_verify.sh`).

5. **Rollback** if the new revision misbehaves: see §5.

For traceability, deploy from a committed revision or tag; avoid one-off edits on a laptop that are not in source control.

### 1) Set environment variables

```bash
export PROJECT_ID="survey360-488820"
export REGION="asia-south1"
export SERVICE_NAME="survey360-backend"
export CLOUDSQL_INSTANCE="survey360-sql"
export DB_NAME="survey360"
export DB_USER="s2p_robotics"
export DB_PASSWORD="Av%40dha%232021"
export SECRET_KEY=$(openssl rand -hex 32)
export PROCESSING_API_KEY="F-ndTtIM488UqFMKtoYJTwVeHAq8LbnMaruErsLv4Bs"
```

Build DB URL from environment variables:

```bash
export DATABASE_URL="postgresql+psycopg://${DB_USER}:${DB_PASSWORD}@/${DB_NAME}?host=/cloudsql/${PROJECT_ID}:${REGION}:${CLOUDSQL_INSTANCE}"
```

### 2) Prerequisites

```bash
gcloud config set project "$PROJECT_ID"
gcloud services enable run.googleapis.com sqladmin.googleapis.com cloudbuild.googleapis.com secretmanager.googleapis.com artifactregistry.googleapis.com
```

### 3) Deploy backend revision

**Memory:** Cloud Run defaults to **512 MiB**, which is too low for typical `/recordings/upload` traffic (multipart bodies of ~10–25 MB plus Python parsing and DB work often exceed 512 MiB RSS). Use **at least** `--memory 1Gi` (use `2Gi` if many clients upload concurrently on the same instance).

From `backend/`:

```bash
gcloud run deploy "$SERVICE_NAME" \
  --source . \
  --region "$REGION" \
  --memory 1Gi \
  --allow-unauthenticated \
  --add-cloudsql-instances "${PROJECT_ID}:${REGION}:${CLOUDSQL_INSTANCE}" \
  --set-env-vars TOKEN_EXPIRE_HOURS=48,CORS_ORIGINS=*,STORE_METADATA_FILES=false,MAX_MULTIPART_PART_SIZE_MB=128 \
  --set-env-vars DATABASE_URL="${DATABASE_URL}" \
  --set-env-vars SECRET_KEY="${SECRET_KEY}" \
  --set-env-vars PROCESSING_API_KEY="${PROCESSING_API_KEY}"
```

### 4) Post-deploy smoke test

```bash
SERVICE_URL="$(gcloud run services describe "$SERVICE_NAME" --region "$REGION" --format='value(status.url)')"
echo "$SERVICE_URL"
curl -sS "$SERVICE_URL/health"
```

Expected health response should include:

- `"service": "survey360-backend"`
- `"database": "ok"`
- `"database_engine": "postgres"`
- `"connected_database_name": "survey360"`
- `"running_on_cloud_run": true`
- `"schema_initialized": true`

If `/recordings/upload` returns `200` but expected rows are missing, check these first:

- Cloud Run revision in logs (all uploads should hit current revision).
- `/health` values above, especially `connected_database_name`.
- Cloud SQL query target DB/schema (`survey360.public.recordings`).

Then perform one real upload from app (metadata-only flow is enough) and verify:

- `POST /recordings/upload` returns `200`
- no `Part exceeded maximum size` error
- row appears in `recordings` with IMU/GPS JSON fields populated
- `/recordings/verify-upload` returns `found=true` for that `clientUploadId`

### 5) Rollback plan (if needed)

If a new revision behaves unexpectedly, route traffic back to previous Cloud Run revision.
Because schema updates are additive/non-destructive, rollback should not break existing data.