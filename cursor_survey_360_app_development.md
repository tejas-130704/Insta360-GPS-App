# Survey 360 app development
_Exported on 2/27/2026 at 18:46:52 GMT+5:30 from Cursor (2.5.20)_

---

**User**

We need to develop a survey app for android device named "Survey 360". It is a simple app for road survey that takes live 360 degree feed from an insta360 camera along with phone GPS and stores them for further processing.

Surveys are done based on the locality, name of the surveyor, and date.

The app should have a login/sign-up page, once the user logs into the app, they should be welcomed with a greeting. Below which, there should be two buttons to connect with the camera, one to connect via WiFi, and other to connect via Bluetooth. Once they get connected, they should be navigated to a new page where they should see the status of the Camera(Connected or disconnected) and GPS (if GPS is turned on or not), and a list of surveys to chose from or create a new survey if needed. When they create a new survey, they need to fill in some information - Name of the area, district, pin code and state. 

Once they create a survey, they should be navigated to a new dashboard where they see a live video feed from insta360 camera if connected, or a placeholder asking them to connect to 360 camera otherwise, and status of gps connection, below which, there should be buttons to start recording, stop recording and manage recordings. When the user starts a new recording, the app should first check for GPS connectivity and camera connectivity. If the app is connected to camera and GPS, it should start recording. Once the user stops the recording, the recording should be saved based on the name of the area with an incremental order.

When user clicks on the manage recordings button, they should be navigated to a new page where they can upload or delete a recordings. If they upload the recording it should be uploaded to a dedicated server with proper database and storage system.

On the backend side, there should be a dedicated database and storage system for large 360 videos. The database should store recording data base on the name of the person who did the survey, area, pin code, state and date with time. 

This repository contains sdk code which was made available by insta360 enterprises team, which has the SDK tools to interact with insta360 camera for android and a demo app. We have an insta-360 X5 camera along with us. There is an API documentation on https://github.com/Insta360Develop/Android-SDK  to work with the camera.

Also, note that user may connect via WiFi in order to get a wireless experience. In that case make sure the user is online via phone data or wait until they switch network.

Develop the app with some good database and remote server connectivity.

---

**Cursor**

I’ll first inspect the repository to see what SDK/demo code is already present, then I’ll scaffold the Android app and backend structure around it so we can implement your full survey workflow end-to-end. I’m starting by mapping the current project files and tech stack.

I found the SDK demo app inside `sdkdemo2`. Next I’m checking its entry points and camera connection APIs so I can build your Survey 360 flow on top of working Insta360 SDK integration instead of reinventing camera control.

I now have the SDK camera flow details. Next I’m implementing a clean Survey 360 workflow as new screens that reuse Insta360 connection/capture APIs, plus a local database and backend upload integration. I’ll add these as new files so the original demo remains intact.

I’m starting edits now: first adding dependencies (Room + Retrofit + lifecycle helpers), then wiring new Survey 360 activities in the manifest, and after that I’ll implement the end-to-end screens and backend API service.

I’ve implemented login, connection, survey list/create, and dashboard flow classes. I’m now adding recording management with upload/delete and the server-side API scaffold so uploads can be stored with metadata.

Implemented a full **Survey 360** foundation in this repo with Android app flow + backend API/storage integration, built on top of the Insta360 SDK demo code.

### What I added

- **End-to-end Android flow** in `sdkdemo2/app/src/main/java/com/arashivision/sdk/demo/survey360/ui/`:
  - `LoginActivity` + `LoginViewModel` (login/sign-up)
  - `WelcomeConnectActivity` (greeting, WiFi/Bluetooth camera connect via existing SDK `ConnectViewModel`)
  - `SurveyListActivity` (camera/GPS status, survey list, create survey)
  - `CreateSurveyActivity` (area, district, pin code, state)
  - `SurveyDashboardActivity` (live Insta360 feed + GPS/camera checks + start/stop recording + manage button)
  - `RecordingManagementActivity` (upload/delete recordings)

- **Local database (Room)** in `sdkdemo2/app/src/main/java/com/arashivision/sdk/demo/survey360/data/`:
  - `SurveyEntity`, `RecordingEntity`
  - `SurveyDao`, `RecordingDao`
  - `Survey360Database`
  - Recording names are generated as `areaName_001.insv`, `areaName_002.insv`, etc. when recording stops.

