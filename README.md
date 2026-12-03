# Survey 360 Android + Backend

This repo contains:

- `sdkdemo2/` - Android app (Insta360 SDK integration + survey workflow)
- `backend/` - FastAPI backend (auth + recording metadata + GPS track ingestion)

## Android distribution notes

API URLs are now build-config based:

- `SURVEY_API_BASE_URL_DEBUG` in `sdkdemo2/gradle.properties`
- `SURVEY_API_BASE_URL_RELEASE` in `sdkdemo2/gradle.properties`

Before release APK build, set:

```properties
SURVEY_API_BASE_URL_RELEASE=https://<your-cloud-run-url>/
```

Then build signed release APK:

```bash
cd sdkdemo2
./gradlew :app:assembleRelease
```

## Backend deployment

See `backend/README.md` for local run and Cloud Run + Cloud SQL deployment.

**GCP backend:** `drishti-s2p-app` — `https://survey360-backend-h3zvuuu25q-el.a.run.app/` (see `backend/README.md` for deploy and org-policy notes).

## GPS + IMU rollout notes

- Deploy backend changes first so `/recordings/upload` accepts optional IMU fields (`imuTrackJson`, `imuSummaryJson`).
- After backend rollout, release Android app update with:
  - source-side online GPS filtering,
  - phone IMU capture + Kalman smoothing,
  - camera IMU adapter plumbing (ready for SDK callbacks),
  - dashboard overlay for recording time and distance.

Suggested field validation matrix before full rollout:

- Stationary capture (low movement, low noise baseline).
- Walking capture (moderate movement with turns).
- Vehicle capture (high-speed segments).
- Weak GPS signal area (urban canyon / intermittent fixes).
# Insta360-GPS-App
