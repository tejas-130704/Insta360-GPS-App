#!/usr/bin/env bash
set -euo pipefail

# Usage:
#   SERVICE_URL="https://...run.app" ./smoke_upload_verify.sh
# Optional env overrides:
#   EXPECTED_DB_NAME=survey360
#   SMOKE_PASSWORD='Pass@1234'
#   SMOKE_NAME='Smoke Tester'
#   SMOKE_AREA='SmokeArea'
#   SMOKE_DISTRICT='SmokeDistrict'
#   SMOKE_STATE='SmokeState'
#   SMOKE_PIN='123456'

SERVICE_URL="${SERVICE_URL:-}"
EXPECTED_DB_NAME="${EXPECTED_DB_NAME:-survey360}"
SMOKE_PASSWORD="${SMOKE_PASSWORD:-Pass@1234}"
SMOKE_NAME="${SMOKE_NAME:-Smoke Tester}"
SMOKE_AREA="${SMOKE_AREA:-SmokeArea}"
SMOKE_DISTRICT="${SMOKE_DISTRICT:-SmokeDistrict}"
SMOKE_STATE="${SMOKE_STATE:-SmokeState}"
SMOKE_PIN="${SMOKE_PIN:-123456}"

if [[ -z "$SERVICE_URL" ]]; then
  echo "ERROR: SERVICE_URL is required"
  echo "Example: SERVICE_URL='https://survey360-backend-xxxx.a.run.app' ./smoke_upload_verify.sh"
  exit 1
fi

WORKDIR="$(mktemp -d)"
trap 'rm -rf "$WORKDIR"' EXIT

json_get() {
  local file="$1"
  local key="$2"
  python3 - "$file" "$key" <<'PY'
import json
import sys

path, key = sys.argv[1], sys.argv[2]
try:
    with open(path, "r", encoding="utf-8") as fh:
        obj = json.load(fh)
except Exception:
    print("")
    raise SystemExit(0)

cur = obj
for part in key.split("."):
    if isinstance(cur, dict) and part in cur:
        cur = cur[part]
    else:
        print("")
        raise SystemExit(0)

if cur is None:
    print("")
elif isinstance(cur, bool):
    print("true" if cur else "false")
elif isinstance(cur, (dict, list)):
    print(json.dumps(cur, separators=(",", ":")))
else:
    print(str(cur))
PY
}

http_get_json() {
  local url="$1"
  local out="$2"
  local status
  status="$(curl -sS -o "$out" -w "%{http_code}" "$url")"
  echo "$status"
}

http_post_json() {
  local url="$1"
  local body="$2"
  local out="$3"
  local status
  status="$(curl -sS -o "$out" -w "%{http_code}" -X POST "$url" -H "Content-Type: application/json" -d "$body")"
  echo "$status"
}

echo "==> Health check"
HEALTH_JSON="$WORKDIR/health.json"
HEALTH_STATUS="$(http_get_json "$SERVICE_URL/health" "$HEALTH_JSON")"
if [[ "$HEALTH_STATUS" != "200" ]]; then
  echo "ERROR: /health returned HTTP $HEALTH_STATUS"
  echo "Body: $(<"$HEALTH_JSON")"
  exit 1
fi

HEALTH_DB="$(json_get "$HEALTH_JSON" "connected_database_name")"
HEALTH_ENGINE="$(json_get "$HEALTH_JSON" "database_engine")"
HEALTH_MATCH="$(json_get "$HEALTH_JSON" "database_name_matches_expected")"
echo "health.database_engine=$HEALTH_ENGINE"
echo "health.connected_database_name=$HEALTH_DB"
echo "health.database_name_matches_expected=${HEALTH_MATCH:-<null>}"

if [[ "$HEALTH_ENGINE" != "postgres" ]]; then
  echo "ERROR: Expected postgres engine, got '$HEALTH_ENGINE'"
  exit 1
fi
if [[ "$HEALTH_DB" != "$EXPECTED_DB_NAME" ]]; then
  echo "ERROR: Health DB mismatch. expected='$EXPECTED_DB_NAME' got='$HEALTH_DB'"
  exit 1
fi

