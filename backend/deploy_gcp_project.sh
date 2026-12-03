#!/usr/bin/env bash
# First-time (or full) Survey 360 backend deploy to a GCP project.
#
# Prerequisites (manual, one-time in Google Cloud Console):
#   1. Billing enabled and OPEN on the target project
#   2. gcloud logged in: gcloud auth login
#   3. Set DB_PASSWORD (and optionally other vars) before running
#
# Usage:
#   cd backend
#   export PROJECT_ID=drishti-s2p-app
#   export DB_PASSWORD='your-strong-db-password'
#   bash ./deploy_gcp_project.sh
#
# Optional overrides:
#   REGION, SERVICE_NAME, CLOUDSQL_INSTANCE, DB_NAME, DB_USER,
#   SECRET_KEY, PROCESSING_API_KEY, SKIP_SQL_CREATE=true

set -euo pipefail

PROJECT_ID="${PROJECT_ID:-drishti-s2p-app}"
REGION="${REGION:-asia-south1}"
SERVICE_NAME="${SERVICE_NAME:-survey360-backend}"
CLOUDSQL_INSTANCE="${CLOUDSQL_INSTANCE:-survey360-sql}"
VPC_CONNECTOR="${VPC_CONNECTOR:-survey360-vpc-connector}"
VPC_CONNECTOR_RANGE="${VPC_CONNECTOR_RANGE:-10.8.0.0/28}"
DB_NAME="${DB_NAME:-survey360}"
DB_USER="${DB_USER:-survey360_app}"
GRADLE_PROPS="${GRADLE_PROPS:-../sdkdemo2/gradle.properties}"
SECRETS_FILE="${SECRETS_FILE:-.deploy-secrets.env}"

require_cmd() {
  command -v "$1" >/dev/null 2>&1 || { echo "ERROR: missing command: $1"; exit 1; }
}

urlencode() {
  python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$1"
}

check_billing() {
  local enabled
  enabled="$(gcloud beta billing projects describe "$PROJECT_ID" --format='value(billingEnabled)' 2>/dev/null || echo false)"
  if [[ "$enabled" != "True" && "$enabled" != "true" ]]; then
    echo "ERROR: Billing is not enabled/open on project '$PROJECT_ID'."
    echo "Fix in Console: Billing -> Link a billing account (account must be active/open)."
    echo "Then re-run: bash ./deploy_gcp_project.sh"
    exit 1
  fi
}

ensure_private_sql_networking() {
  # Org policies may block public Cloud SQL IPs; use private IP + Serverless VPC Access.
  local peering_range="google-managed-services-default"
  if ! gcloud compute addresses describe "$peering_range" --global --project="$PROJECT_ID" >/dev/null 2>&1; then
    echo "==> Allocating VPC peering range for Cloud SQL private IP..."
    gcloud compute addresses create "$peering_range" \
      --global \
      --purpose=VPC_PEERING \
      --prefix-length=16 \
      --network=default \
      --project="$PROJECT_ID" \
      --quiet
  fi
  echo "==> Connecting servicenetworking peering (idempotent)..."
  gcloud services vpc-peerings connect \
    --service=servicenetworking.googleapis.com \
    --ranges="$peering_range" \
    --network=default \
    --project="$PROJECT_ID" \
    --quiet 2>/dev/null || true
}

ensure_vpc_connector() {
  if gcloud compute networks vpc-access connectors describe "$VPC_CONNECTOR" \
    --region="$REGION" --project="$PROJECT_ID" >/dev/null 2>&1; then
    echo "==> VPC connector '$VPC_CONNECTOR' already exists"
    return
  fi
  echo "==> Creating VPC connector '$VPC_CONNECTOR' (may take a few minutes)..."
  gcloud compute networks vpc-access connectors create "$VPC_CONNECTOR" \
    --region="$REGION" \
    --network=default \
    --range="$VPC_CONNECTOR_RANGE" \
    --min-instances=2 \
    --max-instances=3 \
    --project="$PROJECT_ID" \
    --quiet
}

require_cmd gcloud
require_cmd python3
require_cmd openssl
require_cmd curl

if [[ -z "${DB_PASSWORD:-}" ]]; then
  echo "ERROR: Set DB_PASSWORD before running (used for Cloud SQL app user)."
  echo "Example: export DB_PASSWORD='$(openssl rand -base64 24)'"
  exit 1
fi

SECRET_KEY="${SECRET_KEY:-$(openssl rand -hex 32)}"
PROCESSING_API_KEY="${PROCESSING_API_KEY:-$(openssl rand -base64 32 | tr -d '/+=' | head -c 43)}"
SQL_ROOT_PASSWORD="${SQL_ROOT_PASSWORD:-$(openssl rand -base64 24)}"

echo "==> Project: $PROJECT_ID  Region: $REGION"
gcloud config set project "$PROJECT_ID" >/dev/null
check_billing

echo "==> Enabling APIs..."
gcloud services enable \
  run.googleapis.com \
  sqladmin.googleapis.com \
  cloudbuild.googleapis.com \
  artifactregistry.googleapis.com \
  secretmanager.googleapis.com \
  compute.googleapis.com \
  servicenetworking.googleapis.com \
  vpcaccess.googleapis.com \
  --project="$PROJECT_ID"

ensure_private_sql_networking
ensure_vpc_connector

