# Camera connectivity issues in Android app
_Exported on 3/2/2026 at 22:43:21 GMT+5:30 from Cursor (2.5.20)_

---

**User**

Following repository contains source code for an android app and a backend that we developed to take surveys of city roads and store the data appropriately.

This app interacts with Insta360 camera to capture 360 degree panorama videos. For now, the backend is deployed on GCP and  app is distributed as apk file to our clients. 

Following is how it works - The user logs-in/signs-up to our app, connects to the camera either via usb or wifi (mostly via wifi), records data - 360 panorama videos are stored on camera sd card and gps + metadata on android phone. after recording user have the priviledge to manage data where they can upload the data to the backend server and/or delete it.

For now backend works perfectly, but the app has some issues with the camera connectivity. The camera gets disconnected automatically after recording for some time. On reconnecting it to the back, user sees "SD card inserted" message several times and the preview is never restored from the camera, in this situation the app does sometimes shows the camera preview, but most of the time it only shows a blank screen or only a previous frozen frame. It gets connected to the camera, but no preview from the camera, sometime it shows a message something like "camera preview is not available" or "camera preview not loaded" (I am not sure of the exact message, but something similar). In this situation, the user can record videos in few cases, but without a preview, it gets a bit complicated and the user is unaware if anything is getting recorded on the camera or not.

Do have a look on the source code and resolve the issue.

---

**Cursor**

I’ll trace the Android camera connection/reconnection flow first, focusing on preview lifecycle and SD-card event handling, then patch the app to make reconnect reliably restore live preview. I’m starting by locating the Insta360 integration points and connection-state handlers.

I found a dedicated `CameraReconnectHelper` plus capture/connect view models, which is a good sign this bug is already partially handled. Next I’m reading those classes to pinpoint why preview doesn’t restart after reconnection and why SD-card events repeat.

I’m now checking the shared base lifecycle code, because repeated “SD card inserted” toasts usually indicate duplicated camera callbacks being registered and not fully cleaned up across reconnects.

I found a likely root cause: the capture screen destroys the player every time preview stream goes idle, which can happen during normal stream restarts/reconnect and can leave the view blank/frozen. I’m comparing with your `SurveyDashboardActivity` flow to align the capture lifecycle behavior.

I’ve identified two concrete fixes to implement now:  
1) stop destroying the preview view during temporary stream idle/restart transitions, and  
2) auto-recover preview when the camera reconnects (instead of finishing the screen).  
I’ll also de-duplicate repeated SD-card state callbacks to prevent repeated “SD card inserted” popups.

I’ve applied the lifecycle/reconnect fixes and there are no IDE lint errors in touched files. I’ll run a quick Kotlin compile check for the Android app module next to catch any build-time issues.

I implemented a focused fix for the Android camera reconnect/preview path and the repeated SD-card popup behavior.

### What I changed

- Fixed repeated SD-card “inserted” events at source in `sdkdemo2/app/src/main/java/com/survey/s2p/base/BaseViewModel.kt`:
  - Added state de-duplication so identical consecutive SD-card state callbacks are ignored.
  - This prevents repeated toasts when SDK fires duplicate callbacks during reconnect.

- Made preview recovery resilient in `sdkdemo2/app/src/main/java/com/survey/s2p/ui/capture/CaptureActivity.kt`:
  - Removed forced `finish()` on Wi-Fi disconnect.
  - Added connection-state handling for primary camera links (Wi-Fi/USB) via `CameraStatusChangedEvent`.
  - On reconnect, it now triggers preview recovery instead of exiting the screen.
  - Stopped destroying `capturePlayerView` on transient preview stream close (`CameraPreviewStreamClosed`), which could leave blank/frozen preview after restart.
  - Added replay throttling and ensured replay prepare uses current view width/height to avoid unstable re-inits.

- Added reconnect recovery API in `sdkdemo2/app/src/main/java/com/survey/s2p/ui/capture/CaptureViewModel.kt`:
  - New `recoverPreviewAfterReconnect()` reopens preview stream when needed (or restarts player if stream is already open).
  - Guarded by `isRecoveringPreview` to avoid overlapping recover attempts.
  - Refreshes SD remaining info after recovery.

### Validation

- Ran `./gradlew :app:compileDebugKotlin` successfully (build passed).
- No linter errors in modified files.

### What to test on device now

- Connect via Wi-Fi, start long recording, wait for disconnect scenario.
- Reconnect camera Wi-Fi and return to capture screen:
  - Preview should recover instead of staying blank/frozen.
  - “SD card inserted” should no longer appear repeatedly.
- Repeat reconnect cycle 3–5 times to confirm stability.

If you want, I can also add lightweight reconnect telemetry logs (single-line markers) so your field team can share logs and we can verify exactly where failures happen if any edge case still remains.

