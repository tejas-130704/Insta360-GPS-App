# Survey app upload error investigation
_Exported on 23/03/2026 at 18:51:49 GMT+5:30 from Cursor (2.6.20)_

---

**User**

The current directory contains the code for our survey app and its supporting backend.

Previously, the app was supposed to capture insta360 videos along with live gps coordinates and upload metadata along with GPS recordings to the cloud backend.

I made few changes in the code with my previous chat with cursor agent to record android device IMU and camera IMU recordings along with gps and 360 videos and upload the metadata along with GPS + Phone IMU + Camera IMU to the backend. 

I was testing the app in local environment before updating the cloud server. I can check the health of the backend from the android device's browser by hitting /health endpoint, but while trying to upload the recording from the app, I get 400 error.

@/home/s2p/.cursor/projects/home-s2p-survey360/terminals/1.txt:24-48  are the terminal logs from local server. Figure out the root cause of the issue and resolve it properly.

---

**Cursor**

I’ll trace the `/recordings/upload` request path in the backend and compare it against what the Android app now sends (GPS + phone IMU + camera IMU), then patch whichever side has the schema/field mismatch causing the `400`. I’ll validate with a local request after the fix.

I found the backend upload contract; next I’m checking the Android client’s multipart field names and `capturedAt` formatting to pinpoint the mismatch producing the `400`.

I found a likely culprit: multipart text part size limits in FastAPI/Starlette can trigger `400` once IMU JSON gets large. I’ll quickly reproduce this against your running local backend to confirm before patching.

Root cause is confirmed: Android uses multipart form-data, and your IMU JSON part is now >1MB, so Starlette rejects it before your endpoint logic with `400 {"detail":"Part exceeded maximum size of 1024KB."}`. I’m now patching the backend upload handler to parse multipart with a larger configurable part-size limit and keep compatibility with existing app requests.

I’ve applied the backend fix and restarted a local instance; I’m now re-running the same large multipart IMU upload to verify the `400` is gone.

Root cause is the backend’s multipart parser limit, not connectivity/auth.

Your Android upload uses `multipart/form-data` for metadata. After adding IMU tracks, the `imuTrackJson` field becomes large (>1 MB), and Starlette rejects the request before endpoint logic runs, returning:

- `400 {"detail":"Part exceeded maximum size of 1024KB."}`

I reproduced this locally with a large multipart `imuTrackJson` and got the same `400`, then verified success after the fix.

### What I changed

- Updated `backend/app.py` so `POST /recordings/upload` parses multipart manually with a higher configurable part size.
- Added env config:
  - `MAX_MULTIPART_PART_SIZE_MB` (default `16`)
- Kept backward compatibility with current app behavior and also supports JSON-body metadata uploads.
- Added the new env var to `backend/README.md`.

Key logic now:

```484:525:backend/app.py
@app.post("/recordings/upload", response_model=UploadResponse)
async def upload_recording(
    request: Request,
    db: Session = Depends(db_session),
    credentials: Optional[HTTPAuthorizationCredentials] = Depends(auth_scheme),
):
    payload: dict[str, Any] = {}
    file: Optional[UploadFile] = None
    content_type = (request.headers.get("content-type") or "").lower()
    if "application/json" in content_type:
        try:
            body = await request.json()
        except Exception:
            raise HTTPException(status_code=400, detail="Invalid JSON body")
        if isinstance(body, dict):
            payload = body
    else:
        try:
            form = await request.form(max_part_size=MAX_MULTIPART_PART_SIZE_BYTES)
        except TypeError:
            form = await request.form()
```

And config:

```27:31:backend/app.py
STORE_METADATA_FILES = os.getenv("STORE_METADATA_FILES", "true").lower() == "true"
PROCESSING_API_KEY = os.getenv("PROCESSING_API_KEY", "")
MAX_MULTIPART_PART_SIZE_MB = int(os.getenv("MAX_MULTIPART_PART_SIZE_MB", "16"))
MAX_MULTIPART_PART_SIZE_BYTES = MAX_MULTIPART_PART_SIZE_MB * 1024 * 1024
```

### Verification I ran

- Reproduced failure pre-fix with multipart + large IMU payload: `400 Part exceeded maximum size of 1024KB.`
- Re-tested same payload after fix: upload succeeded with `200` and returned `recordingId`.

