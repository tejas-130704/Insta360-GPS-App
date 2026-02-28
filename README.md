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

See `backend/README.md` for local run and Cloud Run + Cloud SQL deployment steps.