---

**User**

When I started recording, camera got disconnected in 2 - 3 minutes, but recording did not stop on either devices. When I clicked stop recording, it said "no active recording" while recording was on on the camera, I had to stop camera recording manually. when I reconnected the camera, it got connected and "SD card inserted" message did not repeat like it did in previous case, but the preview was not restored in this case as well, although I was able to start and stop recording this time. The preview is very flickery every time we connect it with the app.

ideally, the camera should not disconnect from the app, and in case it disconnects, the recording must stop immediately on both the devices with warning on the app so that user can take apropriate action. The priview should remain smooth and should not disconnect while recording still is on. Do something to stop the flicker and maintain proper connectivity

---

**Cursor**

You’re right — there are still two separate problems: recording-state desync during disconnect, and aggressive preview restart causing flicker. I’m now patching the shared `CaptureViewModel` + survey dashboard flow so disconnect during recording triggers an immediate stop attempt, a forced re-sync stop on reconnect, and less frequent preview restarts.

I found the desync: `SurveyDashboardActivity` uses `instaCameraManager.isCameraWorking` as the single source of truth, so after a drop it can show “no active recording” even when camera kept recording. I’m applying a recording-state sync layer in `CaptureViewModel` plus reconnect-stop logic and smoother preview restart debouncing now.

You’re right to push on this — I’ve now addressed the second set of failures (recording desync + reconnect preview instability + flicker) in the app flow you’re actually using.

### What I changed

- Added recording interruption/sync event in `sdkdemo2/app/src/main/java/com/survey/s2p/ui/capture/CaptureEvent.kt`
  - New `RecordingInterruptedEvent` for explicit UI warning when disconnect happens mid-recording.

- Hardened recording/preview recovery logic in `sdkdemo2/app/src/main/java/com/survey/s2p/ui/capture/CaptureViewModel.kt`
  - Tracks app-side recording state (`appRecordingActive`).
  - On Wi-Fi disconnect during active capture, immediately attempts stop (`stopCurrentCaptureBestEffort`) and queues stop-sync for reconnect.
  - On reconnect (`recoverPreviewAfterReconnect`), force-syncs: if camera is still recording unexpectedly, it sends stop again before preview recovery.
  - Added `queueStopOnReconnect()`, `forceStopCurrentRecordingFromUi()`, `hasPendingStopSync()` so UI can stop safely even after desync.
  - Reduced flicker by debouncing player restarts and avoiding unnecessary restart events on initial preview open.

- Fixed stop behavior + reconnect handling in `sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/SurveyDashboardActivity.kt`
  - Stop button no longer relies only on `isCameraWorking`; it also honors app-tracked interrupted/pending states.
  - If camera disconnects during recording, it now queues a forced stop for next reconnect instead of saying “No active recording.”
  - Added primary connect/disconnect state handling and triggers `recoverPreviewAfterReconnect()` on reconnect to restore preview more reliably.

- Added user-facing warning in `sdkdemo2/app/src/main/java/com/survey/s2p/ui/capture/CaptureActivity.kt`
  - Shows interruption toast when recording is broken by disconnect.

### Validation

- `./gradlew :app:compileDebugKotlin` passes after these changes.

### Important expectation

- App can now **detect interruption, warn user, and aggressively stop/sync recording on disconnect/reconnect**.
- But if radio link fully drops, truly “immediate stop on both devices” is only best-effort until command channel is reachable again.

### What to test now (critical)

1. Start recording in dashboard, force disconnect in 1–3 min.
2. Confirm app shows interruption warning.
3. Press stop while disconnected:
   - Should queue stop (no false “No active recording” for interrupted session).
4. Reconnect:
   - Camera recording should be force-stopped by app sync.
   - Preview should come back without repeated rapid flicker.
5. Repeat cycle 5–10 times on same camera/network.

If you want, I can next add a **“recording state watchdog”** (periodic sanity check every few seconds) to further reduce desync probability under unstable Wi-Fi.

---

**User**

I dont think anything changed. I connected the camera and started recording, about 5 mins after it got disconnected automatically, but camera recording continued, I had to stop it manually.

After reconnection, preview was restored in only one of 5 attempts, and on start and stop recording events, it starts and stops recording on camera without any preview on app.

Do have a look at issues related to this camera here - https://github.com/Insta360Develop/Android-SDK/issues  and see if anything helps you.

---

**Cursor**

I found a likely bug in our own patch path: your `CaptureViewModel` overrides `onCameraStatusChanged` and currently swallows the base status event, so reconnect handling in the activities may never run. I’ll fix that first, then quickly cross-check the Insta360 issue tracker for known reconnect/preview patterns and align the app logic.