### What you should do next

- Restart/redeploy backend with this updated code.
- For cloud/local tuning, optionally set:
  - `MAX_MULTIPART_PART_SIZE_MB=32` (or higher if needed based on your biggest IMU track).
- Re-test Android upload; this should remove the repeated `400` on `/recordings/upload`.



---

**User**

I am getting same error with a message on app something like "Upload failed part exceeded maximum size of...". As per my understanding, IMU readings are simple numeric values, why should they take up a size of MBs? Is it the camera IMU or Phone IMU which is creating this issue? Is there a way to compress this information? It takes around 40 seconds to give the failing error, which is a lot of delay to upload a data on the server.

What should be our most practical next moves?

---

**Cursor**

You’re right to question that size; I’ll quickly inspect your IMU capture cadence (phone vs camera) and payload shape to estimate where the bulk is coming from, then give a practical action plan with immediate and medium-term fixes.

You’re seeing MBs because the app is not sending “just numbers” - it’s sending **verbose JSON per sample**, and sample count grows very fast.

### Why IMU becomes large

Each IMU sample currently includes:

- `source` (string)
- `sensorType` (string)
- `x`, `y`, `z` (double as text)
- `capturedAtEpochMs` (long as text)
- plus repeated JSON key names for every row

In your upload code, all IMU rows are serialized into one big `imuTrackJson` multipart field:

```129:141:sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/RecordingManagementActivity.kt
val imuPoints = Survey360Database.get().recordingImuSampleDao().getByRecording(recording.id)
val imuTrackJsonBody = Gson().toJson(
    imuPoints.map {
        mapOf(
            "source" to it.source,
            "sensorType" to it.sensorType,
            "x" to it.x,
            "y" to it.y,
            "z" to it.z,
            "capturedAtEpochMs" to it.capturedAtEpochMs
        )
    }
)
```

### Which source is likely bigger: phone or camera?

Both can be high, but your current implementation strongly suggests camera can explode too:

- Phone tracker records **3 sensors** (`ACCELEROMETER`, `GYROSCOPE`, `MAGNETOMETER`) at `SENSOR_DELAY_GAME`:

```86:100:sdkdemo2/app/src/main/java/com/survey/s2p/survey360/core/ImuTracking.kt
register(Sensor.TYPE_ACCELEROMETER)
register(Sensor.TYPE_GYROSCOPE)
register(Sensor.TYPE_MAGNETIC_FIELD)
sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
```

- Camera callback currently creates **two IMU samples per camera gyro item** (gyro + accel):

```994:1009:sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/SurveyDashboardActivity.kt
cameraImuTracker.onCameraSample(item.gx, item.gy, item.gz, ts)
handleImuSample(
    ImuSample(
        source = ImuSource.CAMERA,
        sensorType = ImuSensorType.ACCELEROMETER,
        x = item.ax, y = item.ay, z = item.az, capturedAtEpochMs = ts
    )
)
```

So it’s likely **both**, with camera potentially doubling fast depending on callback frequency.

### Why failure appears after ~40s

Server rejects when multipart part crosses size limit while parsing, and by then client may have already spent time preparing/sending a large body. That delay is expected for oversized request bodies.

---

## Most practical next moves (in order)

1. **Immediate unblock**
- Keep backend multipart limit higher (as discussed) so uploads stop failing now.

2. **Quick data diet (biggest win)**
- Drop `MAGNETOMETER` first unless you truly need it.
- Downsample all IMU streams to fixed rate (e.g., 20–50 Hz).
- Keep only sensors needed for your downstream pipeline (often gyro+accel are enough).

3. **Reduce JSON overhead**
- Round floats (e.g., 3–4 decimals).
- Use compact keys (`s,t,x,y,z,ts`) or better: upload as compressed file part.

4. **Prefer compressed file upload for IMU**
- Send `imu_track.json.gz` as a multipart **file** instead of giant text field.
- Backend decompresses and parses.
- This is typically much smaller and avoids per-part text limits.

5. **Fail fast in app UX**
- Before upload, compute estimated payload bytes.
- If too large, auto-downsample/compress and show user immediate message (not after 40s).