NOW_EPOCH="$(date +%s)"
EMAIL="smoke_${NOW_EPOCH}@example.com"
CLIENT_UPLOAD_ID="smoke_${NOW_EPOCH}"
CAPTURED_AT="$(date '+%Y-%m-%d %H:%M:%S')"

echo "==> Signup/login for $EMAIL"
SIGNUP_JSON="$WORKDIR/signup.json"
SIGNUP_STATUS="$(http_post_json "$SERVICE_URL/auth/signup" "{\"name\":\"Smoke\",\"email\":\"$EMAIL\",\"password\":\"$SMOKE_PASSWORD\"}" "$SIGNUP_JSON")"
TOKEN="$(json_get "$SIGNUP_JSON" "token")"

if [[ "$SIGNUP_STATUS" != "200" || -z "$TOKEN" ]]; then
  LOGIN_JSON="$WORKDIR/login.json"
  LOGIN_STATUS="$(http_post_json "$SERVICE_URL/auth/login" "{\"email\":\"$EMAIL\",\"password\":\"$SMOKE_PASSWORD\"}" "$LOGIN_JSON")"
  if [[ "$LOGIN_STATUS" != "200" ]]; then
    echo "ERROR: Signup failed with HTTP $SIGNUP_STATUS and login failed with HTTP $LOGIN_STATUS"
    echo "signup.body: $(<"$SIGNUP_JSON")"
    echo "login.body: $(<"$LOGIN_JSON")"
    exit 1
  fi
  TOKEN="$(json_get "$LOGIN_JSON" "token")"
fi

if [[ -z "$TOKEN" ]]; then
  echo "ERROR: Token not found in auth response"
  exit 1
fi

echo "==> Upload recording metadata with clientUploadId=$CLIENT_UPLOAD_ID"
UPLOAD_JSON="$WORKDIR/upload.json"
UPLOAD_STATUS="$(
  curl -sS -o "$UPLOAD_JSON" -w "%{http_code}" -X POST "$SERVICE_URL/recordings/upload" \
    -F "token=$TOKEN" \
    -F "surveyorName=$SMOKE_NAME" \
    -F "areaName=$SMOKE_AREA" \
    -F "district=$SMOKE_DISTRICT" \
    -F "pinCode=$SMOKE_PIN" \
    -F "state=$SMOKE_STATE" \
    -F "capturedAt=$CAPTURED_AT" \
    -F "recordingLogicalName=smoke_recording.insv" \
    -F "cameraFileName=VID_SMOKE_001.insv" \
    -F "cameraFilePath=VID_SMOKE_001.insv" \
    -F "clientUploadId=$CLIENT_UPLOAD_ID" \
    -F 'gpsTrackJson=[{"latitude":12.9716,"longitude":77.5946,"capturedAtEpochMs":1710000000000}]' \
    -F 'gpsTrackRawJson=[{"latitude":12.9717,"longitude":77.5947,"capturedAtEpochMs":1710000000500}]' \
    -F 'imuTrackJson=[{"source":"PHONE","sensorType":"GYROSCOPE","x":0.1,"y":0.2,"z":0.3,"capturedAtEpochMs":1710000000000}]' \
    -F 'imuSummaryJson={"totalSamples":1,"phoneSamples":1,"cameraSamples":0}'
)"

if [[ "$UPLOAD_STATUS" != "200" ]]; then
  echo "ERROR: Upload failed with HTTP $UPLOAD_STATUS"
  echo "upload.body: $(<"$UPLOAD_JSON")"
  exit 1
fi

RECORDING_ID="$(json_get "$UPLOAD_JSON" "recordingId")"
UPLOAD_CLIENT_ID="$(json_get "$UPLOAD_JSON" "clientUploadId")"
UPLOAD_DB="$(json_get "$UPLOAD_JSON" "connectedDatabaseName")"
UPLOAD_ENGINE="$(json_get "$UPLOAD_JSON" "databaseEngine")"
UPLOAD_TX_ID="$(json_get "$UPLOAD_JSON" "databaseTxId")"

if [[ -z "$RECORDING_ID" ]]; then
  echo "ERROR: Upload response missing recordingId"
  echo "upload.body: $(<"$UPLOAD_JSON")"
  exit 1
