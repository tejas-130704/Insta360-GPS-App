# Survey 360 Backend

FastAPI service for auth and recording metadata uploads.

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

## Production config

Use environment variables (Cloud Run/Secret Manager):

- `SECRET_KEY` - required in production
- `DATABASE_URL` - Cloud SQL/Postgres URL
- `TOKEN_EXPIRE_HOURS` - optional (default `48`)
- `CORS_ORIGINS` - comma-separated origins or `*`
- `STORE_METADATA_FILES` - `false` recommended on Cloud Run
- `PROCESSING_API_KEY` - required for `/recordings/for-processing`

Postgres example (Cloud SQL Unix socket):

```text
postgresql+psycopg://USER:PASSWORD@/DB_NAME?host=/cloudsql/PROJECT:REGION:INSTANCE
```

**Note:** If the password contains special URL characters (`@`, `#`, `/`, etc.), they must be percent-encoded (e.g. `@` → `%40`, `#` → `%23`).

## Deploy to GCP (Cloud Run + Cloud SQL)

From repo root:

```bash
gcloud config set project <PROJECT_ID>
gcloud services enable run.googleapis.com sqladmin.googleapis.com cloudbuild.googleapis.com secretmanager.googleapis.com artifactregistry.googleapis.com
```

Create Cloud SQL:

```bash
gcloud sql instances create survey360-sql --database-version=POSTGRES_15 --cpu=1 --memory=3840MB --region=<REGION>
gcloud sql databases create survey360 --instance=survey360-sql
gcloud sql users create survey360_user --instance=survey360-sql --password='<STRONG_PASSWORD>'
```

Deploy backend:

```bash
cd backend
gcloud run deploy survey360-backend \
  --source . \
  --region <REGION> \
  --allow-unauthenticated \
  --add-cloudsql-instances <PROJECT_ID>:<REGION>:survey360-sql \
  --set-env-vars TOKEN_EXPIRE_HOURS=48,CORS_ORIGINS=*,STORE_METADATA_FILES=false \
  --set-env-vars DATABASE_URL='postgresql+psycopg://survey360_user:<STRONG_PASSWORD>@/survey360?host=/cloudsql/<PROJECT_ID>:<REGION>:survey360-sql' \
  --set-env-vars SECRET_KEY='<LONG_RANDOM_SECRET>' \
  --set-env-vars PROCESSING_API_KEY='<PROCESSING_API_KEY>'
```

Get URL:

```bash
gcloud run services describe survey360-backend --region <REGION> --format='value(status.url)'
```