### How to identify exact offender on your next test
You already build `imuSummaryJson` with per-source counts (`phoneSamples`, `cameraSamples`). Use that to compute:
- `estimatedBytes ~= sampleCount * avgBytesPerSample`
- with your current schema, `avgBytesPerSample` is often ~120–200 bytes.
That immediately tells whether phone or camera dominates for a recording.

If you want, I can outline a concrete target format (downsample + gzip + backend parse contract) that is easy to roll out without breaking existing uploads.

---

**User**

Okay go ahead with your suggested changes and update the code accordingly. Use a frequency of 50 Hz for IMUs and GPS recordings. Drop Magnetometer, and keep gyro + accel and also increase backend multipart limit much higher. 

Lets see if this much solves the issue, or we will add more compressions into it

---

**Cursor**

I’ll implement rate limiting at capture time to 50 Hz for GPS and IMU, remove magnetometer sampling, and bump backend multipart part size significantly so current uploads pass reliably. Then I’ll run a quick sanity check for lints.

I’ve identified the exact spots: `LiveGpsTracker` for GPS throttling, `ImuTracking` + `SurveyDashboardActivity` for IMU throttling and dropping magnetometer, and backend config defaults/docs for much larger multipart limits. I’ll apply these changes now.

I’ve applied the code changes; next I’m running lints on the edited Android/backend files to catch any issues before you test.

Implemented the requested changes end-to-end: IMU + GPS capped at **50 Hz**, magnetometer removed, and backend multipart limit raised much higher.

### What changed

- **Phone IMU now records only accel + gyro (no magnetometer)** and requests 50 Hz sampling from Android sensor manager.
- **IMU persistence is throttled to 50 Hz per stream** (`PHONE:ACCELEROMETER`, `PHONE:GYROSCOPE`, `CAMERA:ACCELEROMETER`, `CAMERA:GYROSCOPE`) before storing/uploading.
- **GPS capture is capped at 50 Hz** via both request interval and emit-time guard.
- **Backend multipart per-part limit default increased to 128 MB**.
- Updated backend docs/env example accordingly.

```76:109:sdkdemo2/app/src/main/java/com/survey/s2p/survey360/core/ImuTracking.kt
companion object {
    private const val IMU_MAX_HZ = 50
    private const val IMU_SAMPLING_PERIOD_US = 1_000_000 / IMU_MAX_HZ
}
...
register(Sensor.TYPE_ACCELEROMETER)
register(Sensor.TYPE_GYROSCOPE)
...
sensorManager.registerListener(this, sensor, IMU_SAMPLING_PERIOD_US)
...
Sensor.TYPE_GYROSCOPE -> ImuSensorType.GYROSCOPE
```

```23:68:sdkdemo2/app/src/main/java/com/survey/s2p/survey360/core/LiveGpsTracker.kt
private const val GPS_MAX_HZ = 50
private const val GPS_MIN_INTERVAL_MS = 1000L / GPS_MAX_HZ
...
if (capturedAtEpochMs - lastEmittedAtEpochMs < GPS_MIN_INTERVAL_MS) return
...
locationManager.requestLocationUpdates(
    LocationManager.GPS_PROVIDER,
    GPS_MIN_INTERVAL_MS,
    0f,
    listener
)
```

```86:999:sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/SurveyDashboardActivity.kt
private val lastImuEmitAtEpochMsByStream: MutableMap<String, Long> = mutableMapOf()
...
private const val IMU_MIN_INTERVAL_MS = 1000L / IMU_MAX_HZ
...
val lastTs = lastImuEmitAtEpochMsByStream[streamKey]
if (lastTs != null && sample.capturedAtEpochMs - lastTs < IMU_MIN_INTERVAL_MS) {
    false
} else {
    lastImuEmitAtEpochMsByStream[streamKey] = sample.capturedAtEpochMs
    true
}
...
FilterDebugSettings.incImuRejected()
```

```30:31:backend/app.py
MAX_MULTIPART_PART_SIZE_MB = int(os.getenv("MAX_MULTIPART_PART_SIZE_MB", "128"))
MAX_MULTIPART_PART_SIZE_BYTES = MAX_MULTIPART_PART_SIZE_MB * 1024 * 1024
```

### Verification

- Checked edited files for diagnostics: **no linter errors**.
- Ran Python syntax check for backend: `app.py` compiles cleanly.

### Next steps for you