fi

echo "upload.recordingId=$RECORDING_ID"
echo "upload.clientUploadId=$UPLOAD_CLIENT_ID"
echo "upload.databaseEngine=$UPLOAD_ENGINE"
echo "upload.connectedDatabaseName=$UPLOAD_DB"
echo "upload.databaseTxId=${UPLOAD_TX_ID:-<null>}"

if [[ "$UPLOAD_ENGINE" != "postgres" ]]; then
  echo "ERROR: Upload reported non-postgres engine '$UPLOAD_ENGINE'"
  exit 1
fi
if [[ "$UPLOAD_DB" != "$EXPECTED_DB_NAME" ]]; then
  echo "ERROR: Upload DB mismatch. expected='$EXPECTED_DB_NAME' got='$UPLOAD_DB'"
  exit 1
fi
if [[ "$UPLOAD_CLIENT_ID" != "$CLIENT_UPLOAD_ID" ]]; then
  echo "ERROR: Upload clientUploadId mismatch. expected='$CLIENT_UPLOAD_ID' got='$UPLOAD_CLIENT_ID'"
  exit 1
fi

echo "==> Verify upload by client_upload_id"
VERIFY_JSON="$WORKDIR/verify.json"
VERIFY_STATUS="$(
  curl -sS -o "$VERIFY_JSON" -w "%{http_code}" \
    -H "Authorization: Bearer $TOKEN" \
    "$SERVICE_URL/recordings/verify-upload?client_upload_id=$CLIENT_UPLOAD_ID"
)"
if [[ "$VERIFY_STATUS" != "200" ]]; then
  echo "ERROR: Verify endpoint failed with HTTP $VERIFY_STATUS"
  echo "verify.body: $(<"$VERIFY_JSON")"
  exit 1
fi

VERIFY_FOUND="$(json_get "$VERIFY_JSON" "found")"
VERIFY_RECORDING_ID="$(json_get "$VERIFY_JSON" "recordingId")"
VERIFY_CLIENT_ID="$(json_get "$VERIFY_JSON" "clientUploadId")"
VERIFY_DB="$(json_get "$VERIFY_JSON" "connectedDatabaseName")"
VERIFY_MATCH="$(json_get "$VERIFY_JSON" "databaseNameMatchesExpected")"

echo "verify.found=$VERIFY_FOUND"
echo "verify.recordingId=$VERIFY_RECORDING_ID"
echo "verify.clientUploadId=$VERIFY_CLIENT_ID"
echo "verify.connectedDatabaseName=$VERIFY_DB"
echo "verify.databaseNameMatchesExpected=$VERIFY_MATCH"

if [[ "$VERIFY_FOUND" != "true" ]]; then
  echo "ERROR: Verify endpoint did not find uploaded row"
  exit 1
fi
if [[ "$VERIFY_RECORDING_ID" != "$RECORDING_ID" ]]; then
  echo "ERROR: Verify recordingId mismatch. upload='$RECORDING_ID' verify='$VERIFY_RECORDING_ID'"
  exit 1
fi
if [[ "$VERIFY_CLIENT_ID" != "$CLIENT_UPLOAD_ID" ]]; then
  echo "ERROR: Verify clientUploadId mismatch. expected='$CLIENT_UPLOAD_ID' got='$VERIFY_CLIENT_ID'"
  exit 1
fi
if [[ "$VERIFY_DB" != "$EXPECTED_DB_NAME" ]]; then
  echo "ERROR: Verify DB mismatch. expected='$EXPECTED_DB_NAME' got='$VERIFY_DB'"
  exit 1
fi
if [[ "$VERIFY_MATCH" != "true" ]]; then
  echo "ERROR: Verify reported databaseNameMatchesExpected=$VERIFY_MATCH"
  exit 1
fi

echo "PASS: upload persisted and verified in expected database '$EXPECTED_DB_NAME'"
echo "PASS_DETAILS: recordingId=$RECORDING_ID clientUploadId=$CLIENT_UPLOAD_ID databaseTxId=${UPLOAD_TX_ID:-<null>}"