if [[ "${SKIP_SQL_CREATE:-false}" != "true" ]]; then
  if ! gcloud sql instances describe "$CLOUDSQL_INSTANCE" --project="$PROJECT_ID" >/dev/null 2>&1; then
    echo "==> Creating Cloud SQL instance '$CLOUDSQL_INSTANCE' (private IP only; may take several minutes)..."
    gcloud sql instances create "$CLOUDSQL_INSTANCE" \
      --project="$PROJECT_ID" \
      --database-version=POSTGRES_15 \
      --tier=db-f1-micro \
      --region="$REGION" \
      --network=default \
      --no-assign-ip \
      --root-password="$SQL_ROOT_PASSWORD" \
      --storage-auto-increase \
      --quiet
  else
    echo "==> Cloud SQL instance '$CLOUDSQL_INSTANCE' already exists"
  fi
else
  echo "==> Skipping Cloud SQL create (SKIP_SQL_CREATE=true)"
fi

if ! gcloud sql databases describe "$DB_NAME" --instance="$CLOUDSQL_INSTANCE" --project="$PROJECT_ID" >/dev/null 2>&1; then
  echo "==> Creating database '$DB_NAME'..."
  gcloud sql databases create "$DB_NAME" --instance="$CLOUDSQL_INSTANCE" --project="$PROJECT_ID" --quiet
fi

if ! gcloud sql users list --instance="$CLOUDSQL_INSTANCE" --project="$PROJECT_ID" --format='value(name)' | grep -qx "$DB_USER"; then
  echo "==> Creating database user '$DB_USER'..."
  gcloud sql users create "$DB_USER" --instance="$CLOUDSQL_INSTANCE" --project="$PROJECT_ID" --password="$DB_PASSWORD" --quiet
else
  echo "==> Updating password for user '$DB_USER'..."
  gcloud sql users set-password "$DB_USER" --instance="$CLOUDSQL_INSTANCE" --project="$PROJECT_ID" --password="$DB_PASSWORD" --quiet
fi

ENCODED_PASSWORD="$(urlencode "$DB_PASSWORD")"
DATABASE_URL="postgresql+psycopg://${DB_USER}:${ENCODED_PASSWORD}@/${DB_NAME}?host=/cloudsql/${PROJECT_ID}:${REGION}:${CLOUDSQL_INSTANCE}"

echo "==> Deploying Cloud Run service '$SERVICE_NAME'..."
gcloud run deploy "$SERVICE_NAME" \
  --source . \
  --project="$PROJECT_ID" \
  --region="$REGION" \
  --memory=1Gi \
  --allow-unauthenticated \
  --vpc-connector="$VPC_CONNECTOR" \
  --vpc-egress=private-ranges-only \
  --add-cloudsql-instances="${PROJECT_ID}:${REGION}:${CLOUDSQL_INSTANCE}" \
  --set-env-vars="TOKEN_EXPIRE_HOURS=48,CORS_ORIGINS=*,STORE_METADATA_FILES=false,MAX_MULTIPART_PART_SIZE_MB=128,EXPECTED_DATABASE_NAME=${DB_NAME}" \
  --set-env-vars="DATABASE_URL=${DATABASE_URL}" \
  --set-env-vars="SECRET_KEY=${SECRET_KEY}" \
  --set-env-vars="PROCESSING_API_KEY=${PROCESSING_API_KEY}" \
  --quiet

SERVICE_URL="$(gcloud run services describe "$SERVICE_NAME" --project="$PROJECT_ID" --region="$REGION" --format='value(status.url)')"
API_BASE_URL="${SERVICE_URL}/"

echo "==> Health check..."
if curl -fsS "$SERVICE_URL/health" | python3 -m json.tool; then
  :
else
  echo "WARN: Public /health returned non-200. Trying authenticated probe..."
  if ID_TOKEN="$(gcloud auth print-identity-token 2>/dev/null)"; then
    curl -fsS -H "Authorization: Bearer $ID_TOKEN" "$SERVICE_URL/health" | python3 -m json.tool
    echo ""
    echo "WARN: Backend is healthy but not publicly invokable."
    echo "      Your org policy may block 'allUsers' on Cloud Run."
    echo "      Ask an org admin to allow public invoker on this service, then run:"
    echo "        gcloud run services add-iam-policy-binding $SERVICE_NAME --region=$REGION --member=allUsers --role=roles/run.invoker"
  else
    echo "ERROR: Health check failed (public and authenticated)."
    exit 1
  fi
fi

cat >"$SECRETS_FILE" <<EOF
# Generated by deploy_gcp_project.sh — keep private, do not commit.
PROJECT_ID=$PROJECT_ID
REGION=$REGION
SERVICE_NAME=$SERVICE_NAME
SERVICE_URL=$SERVICE_URL
API_BASE_URL=$API_BASE_URL
DB_NAME=$DB_NAME
DB_USER=$DB_USER
PROCESSING_API_KEY=$PROCESSING_API_KEY
SECRET_KEY=$SECRET_KEY
SQL_ROOT_PASSWORD=$SQL_ROOT_PASSWORD
EOF
chmod 600 "$SECRETS_FILE"

if [[ -f "$GRADLE_PROPS" ]]; then
  echo "==> Updating Android release API URL in $GRADLE_PROPS"
  if grep -q '^SURVEY_API_BASE_URL_RELEASE=' "$GRADLE_PROPS"; then
    sed -i "s|^SURVEY_API_BASE_URL_RELEASE=.*|SURVEY_API_BASE_URL_RELEASE=${API_BASE_URL}|" "$GRADLE_PROPS"
  else
    echo "SURVEY_API_BASE_URL_RELEASE=${API_BASE_URL}" >>"$GRADLE_PROPS"
  fi
fi

echo ""
echo "Deploy complete."
echo "  Service URL:     $SERVICE_URL"
echo "  Android release: $API_BASE_URL"
echo "  Secrets saved:   $SECRETS_FILE"
echo ""
echo "Next: rebuild release APK from sdkdemo2:"
echo "  cd ../sdkdemo2 && ./gradlew :app:assembleRelease"