- Rebuild and install Android app (`sdkdemo2`) so new sampling logic is active.
- Keep backend running with updated code; if needed, set `MAX_MULTIPART_PART_SIZE_MB` even higher in runtime env (e.g. `256`).
- Re-test a long recording upload and compare:
  - IMU sample counts in `imuSummaryJson`
  - upload time / failure behavior.

If upload is still slow after this, next practical step is compressed IMU payload (`.json.gz`) as we discussed.

---

**User**

Can you tell me which IMU will be more precise if we consider insta 360's IMU against wide range of android device's IMUs

---

**Cursor**

Short answer: **Insta360 camera IMU is usually more reliable for camera-motion estimation**, while **phone IMU quality varies a lot by device**.

- **Insta360 IMU advantages**
  - Factory-calibrated with the camera optics/pipeline.
  - Stable mounting relative to the video sensor (same rigid body as lens).
  - Better for video stabilization, orientation, and motion alignment with frames.

- **Android phone IMU reality**
  - Huge variability across models/vendors.
  - Different sensor grades, calibration quality, thermal drift, filtering behavior.
  - High-end phones can be very good; low/mid devices can be noisy or biased.

- **For your survey use case**
  - If you need IMU tied to the 360 video itself, prefer **Insta360 IMU as primary**.
  - Use phone IMU as fallback or secondary telemetry.
  - Best practice: record both, then compare consistency and drift over a few test routes.

- **Precision expectation**
  - In controlled camera-motion tasks: Insta360 IMU generally wins.
  - Across a wide Android fleet: phone IMU precision is non-uniform, so overall less predictable.

If you want, I can give you a quick field-validation protocol (5-minute test) to quantify drift/noise and decide source-priority empirically.

---

**User**

Okay

So, our last patch worked and data is uploaded successfully to the server. But it still takes around 40 seconds to upload a 5 minute of data, which is okay for now, just introduce a small loader spinner for data upload to that particular recording.

Also, on the dashboard, the distance recorded is in meters, which should automatically change to km once the user crosses 500 meter of distance.

I don't know how exactly the filter algorithms are working on the app side, but it accumulates local errors a lot. When the user is static on a place there are some small errors in GPS data, which adds up a lot of distance in dashboard distance. Can we introduce a better filtering algorithm for gps data which can tackle these lower bandwidth errors?

---

**Cursor**

I’ll add per-recording upload progress UI (spinner/disabled controls), update the dashboard unit switch at 500m, and tighten GPS drift filtering so static jitter doesn’t inflate distance. I’ll inspect the recording list and GPS filter pipeline first, then patch with minimal disruption.

I’m now implementing three concrete changes: per-item upload spinner state in the recordings list, 500m→km unit switch on dashboard, and a stationary-drift suppression step inside the online GPS filter so small static jitter doesn’t keep adding distance.

Implemented all three requested changes.

### 1) Per-recording upload spinner (while upload is in progress)

I added per-item upload state in the recordings list:

- Shows `Uploading...` status for only that row.
- Shows a small spinner on that row.
- Disables upload/delete buttons for that row during upload.
- Prevents duplicate upload taps for the same recording.

Updated files:

- `sdkdemo2/app/src/main/res/layout/item_recording.xml` (added `ProgressBar` `pb_upload`)
- `sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/RecordingAdapter.kt`
- `sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/RecordingManagementActivity.kt`

---

### 2) Dashboard distance unit switch at 500m

Changed display threshold from 1000m to 500m.

- `< 500m` -> shown as meters
- `>= 500m` -> shown as kilometers

Updated file:

- `sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/SurveyDashboardActivity.kt`

---

### 3) Better GPS filtering for static drift accumulation

I added a stationary drift suppression step inside `OnlineGpsFilter`:

- Keeps track of the last committed point.
- Suppresses points that stay within a small radius (`2.5m`) of that committed point.
- This reduces “standing still but distance keeps increasing” behavior from GPS jitter.

Updated file:

- `sdkdemo2/app/src/main/java/com/survey/s2p/survey360/core/OnlineGpsFilter.kt`

Key addition is `stationaryHoldRadiusM` and `commitIfMoved(...)` logic.

---

No linter errors were reported on changed files.

If you want, next iteration I can make `stationaryHoldRadiusM` configurable from a debug screen so you can tune for your field conditions (e.g., `2.0m`, `2.5m`, `3.0m`) without code edits.