- **Remote connectivity layer** in `sdkdemo2/app/src/main/java/com/arashivision/sdk/demo/survey360/network/`:
  - Retrofit service for auth + upload
  - `NetworkModule` with base URL `http://10.0.2.2:8000/` (Android emulator -> host machine)

- **Session + device status helpers**:
  - `SessionManager`, `GpsUtils`, `ConnectivityUtils`

- **UI layouts** for all new screens:
  - `activity_survey_login.xml`
  - `activity_welcome_connect.xml`
  - `activity_survey_list.xml`
  - `activity_create_survey.xml`
  - `activity_survey_dashboard.xml`
  - `activity_recording_management.xml`
  - `item_survey.xml`, `item_recording.xml`

- **Manifest wiring**:
  - Launcher switched to `LoginActivity`
  - All Survey 360 activities registered in `AndroidManifest.xml`

- **Dependencies added**:
  - Room, Retrofit, OkHttp in `sdkdemo2/gradle/libs.versions.toml` and `sdkdemo2/app/build.gradle.kts`

- **Backend added** in `backend/`:
  - `app.py` (FastAPI)
    - `/auth/signup`
    - `/auth/login`
    - `/recordings/upload` (metadata + optional file)
  - SQLite persistence + filesystem storage (`backend/storage/`)
  - `requirements.txt` and `backend/README.md`

- **Project overview doc**:
  - `README.md` at repo root.

---

### Important behavior included

- Camera connection via **WiFi** or **Bluetooth** (using existing Insta SDK connection logic).
- Dashboard only allows start recording if:
  - camera connected, and
  - GPS enabled.
- If internet is not available (common when camera WiFi interferes), app surfaces a clear hint to switch/use mobile data before upload.
- Upload includes metadata required by you: surveyor name, area, pin code, state, date/time.

---

### Validation status

- Static lint diagnostics for edited files: **no linter errors reported**.
- Full Gradle build could not be completed in this environment due local Android toolchain issue:
  - `./gradlew :app:assembleDebug` failed with `25.0.2` toolchain/build-tools related error.

---

### Next step I recommend

- Run backend first (`backend/README.md` instructions), then run Android on device/emulator.
- If you want, I can now do a second pass to:
  - replace hardcoded UI text with string resources everywhere,
  - add proper BLE device selection UX polish,
  - add robust file attachment from actual camera-exported video paths,
  - add auth token header-based security and production config support.

---

**User**

I am getting this error in Android Studio - "The daemon has terminated unexpectedly on startup attempt #1 with error code: 0. The daemon process output:
    1. Kotlin compile daemon is ready"

---

**Cursor**

I’ll quickly check your project Gradle/Kotlin settings to pinpoint likely daemon crash causes, then give you a focused fix sequence.

That error is usually a **Kotlin daemon/JDK mismatch or stale daemon cache** in Android Studio, not your app code.

## Quick Fix Order (works most often)

1. **Set Gradle JDK to 17**
   - Android Studio: `Settings > Build, Execution, Deployment > Build Tools > Gradle > Gradle JDK`
   - Pick **Embedded JDK 17** (or any installed JDK 17).
   - Your project (AGP 8.9 + Kotlin 2.0.21) is safest on 17.

2. **Disable Kotlin compile daemon temporarily**
   Add this line to `sdkdemo2/gradle.properties`:
   ```properties
   kotlin.compiler.execution.strategy=in-process
   ```
   This bypasses the daemon crash path.

3. **Increase daemon memory**
   In same file, update:
   ```properties
   org.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8
   ```

4. **Stop daemons + clear caches**
   From `sdkdemo2/`:
   ```bash
   ./gradlew --stop
   rm -rf ~/.gradle/daemon ~/.gradle/caches
   rm -rf ~/.kotlin/daemon
   ```
   Then restart Android Studio and sync.

5. **Invalidate IDE caches**
   - `File > Invalidate Caches / Restart > Invalidate and Restart`

---

## Why this happens

The log `Kotlin compile daemon is ready` followed by termination often means:
- daemon launches, then crashes due to JVM args/JDK incompatibility,
- stale daemon lock/socket/cache,
- or IDE running Gradle with a different JDK than expected.

---

If you want, I can patch `sdkdemo2/gradle.properties` for you now with the safe settings (`in-process` + higher heap).

---

**User**