I’ve pinned a concrete root cause: reconnect events weren’t reliably reaching the UI because `CaptureViewModel.onCameraStatusChanged()` didn’t call `super`, so your reconnect recovery often never fired. I’m patching that now and adding one more SDK-level auto-resync on reconnect so stop/recovery doesn’t depend only on activity events.

I also checked the SDK issues: there are open reports about missing capture callbacks and unstable state transitions in v1.9.11, which matches your symptoms. I’m adding a ViewModel-level watchdog fallback so recovery/stop-sync still runs even when SDK callbacks are missed.

You’re right — previous patch missed a critical path, and that explains why behavior barely changed.

### What I found from Insta360 issues

- There are open reports of unstable connection/state handling and reconnect inconsistencies: [Issue #70](https://github.com/Insta360Develop/Android-SDK/issues/70).
- There are open reports that capture callbacks can be missing in real error scenarios (`onCaptureError` not fired): [Issue #137](https://github.com/Insta360Develop/Android-SDK/issues/137).
- There are also open state-conflict issues on SDK `1.9.11` (same version family you’re using), showing async mode/state instability: [Issue #140](https://github.com/Insta360Develop/Android-SDK/issues/140).
- Issue list reference: [Android-SDK issues](https://github.com/Insta360Develop/Android-SDK/issues).

### Critical fix I just applied

In `CaptureViewModel`, `onCameraStatusChanged()` was overriding base behavior and **not calling `super`**, so reconnect events (`CameraStatusChangedEvent`) often never reached your activities.  
That meant:
- reconnect recovery was frequently skipped,
- stop-sync on reconnect often didn’t run,
- preview recovery became hit-or-miss.

I fixed that and added stronger fallback logic in `CaptureViewModel`:

- `super.onCameraStatusChanged(...)` restored.
- Auto stop-sync on reconnect when app/camera recording states disagree.
- Forced restart signal from `onOpened()` when idle (helps recover blank/frozen preview).
- ViewModel-level watchdog (independent of flaky SDK callbacks) to:
  - detect disconnect while app thinks recording is active,
  - queue stop-sync for reconnect,
  - auto-trigger preview recovery when connected but stream not open.

Build still passes: `:app:compileDebugKotlin`.

### Why this should materially help now

Your symptom (“camera keeps recording after disconnect; app says no active recording; preview restores only 1/5”) is exactly what happens when reconnect status events are dropped. That path is now fixed and additionally guarded by watchdog fallback when callbacks are missed.

### Please retest this exact sequence

1. Start recording.
2. Wait for auto disconnect.
3. Reconnect camera.
4. Don’t press anything for 5–10s (let watchdog/reconnect sync run).
5. Verify:
   - app warning appears for interrupted recording,
   - recording is force-stopped on reconnect (no manual stop needed),
   - preview recovers consistently.

---

I also noticed two unexpected deletions in git status that I did not make: `cursor_survey_360_app_development.md` and `downloaded-logs-20260301-045207.json`.  
How do you want me to proceed with those (ignore them, restore them, or keep as-is)?

---

**User**

I'm sorry to say non of these happened actually, but flicker got a bit smooth this time, although it was there. I have an observation - we print live gps location on preview page (which is important), it prints very big decimal numbers which take more than one line, which make the preview window change its size dynamically and flicker increases during this. If we can keep the gps coordinates to 6 decimal points, they wont take whole screen and preview window will remain static in size. This may help, but actual problems are still unsolved

---

**Cursor**

Great observation — that can definitely amplify visible flicker because relayout keeps changing the player area. I’ll apply a focused UI fix now: format live GPS to fixed 6 decimals (constant text width), then run a quick build check.

Excellent observation — you’re absolutely right.

I implemented that UI fix in `SurveyDashboardActivity`:

- Live GPS now renders with fixed precision (`6` decimals) using `Locale.US`.
- Changed from dynamic raw doubles to:
  - `Live GPS: 12.345678, 77.123456`
- This prevents multi-line expansion and reduces relayout pressure on the preview region.

### Files changed

- `sdkdemo2/app/src/main/java/com/survey/s2p/survey360/ui/SurveyDashboardActivity.kt`

### Validation

- Kotlin compile passes: `:app:compileDebugKotlin`
- No lint errors for edited file.

---

You’re also right that this only helps flicker, not the root disconnect/preview reliability issue.  
Next, I should add **detailed runtime telemetry markers** around:
- camera status callbacks,
- preview stream state (`onOpening/onOpened/onIdle/onError`),
- capture start/stop command sent + ack received,
- reconnect auto-stop sync attempts/results.

That will let us isolate whether failures are from missed SDK callbacks vs failed commands vs player pipeline state.

