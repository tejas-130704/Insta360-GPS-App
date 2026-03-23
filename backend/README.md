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
- App flow uses multipart text parts (`gpsTrackJson`, `imuTrackJson`, `imuSummaryJson`) and optional `file`.
- `capturedAt` must be formatted as `YYYY-MM-DD HH:MM:SS`.
- Upload can be metadata-only (`file = null`), which is required for current Android workflow.
- Multipart max part size is controlled by `MAX_MULTIPART_PART_SIZE_MB` (default `128`).
- Auth token can be sent as form field `token` (current app), or Authorization bearer token.

## Runtime schema updates

No manual SQL migration is required for current rollout.

On startup, the backend runs runtime-safe schema updates:

- Adds missing columns in `recordings`:
  - `recording_logical_name`
  - `camera_file_name`
  - `camera_file_path`
  - `gps_latitude`
  - `gps_longitude`
  - `gps_track_json`
  - `imu_track_json`
  - `imu_summary_json`
- Ensures tables/indexes exist:
  - `recording_gps_points`
  - `recording_imu_samples`
  - IMU indexes on `recording_id` and `captured_at_epoch_ms`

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

Postgres example (Cloud SQL Unix socket):

```text
postgresql+psycopg://USER:PASSWORD@/DB_NAME?host=/cloudsql/PROJECT:REGION:INSTANCE
```

If password contains special URL characters (`@`, `#`, `/`, etc.), percent-encode them (`@` -> `%40`, `#` -> `%23`).

## Safe deploy to GCP (without breaking current workflow)

### 1) Set environment variables

```bash
export PROJECT_ID="your-gcp-project-id"
export REGION="your-region"
export SERVICE_NAME="survey360-backend"
export CLOUDSQL_INSTANCE="survey360-sql"
export DB_NAME="survey360"
export DB_USER="s2p_robotics"
export DB_PASSWORD="your-db-password"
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

From `backend/`:

```bash
gcloud run deploy "$SERVICE_NAME" \
  --source . \
  --region "$REGION" \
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
- `"schema_initialized": true`

Then perform one real upload from app (metadata-only flow is enough) and verify:

- `POST /recordings/upload` returns `200`
- no `Part exceeded maximum size` error
- row appears in `recordings` with IMU/GPS JSON fields populated

### 5) Rollback plan (if needed)

If a new revision behaves unexpectedly, route traffic back to previous Cloud Run revision.
Because schema updates are additive/non-destructive, rollback should not break existing data.