Implement a health check endpoint for Backend

---

**Cursor**

I’ll add a lightweight `/health` endpoint in the FastAPI backend that checks API liveness and DB connectivity, then quickly lint-check the file.

Added a backend health check endpoint in `backend/app.py`.

### New endpoint

- `GET /health`
- Returns service and DB status:
  - `status`: `ok` or `degraded`
  - `service`: `survey360-backend`
  - `database`: `ok` or `unreachable`

It also performs a real DB connectivity probe using `SELECT 1`.

### Example response

```json
{
  "status": "ok",
  "service": "survey360-backend",
  "database": "ok"
}
```

The linter warnings shown are environment/import-resolution warnings (missing installed Python deps in current analyzer environment), not issues with the endpoint logic itself.

---

**User**

I am able to build and install the app on a physical android device, I also have updated the backend ip in the "NetworkModule.kt". On the sign up page I am getting an error - "No Retrofit annotation found. (parameter #1) for method SuveyApi Service.signup". Please resolve this

---

**Cursor**

I’ll patch the Retrofit API interface annotations (`@Body`) for auth methods and then re-check for any similar Retrofit declaration issues.

Fixed — this was caused by missing Retrofit parameter annotations on auth request bodies.

### What I changed

In `sdkdemo2/app/src/main/java/com/arashivision/sdk/demo/survey360/network/SurveyApiService.kt`:

- Added `import retrofit2.http.Body`
- Updated:
  - `signup(request: AuthRequest)` → `signup(@Body request: AuthRequest)`
  - `login(request: AuthRequest)` → `login(@Body request: AuthRequest)`

Without `@Body`, Retrofit throws exactly this runtime error:  
`No Retrofit annotation found. (parameter #1)`.

### Next step on your side

- **Rebuild and reinstall** the app (or at least Force Stop + relaunch).
- Retry sign-up.

If you still see an error after this, share the new stack trace and I’ll fix it right away.

---

**User**

I am getting a "Failed to connect to /192.168.1.55:8000" Error when signing up. I have verified that the server is accessible from all devices in the network on "http://192.168.1.55:8000/health ", but not from the android device I am testing the app with. When trying the same link in the test device browser, it says ERR_ADRESS_UNREACHABLE. I have made sure both the devices are in the same network 

---

**Cursor**

This is a **network routing issue on the phone**, not a Retrofit/backend code bug.

If phone browser shows `ERR_ADDRESS_UNREACHABLE` for `http://192.168.1.55:8000/health`, the app will fail the same way.

### Most likely causes

- Phone is not actually on the same subnet (e.g. `192.168.0.x` vs `192.168.1.x`).
- Phone is on guest/AP-isolated WiFi (client-to-client blocked).
- Phone is preferring mobile data path (WiFi assist/smart network switch).
- Server is bound only to localhost (less likely, but verify).
- Local firewall blocks this specific device/segment.

### Fix checklist (in order)

- On server machine, run backend as:
  - `uvicorn app:app --host 0.0.0.0 --port 8000`
- Verify listener:
  - `ss -ltnp | rg 8000`
- On Android phone:
  - Turn **off mobile data** temporarily.
  - Disable WiFi “smart switch / auto switch to mobile data”.
  - Ensure WiFi is not “Guest network”.
- Compare IPs:
  - Server: `192.168.1.55`
  - Phone should be `192.168.1.xxx` (same first 3 octets).
- Router:
  - Disable **AP/client isolation** for that SSID.
- Server firewall (Linux):
  - allow tcp/8000 on LAN interface.

### Fast workaround (for development)

If USB debugging is available, avoid LAN entirely:

1. Keep backend on PC (`localhost:8000` is fine).
2. Run:
   - `adb reverse tcp:8000 tcp:8000`
3. In `NetworkModule.kt`, set base URL to:
   - `http://127.0.0.1:8000/`
4. Rebuild app.

---

If you want, I can give you a **2-minute exact diagnostic script** (server + phone checks) to pinpoint which of the above is failing.

---

**User**

@/home/kshana/.cursor/projects/home-kshana-survey360/terminals/1.txt:26-128   Getting this error on the backend and "HTTP 500 Internal Server Error" On the app, when signing up. Please resolve

---

**Cursor**


Truncating the password to 72 bytes before hashing and adding validation so we return 400 for invalid lengths. Applying the change in the backend.


