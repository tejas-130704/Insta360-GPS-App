# Survey 360 Android + Backend

This repository now includes:

- `sdkdemo2/`: Android app with Survey 360 workflow built on Insta360 Android SDK
- `backend/`: FastAPI server for auth + recording upload metadata/file persistence

## Android flow implemented

1. Login / Sign-up
2. Greeting + camera connect (WiFi / Bluetooth)
3. Camera/GPS status + survey list + create survey
4. Survey dashboard with live Insta360 feed and recording controls
5. Manage recordings (upload/delete)

## Notes

- Recording metadata is stored locally in Room DB.
- On stop recording, a survey-area incremental recording name is generated.
- Upload uses backend endpoint with surveyor + area + district + pin code + state + capture time.
- If camera WiFi path affects internet, app shows network hint to switch/use mobile data before upload.
